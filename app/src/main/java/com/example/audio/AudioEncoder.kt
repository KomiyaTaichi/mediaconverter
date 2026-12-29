package com.example.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.example.model.OutputFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * Encodes a 16-bit signed little-endian PCM file into:
 * - WAV (RIFF/WAVE uncompressed 16-bit PCM, pure Kotlin)
 * - M4A (AAC-LC via MediaCodec + MediaMuxer)
 * - FLAC (MediaCodec audio/flac when supported, else pure-Kotlin lossless FLAC writer with CRC-8/CRC-16/MD5)
 * - OPUS / OGG (native MediaCodec audio/opus + MediaMuxer MUXER_OUTPUT_OGG on Android 10+)
 */
object AudioEncoder {

    private const val TIMEOUT_US = 10_000L

    suspend fun encode(
        pcmFile: File,
        outputFile: File,
        format: OutputFormat,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        onProgress: (Float) -> Unit = {},
    ): File {
        outputFile.parentFile?.mkdirs()
        when (format) {
            OutputFormat.WAV -> encodeWav(pcmFile, outputFile, sampleRate, channels, onProgress)
            OutputFormat.FLAC -> {
                val ok = runCatching {
                    if (FormatSupport.hasEncoderForMime("audio/flac")) {
                        encodeFlacWithCodec(pcmFile, outputFile, sampleRate, channels, onProgress)
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                if (!ok || !outputFile.exists() || outputFile.length() < 64L) {
                    encodeFlacPureKotlin(pcmFile, outputFile, sampleRate, channels, onProgress)
                }
            }
            OutputFormat.M4A -> encodeWithMediaMuxer(
                pcmFile = pcmFile,
                outputFile = outputFile,
                mimeType = "audio/mp4a-latm",
                muxerOutputFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                sampleRate = sampleRate,
                channels = channels,
                bitrateBps = bitrateKbps.coerceIn(64, 320) * 1000,
                isAac = true,
                onProgress = onProgress,
            )
            OutputFormat.OPUS, OutputFormat.OGG -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    throw UnsupportedOperationException("此裝置系統低於 Android 10，不支援原生 Opus 編碼輸出")
                }
                encodeWithMediaMuxer(
                    pcmFile = pcmFile,
                    outputFile = outputFile,
                    mimeType = "audio/opus",
                    muxerOutputFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitrateBps = bitrateKbps.coerceIn(16, 320) * 1000,
                    isAac = false,
                    onProgress = onProgress,
                )
            }
        }
        if (!outputFile.exists() || outputFile.length() == 0L) {
            throw IllegalStateException("輸出檔案寫入失敗（檔案為空）")
        }
        return outputFile
    }

    private suspend fun encodeWav(
        pcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit,
    ) {
        val dataSize = pcmFile.length()
        val byteRate = sampleRate * channels * 2
        val blockAlign = (channels * 2).toShort()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36L + dataSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16) // PCM fmt chunk size
            putShort(1) // AudioFormat 1 = PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(16) // bits per sample
            put("data".toByteArray())
            putInt(dataSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }.array()

        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            out.write(header)
            BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    copied += read
                    onProgress((copied.toFloat() / dataSize.coerceAtLeast(1L)).coerceIn(0f, 1f))
                }
            }
            out.flush()
        }
        onProgress(1f)
    }

    private suspend fun encodeWithMediaMuxer(
        pcmFile: File,
        outputFile: File,
        mimeType: String,
        muxerOutputFormat: Int,
        sampleRate: Int,
        channels: Int,
        bitrateBps: Int,
        isAac: Boolean,
        onProgress: (Float) -> Unit,
    ) {
        val format = MediaFormat.createAudioFormat(mimeType, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            if (isAac) {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
        }

        val codec = MediaCodec.createEncoderByType(mimeType)
        val muxer = MediaMuxer(outputFile.absolutePath, muxerOutputFormat)
        var muxerStarted = false
        var trackIndex = -1

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val totalBytes = pcmFile.length().coerceAtLeast(1L)
            val bytesPerFrame = channels * 2
            var bytesReadTotal = 0L
            var totalFramesFed = 0L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            val readBuf = ByteArray(8192)

            BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val maxChunk = min(inBuf.remaining(), readBuf.size)
                                val aligned = maxChunk - (maxChunk % bytesPerFrame)
                                val read = if (aligned > 0) input.read(readBuf, 0, aligned) else -1
                                if (read <= 0) {
                                    val ptsUs = (totalFramesFed * 1_000_000L) / sampleRate
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputDone = true
                                } else {
                                    val alignedRead = read - (read % bytesPerFrame)
                                    if (alignedRead > 0) {
                                        val ptsUs = (totalFramesFed * 1_000_000L) / sampleRate
                                        inBuf.put(readBuf, 0, alignedRead)
                                        codec.queueInputBuffer(inIdx, 0, alignedRead, ptsUs, 0)
                                        bytesReadTotal += alignedRead
                                        totalFramesFed += alignedRead / bytesPerFrame
                                        onProgress((bytesReadTotal.toFloat() / totalBytes).coerceIn(0f, 0.96f))
                                    }
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) throw IllegalStateException("編碼器格式重複變更")
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                info.size = 0
                            }
                            if (info.size > 0 && outBuf != null && muxerStarted) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                muxer.writeSampleData(trackIndex, outBuf, info)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }
            onProgress(1f)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
        }
    }

    /**
     * Native MediaCodec audio/flac encoder writes raw FLAC stream bytes directly.
     */
    private suspend fun encodeFlacWithCodec(
        pcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit,
    ) {
        val format = MediaFormat.createAudioFormat("audio/flac", sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val codec = MediaCodec.createEncoderByType("audio/flac")
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val totalBytes = pcmFile.length().coerceAtLeast(1L)
            val bytesPerFrame = channels * 2
            var bytesReadTotal = 0L
            var totalFramesFed = 0L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            val readBuf = ByteArray(16 * 1024)

            BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
                BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                    while (!outputDone) {
                        currentCoroutineContext().ensureActive()
                        if (!inputDone) {
                            val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                            if (inIdx >= 0) {
                                val inBuf = codec.getInputBuffer(inIdx)
                                if (inBuf != null) {
                                    inBuf.clear()
                                    val maxChunk = min(inBuf.remaining(), readBuf.size)
                                    val aligned = maxChunk - (maxChunk % bytesPerFrame)
                                    val read = if (aligned > 0) input.read(readBuf, 0, aligned) else -1
                                    if (read <= 0) {
                                        val ptsUs = (totalFramesFed * 1_000_000L) / sampleRate
                                        codec.queueInputBuffer(
                                            inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                        )
                                        inputDone = true
                                    } else {
                                        val alignedRead = read - (read % bytesPerFrame)
                                        val ptsUs = (totalFramesFed * 1_000_000L) / sampleRate
                                        inBuf.put(readBuf, 0, alignedRead)
                                        codec.queueInputBuffer(inIdx, 0, alignedRead, ptsUs, 0)
                                        bytesReadTotal += alignedRead
                                        totalFramesFed += alignedRead / bytesPerFrame
                                        onProgress((bytesReadTotal.toFloat() / totalBytes).coerceIn(0f, 0.96f))
                                    }
                                }
                            }
                        }

                        val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                        if (outIdx >= 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val chunk = ByteArray(info.size)
                                outBuf.get(chunk)
                                out.write(chunk)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
                out.flush()
            }
            // Verify fLaC magic header
            val validMagic = FileInputStream(outputFile).use {
                val m = ByteArray(4)
                it.read(m) == 4 && String(m) == "fLaC"
            }
            if (!validMagic) {
                throw IllegalStateException("FLAC encoder did not emit fLaC header")
            }
            onProgress(1f)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /**
     * Spec-compliant pure-Kotlin lossless FLAC encoder (VERBATIM subframes, valid CRC-8, CRC-16, MD5).
     * Guarantees lossless FLAC export on every Android API 24+ device regardless of vendor codecs.
     */
    private suspend fun encodeFlacPureKotlin(
        pcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit,
    ) {
        val blockSize = 4096
        val bytesPerFrame = channels * 2
        val totalFrames = pcmFile.length() / bytesPerFrame
        val md5 = MessageDigest.getInstance("MD5")
        val inBuf = ByteArray(blockSize * bytesPerFrame)

        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            // "fLaC" magic + last-metadata-block STREAMINFO placeholder (42 bytes total)
            out.write("fLaC".toByteArray())
            out.write(ByteArray(38))

            var frameNumber = 0L
            var minFrameSize = Int.MAX_VALUE
            var maxFrameSize = 0
            var processedFrames = 0L

            BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = readBlockFully(input, inBuf, inBuf.size)
                    if (read <= 0) break
                    val aligned = read - (read % bytesPerFrame)
                    if (aligned <= 0) break
                    md5.update(inBuf, 0, aligned)

                    val framesInBlock = aligned / bytesPerFrame
                    val frameBytes = buildVerbatimFlacFrame(
                        pcmBytes = inBuf,
                        frames = framesInBlock,
                        sampleRate = sampleRate,
                        channels = channels,
                        frameNumber = frameNumber,
                    )
                    out.write(frameBytes)
                    minFrameSize = min(minFrameSize, frameBytes.size)
                    maxFrameSize = max(maxFrameSize, frameBytes.size)
                    frameNumber++
                    processedFrames += framesInBlock
                    onProgress((processedFrames.toFloat() / totalFrames.coerceAtLeast(1L)).coerceIn(0f, 0.99f))
                }
            }
            out.flush()

            // Patch STREAMINFO metadata block at offset 4
            val streamInfo = buildStreamInfo(
                minBlockSize = min(blockSize, totalFrames.toInt().coerceAtLeast(1)),
                maxBlockSize = blockSize,
                minFrameSize = if (minFrameSize == Int.MAX_VALUE) 0 else minFrameSize,
                maxFrameSize = maxFrameSize,
                sampleRate = sampleRate,
                channels = channels,
                bitsPerSample = 16,
                totalSamples = totalFrames,
                md5Digest = md5.digest(),
            )
            RandomAccessFile(outputFile, "rw").use { raf ->
                raf.seek(4)
                raf.write(streamInfo)
            }
        }
        onProgress(1f)
    }

    private fun buildStreamInfo(
        minBlockSize: Int,
        maxBlockSize: Int,
        minFrameSize: Int,
        maxFrameSize: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        totalSamples: Long,
        md5Digest: ByteArray,
    ): ByteArray {
        val out = ByteArray(38)
        out[0] = 0x80.toByte() // isLast=1, type=0 (STREAMINFO)
        out[1] = 0x00
        out[2] = 0x00
        out[3] = 34 // length = 34 bytes
        var p = 4
        out[p++] = ((minBlockSize shr 8) and 0xFF).toByte()
        out[p++] = (minBlockSize and 0xFF).toByte()
        out[p++] = ((maxBlockSize shr 8) and 0xFF).toByte()
        out[p++] = (maxBlockSize and 0xFF).toByte()
        out[p++] = ((minFrameSize shr 16) and 0xFF).toByte()
        out[p++] = ((minFrameSize shr 8) and 0xFF).toByte()
        out[p++] = (minFrameSize and 0xFF).toByte()
        out[p++] = ((maxFrameSize shr 16) and 0xFF).toByte()
        out[p++] = ((maxFrameSize shr 8) and 0xFF).toByte()
        out[p++] = (maxFrameSize and 0xFF).toByte()
        // 20-bit sampleRate | 3-bit (channels-1) | 5-bit (bps-1) | 36-bit totalSamples
        val sr = sampleRate.toLong()
        val ch = (channels - 1).toLong()
        val bps = (bitsPerSample - 1).toLong()
        val packed = (sr shl 44) or (ch shl 41) or (bps shl 36) or (totalSamples and 0xFFFFFFFFFL)
        for (shift in 56 downTo 0 step 8) {
            out[p++] = ((packed ushr shift) and 0xFFL).toByte()
        }
        System.arraycopy(md5Digest, 0, out, p, 16)
        return out
    }

    private fun buildVerbatimFlacFrame(
        pcmBytes: ByteArray,
        frames: Int,
        sampleRate: Int,
        channels: Int,
        frameNumber: Long,
    ): ByteArray {
        val header = ArrayList<Byte>(16)
        header.add(0xFF.toByte())
        header.add(0xF8.toByte()) // fixed blocksize sync code
        val bsCode = if (frames == 4096) 0x0C else 0x07 // 0x07 = 16-bit (blockSize-1) follows
        val srCode = when (sampleRate) {
            48000 -> 0x0A
            44100 -> 0x09
            24000 -> 0x07
            16000 -> 0x05
            else -> 0x00
        }
        header.add(((bsCode shl 4) or srCode).toByte())
        val chCode = (channels - 1) and 0x0F
        val bpsCode = 0x04 // 16-bit
        header.add(((chCode shl 4) or (bpsCode shl 1)).toByte())
        // UTF-8 coded frame number
        header.addAll(encodeUtf8Number(frameNumber).toList())
        if (bsCode == 0x07) {
            val n = frames - 1
            header.add(((n shr 8) and 0xFF).toByte())
            header.add((n and 0xFF).toByte())
        }
        val headerArr = header.toByteArray()
        val crc8 = computeCrc8(headerArr)

        // Subframe bytes (each channel VERBATIM: 1 byte header 0x02 + big-endian 16-bit samples)
        val payloadSize = channels * (1 + frames * 2)
        val frame = ByteArray(headerArr.size + 1 + payloadSize + 2)
        System.arraycopy(headerArr, 0, frame, 0, headerArr.size)
        var pos = headerArr.size
        frame[pos++] = crc8.toByte()

        val inShorts = ByteBuffer.wrap(pcmBytes, 0, frames * channels * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
        for (c in 0 until channels) {
            frame[pos++] = 0x02 // SUBFRAME_VERBATIM (type=1 -> 0b0_000001_0 = 0x02)
            for (f in 0 until frames) {
                val sample = inShorts.get(f * channels + c).toInt()
                frame[pos++] = ((sample shr 8) and 0xFF).toByte()
                frame[pos++] = (sample and 0xFF).toByte()
            }
        }
        val crc16 = computeCrc16(frame, pos)
        frame[pos++] = ((crc16 shr 8) and 0xFF).toByte()
        frame[pos] = (crc16 and 0xFF).toByte()
        return frame
    }

    private fun encodeUtf8Number(value: Long): ByteArray {
        return when {
            value < 0x80 -> byteArrayOf(value.toByte())
            value < 0x800 -> byteArrayOf(
                (0xC0 or (value shr 6).toInt()).toByte(),
                (0x80 or (value and 0x3F).toInt()).toByte(),
            )
            value < 0x10000 -> byteArrayOf(
                (0xE0 or (value shr 12).toInt()).toByte(),
                (0x80 or ((value shr 6) and 0x3F).toInt()).toByte(),
                (0x80 or (value and 0x3F).toInt()).toByte(),
            )
            else -> byteArrayOf(
                (0xF0 or (value shr 18).toInt()).toByte(),
                (0x80 or ((value shr 12) and 0x3F).toInt()).toByte(),
                (0x80 or ((value shr 6) and 0x3F).toInt()).toByte(),
                (0x80 or (value and 0x3F).toInt()).toByte(),
            )
        }
    }

    private fun computeCrc8(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    private fun computeCrc16(data: ByteArray, length: Int): Int {
        var crc = 0
        for (i in 0 until length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    private fun readBlockFully(input: BufferedInputStream, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = input.read(buffer, total, length - total)
            if (read <= 0) break
            total += read
        }
        return total
    }
}
