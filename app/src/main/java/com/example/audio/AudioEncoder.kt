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
 * Encodes either a 32-bit IEEE float LE PCM file ([encodeFromFloat], preserving true 24-bit precision)
 * or a 16-bit signed LE PCM file ([encode]) into WAV, AIFF, FLAC, MP3, M4A, MP4, AAC, 3GP, OPUS,
 * OGG, WEBM, AMR-WB, AMR-NB, or AU.
 */
object AudioEncoder {

    private const val TIMEOUT_US = 10_000L

    /**
     * Encodes an interleaved 32-bit IEEE float LE PCM file directly.
     * - For 24-bit WAV / AIFF / FLAC, writes TRUE 24-bit samples from float with no zero-padding.
     * - For 16-bit outputs & lossy codecs, applies rounding and optional TPDF dithering.
     */
    suspend fun encodeFromFloat(
        floatPcmFile: File,
        outputFile: File,
        format: OutputFormat,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        pcmBitDepth: Int = 16,
        applyDitherFor16Bit: Boolean = false,
        channelLayout: String? = null,
        onProgress: (Float) -> Unit = {},
    ): File {
        outputFile.parentFile?.mkdirs()
        val safeBitDepth = if (pcmBitDepth == 24) 24 else 16

        // Primary path: native FFmpeg encoders (true compressed lossless 16/24-bit FLAC,
        // native C libmp3lame -q:a 0, native libopus -compression_level 10, AAC, WAV/AIFF).
        if (FfmpegEngine.isAvailable()) {
            val ffOk = runCatching {
                FfmpegEngine.encodeFromFloat(
                    floatPcmFile = floatPcmFile,
                    outputFile = outputFile,
                    format = format,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitrateKbps = bitrateKbps,
                    pcmBitDepth = safeBitDepth,
                    applyDitherFor16Bit = applyDitherFor16Bit,
                    channelLayout = channelLayout,
                    onProgress = onProgress,
                )
            }.getOrDefault(false)
            if (ffOk) {
                verifyOutputNonEmpty(outputFile)
                return outputFile
            }
        }

        if (format == OutputFormat.MP3) {
            Mp3Encoder.encodeFromFloat(
                floatPcmFile = floatPcmFile,
                outputFile = outputFile,
                sampleRate = sampleRate,
                channels = channels,
                bitrateKbps = bitrateKbps,
                onProgress = onProgress,
            )
            verifyOutputNonEmpty(outputFile)
            return outputFile
        }

        if (safeBitDepth == 24) {
            when (format) {
                OutputFormat.WAV -> {
                    encodeWav24FromFloat(floatPcmFile, outputFile, sampleRate, channels, onProgress)
                    verifyOutputNonEmpty(outputFile)
                    return outputFile
                }
                OutputFormat.AIFF -> {
                    encodeAiff24FromFloat(floatPcmFile, outputFile, sampleRate, channels, onProgress)
                    verifyOutputNonEmpty(outputFile)
                    return outputFile
                }
                OutputFormat.FLAC -> {
                    encodeFlac24FromFloat(floatPcmFile, outputFile, sampleRate, channels, onProgress)
                    verifyOutputNonEmpty(outputFile)
                    return outputFile
                }
                else -> Unit
            }
        }

        val tempPcm16 = File(outputFile.parentFile, ".tmp_${outputFile.nameWithoutExtension}_${System.nanoTime()}.pcm")
        try {
            MultiTrackMixer.convertFloatFileToInt16Pcm(
                floatFile = floatPcmFile,
                outputPcmFile = tempPcm16,
                applyDither = applyDitherFor16Bit,
            )
            return encode(
                pcmFile = tempPcm16,
                outputFile = outputFile,
                format = format,
                sampleRate = sampleRate,
                channels = channels,
                bitrateKbps = bitrateKbps,
                pcmBitDepth = 16,
                onProgress = onProgress,
            )
        } finally {
            tempPcm16.delete()
        }
    }

    private fun verifyOutputNonEmpty(outputFile: File) {
        if (!outputFile.exists() || outputFile.length() == 0L) {
            throw IllegalStateException("輸出檔案寫入失敗（檔案為空）")
        }
    }

    suspend fun encode(
        pcmFile: File,
        outputFile: File,
        format: OutputFormat,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        pcmBitDepth: Int = 16,
        onProgress: (Float) -> Unit = {},
    ): File {
        outputFile.parentFile?.mkdirs()
        val safeBitDepth = if (pcmBitDepth == 24) 24 else 16
        when (format) {
            OutputFormat.WAV -> encodeWav(pcmFile, outputFile, sampleRate, channels, safeBitDepth, onProgress)
            OutputFormat.AIFF -> encodeAiff(pcmFile, outputFile, sampleRate, channels, safeBitDepth, onProgress)
            OutputFormat.FLAC -> {
                val useCodec = safeBitDepth == 16 && FormatSupport.hasEncoderForMime("audio/flac")
                val ok = if (useCodec) {
                    runCatching {
                        encodeFlacWithCodec(pcmFile, outputFile, sampleRate, channels, onProgress)
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }
                if (!ok || !outputFile.exists() || outputFile.length() < 64L) {
                    encodeFlacPureKotlin(pcmFile, outputFile, sampleRate, channels, safeBitDepth, onProgress)
                }
            }
            OutputFormat.MP3 -> Mp3Encoder.encode(
                pcmFile = pcmFile,
                outputFile = outputFile,
                sampleRate = sampleRate,
                channels = channels,
                bitrateKbps = bitrateKbps,
                onProgress = onProgress,
            )
            OutputFormat.M4A, OutputFormat.MP4 -> encodeWithMediaMuxer(
                pcmFile = pcmFile,
                outputFile = outputFile,
                mimeType = "audio/mp4a-latm",
                muxerOutputFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                sampleRate = sampleRate,
                channels = channels,
                bitrateBps = bitrateKbps.coerceIn(64, 512) * 1000,
                isAac = true,
                onProgress = onProgress,
            )
            OutputFormat.AAC -> encodeAacAdts(
                pcmFile = pcmFile,
                outputFile = outputFile,
                sampleRate = sampleRate,
                channels = channels,
                bitrateBps = bitrateKbps.coerceIn(64, 512) * 1000,
                onProgress = onProgress,
            )
            OutputFormat.THREE_GP -> encodeWithMediaMuxer(
                pcmFile = pcmFile,
                outputFile = outputFile,
                mimeType = "audio/mp4a-latm",
                muxerOutputFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP,
                sampleRate = sampleRate,
                channels = channels,
                bitrateBps = bitrateKbps.coerceIn(64, 192) * 1000,
                isAac = true,
                onProgress = onProgress,
            )
            OutputFormat.OPUS, OutputFormat.OGG -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    throw UnsupportedOperationException("Android 10+ required for Opus/OGG export")
                }
                encodeWithMediaMuxer(
                    pcmFile = pcmFile,
                    outputFile = outputFile,
                    mimeType = "audio/opus",
                    muxerOutputFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitrateBps = bitrateKbps.coerceIn(16, 510) * 1000,
                    isAac = false,
                    onProgress = onProgress,
                )
            }
            OutputFormat.WEBM -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    throw UnsupportedOperationException("Android 10+ required for WebM Opus export")
                }
                encodeWithMediaMuxer(
                    pcmFile = pcmFile,
                    outputFile = outputFile,
                    mimeType = "audio/opus",
                    muxerOutputFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitrateBps = bitrateKbps.coerceIn(16, 510) * 1000,
                    isAac = false,
                    onProgress = onProgress,
                )
            }
            OutputFormat.AMR_WB -> encodeAmrRaw(
                pcmFile = pcmFile,
                outputFile = outputFile,
                mimeType = "audio/amr-wb",
                magicHeader = "#!AMR-WB\n",
                sampleRate = 16000,
                bitrateBps = snapAmrWbBitrate(bitrateKbps),
                onProgress = onProgress,
            )
            OutputFormat.AMR_NB -> encodeAmrRaw(
                pcmFile = pcmFile,
                outputFile = outputFile,
                mimeType = "audio/3gpp",
                magicHeader = "#!AMR\n",
                sampleRate = 8000,
                bitrateBps = snapAmrNbBitrate(bitrateKbps),
                onProgress = onProgress,
            )
            OutputFormat.AU -> encodeAuMuLaw(
                pcmFile = pcmFile,
                outputFile = outputFile,
                sampleRate = sampleRate,
                channels = channels,
                onProgress = onProgress,
            )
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
        bitsPerSample: Int,
        onProgress: (Float) -> Unit,
    ) {
        val inDataSize = pcmFile.length()
        val bytesPerSample = bitsPerSample / 8
        val sampleCount = inDataSize / 2L
        val outDataSize = sampleCount * bytesPerSample
        val byteRate = sampleRate * channels * bytesPerSample
        val blockAlign = (channels * bytesPerSample).toShort()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36L + outDataSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16) // PCM fmt chunk size
            putShort(1) // AudioFormat 1 = PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())
            put("data".toByteArray())
            putInt(outDataSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }.array()

        val inBuf = ByteArray(64 * 1024)
        val out24Buf = if (bitsPerSample == 24) ByteArray((64 * 1024 / 2) * 3) else null
        var copied = 0L
        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            out.write(header)
            BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(inBuf)
                    if (read <= 0) break
                    val aligned = read - (read % 2)
                    if (out24Buf != null) {
                        var op = 0
                        var i = 0
                        while (i < aligned) {
                            // 16-bit LE -> 24-bit LE signed PCM
                            out24Buf[op++] = 0
                            out24Buf[op++] = inBuf[i]
                            out24Buf[op++] = inBuf[i + 1]
                            i += 2
                        }
                        out.write(out24Buf, 0, op)
                    } else {
                        out.write(inBuf, 0, aligned)
                    }
                    copied += aligned
                    onProgress((copied.toFloat() / inDataSize.coerceAtLeast(1L)).coerceIn(0f, 1f))
                }
            }
            out.flush()
        }
        onProgress(1f)
    }

    /**
     * Pure-Kotlin uncompressed 16-bit or 24-bit big-endian AIFF (FORM/AIFF) writer.
     */
    private suspend fun encodeAiff(
        pcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        onProgress: (Float) -> Unit,
    ) {
        val inDataSize = pcmFile.length()
        val bytesPerSample = bitsPerSample / 8
        val sampleCount = inDataSize / 2L
        val outDataSize = sampleCount * bytesPerSample
        val numFrames = sampleCount / channels
        val ssndChunkSize = 8L + outDataSize
        val formChunkSize = 4L + 26L + 8L + ssndChunkSize

        val header = ByteBuffer.allocate(54).order(ByteOrder.BIG_ENDIAN).apply {
            put("FORM".toByteArray(Charsets.US_ASCII))
            putInt(formChunkSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put("AIFF".toByteArray(Charsets.US_ASCII))
            put("COMM".toByteArray(Charsets.US_ASCII))
            putInt(18)
            putShort(channels.toShort())
            putInt(numFrames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            putShort(bitsPerSample.toShort())
            put(AiffConverter.encodeExtended80(sampleRate))
            put("SSND".toByteArray(Charsets.US_ASCII))
            putInt(ssndChunkSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            putInt(0) // offset
            putInt(0) // blockSize
        }.array()

        val inBuf = ByteArray(64 * 1024)
        val outBuf = ByteArray(if (bitsPerSample == 24) (64 * 1024 / 2) * 3 else 64 * 1024)
        var copied = 0L
        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            out.write(header)
            BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(inBuf)
                    if (read <= 0) break
                    val aligned = read - (read % 2)
                    var op = 0
                    var i = 0
                    if (bitsPerSample == 24) {
                        while (i < aligned) {
                            // 16-bit LE -> 24-bit BE signed PCM
                            outBuf[op++] = inBuf[i + 1]
                            outBuf[op++] = inBuf[i]
                            outBuf[op++] = 0
                            i += 2
                        }
                    } else {
                        while (i < aligned) {
                            // Swap 16-bit LE -> BE
                            outBuf[op++] = inBuf[i + 1]
                            outBuf[op++] = inBuf[i]
                            i += 2
                        }
                    }
                    out.write(outBuf, 0, op)
                    copied += aligned
                    onProgress((copied.toFloat() / inDataSize.coerceAtLeast(1L)).coerceIn(0f, 1f))
                }
            }
            if ((outDataSize and 1L) != 0L) out.write(0)
            out.flush()
        }
        onProgress(1f)
    }

    /**
     * Native AAC-LC encoder outputting raw ADTS-framed .aac stream (API 24+).
     */
    private suspend fun encodeAacAdts(
        pcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        bitrateBps: Int,
        onProgress: (Float) -> Unit,
    ) {
        val srIdx = aacSampleRateIndex(sampleRate)
        val codec = MediaCodec.createEncoderByType("audio/mp4a-latm")
        try {
            configureEncoderWithBitrateFallback(
                codec = codec,
                mimeType = "audio/mp4a-latm",
                sampleRate = sampleRate,
                channels = channels,
                requestedBitrateBps = bitrateBps,
                isAac = true,
            )
            codec.start()

            val totalBytes = pcmFile.length().coerceAtLeast(1L)
            val bytesPerFrame = channels * 2
            var bytesReadTotal = 0L
            var totalFramesFed = 0L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            val readBuf = ByteArray(8192)
            val adtsHeader = ByteArray(7)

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
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && outBuf != null && info.size > 0) {
                                val frameLen = info.size + 7
                                writeAdtsHeader(adtsHeader, frameLen, srIdx, channels)
                                out.write(adtsHeader)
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
            onProgress(1f)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /**
     * Native AMR-NB / AMR-WB raw stream encoder with standard #!AMR\n / #!AMR-WB\n file header.
     */
    private suspend fun encodeAmrRaw(
        pcmFile: File,
        outputFile: File,
        mimeType: String,
        magicHeader: String,
        sampleRate: Int,
        bitrateBps: Int,
        onProgress: (Float) -> Unit,
    ) {
        val format = MediaFormat.createAudioFormat(mimeType, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        val codec = MediaCodec.createEncoderByType(mimeType)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val totalBytes = pcmFile.length().coerceAtLeast(1L)
            val bytesPerFrame = 2 // mono 16-bit
            var bytesReadTotal = 0L
            var totalFramesFed = 0L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            val readBuf = ByteArray(2048)

            BufferedOutputStream(FileOutputStream(outputFile), 32 * 1024).use { out ->
                out.write(magicHeader.toByteArray(Charsets.US_ASCII))
                BufferedInputStream(FileInputStream(pcmFile), 32 * 1024).use { input ->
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
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && outBuf != null && info.size > 0) {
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
            onProgress(1f)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    private fun aacSampleRateIndex(sampleRate: Int): Int = when (sampleRate) {
        96000 -> 0
        88200 -> 1
        64000 -> 2
        48000 -> 3
        44100 -> 4
        32000 -> 5
        24000 -> 6
        22050 -> 7
        16000 -> 8
        12000 -> 9
        11025 -> 10
        8000 -> 11
        else -> 3 // default 48 kHz
    }

    private fun writeAdtsHeader(packet: ByteArray, packetLen: Int, freqIdx: Int, chanCfg: Int) {
        val profile = 2 // AAC-LC
        packet[0] = 0xFF.toByte()
        packet[1] = 0xF9.toByte()
        packet[2] = (((profile - 1) shl 6) + (freqIdx shl 2) + (chanCfg shr 2)).toByte()
        packet[3] = (((chanCfg and 3) shl 6) + (packetLen shr 11)).toByte()
        packet[4] = ((packetLen and 0x7FF) shr 3).toByte()
        packet[5] = (((packetLen and 7) shl 5) + 0x1F).toByte()
        packet[6] = 0xFC.toByte()
    }

    private fun snapAmrWbBitrate(kbps: Int): Int = when {
        kbps <= 13 -> 12650
        kbps <= 17 -> 15850
        kbps <= 21 -> 19850
        else -> 23850
    }

    private fun snapAmrNbBitrate(kbps: Int): Int = when {
        kbps <= 5 -> 5150
        kbps <= 7 -> 6700
        kbps <= 9 -> 7950
        kbps <= 11 -> 10200
        else -> 12200
    }

    /**
     * Configures a MediaCodec audio encoder with highest quality parameters (e.g. Opus complexity 10)
     * and gracefully steps down bitrate if the device codec rejects an extreme bitrate at the given
     * sample rate / channel count.
     */
    private fun configureEncoderWithBitrateFallback(
        codec: MediaCodec,
        mimeType: String,
        sampleRate: Int,
        channels: Int,
        requestedBitrateBps: Int,
        isAac: Boolean,
    ) {
        val candidates = linkedSetOf<Int>().apply {
            add(requestedBitrateBps)
            if (isAac) {
                listOf(384_000, 320_000, 256_000, 192_000, 160_000, 128_000).forEach {
                    if (it < requestedBitrateBps) add(it)
                }
            } else {
                listOf(320_000, 256_000, 192_000, 160_000, 128_000).forEach {
                    if (it < requestedBitrateBps) add(it)
                }
            }
        }
        var lastError: Throwable? = null
        val isOpus = mimeType.equals("audio/opus", ignoreCase = true)
        for (bps in candidates) {
            val tryWithComplexity = isOpus && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            val attemptFlags = if (tryWithComplexity) listOf(true, false) else listOf(false)
            for (useComplexity in attemptFlags) {
                val format = MediaFormat.createAudioFormat(mimeType, sampleRate, channels).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, bps)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
                    if (isAac) {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    }
                    if (useComplexity) {
                        setInteger(MediaFormat.KEY_COMPLEXITY, 10)
                    }
                }
                try {
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    return
                } catch (t: Throwable) {
                    lastError = t
                    runCatching { codec.reset() }
                }
            }
        }
        throw lastError ?: IllegalStateException("無法設定音訊編碼器 ($mimeType)")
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
        val codec = MediaCodec.createEncoderByType(mimeType)
        val muxer = MediaMuxer(outputFile.absolutePath, muxerOutputFormat)
        var muxerStarted = false
        var trackIndex = -1

        try {
            configureEncoderWithBitrateFallback(
                codec = codec,
                mimeType = mimeType,
                sampleRate = sampleRate,
                channels = channels,
                requestedBitrateBps = bitrateBps,
                isAac = isAac,
            )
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
            setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 8)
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
            // Verify RFC 9639 header, STREAMINFO fields, totalSamples, and audio frame sync
            val flacInfo = FlacHeaderInspector.inspect(outputFile)
            if (flacInfo?.isStandardPlayable(expectedBitDepth = 16) != true) {
                throw IllegalStateException("FLAC encoder emitted invalid stream header: $flacInfo")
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
        bitsPerSample: Int,
        onProgress: (Float) -> Unit,
    ) {
        val blockSize = 4096
        val inBytesPerFrame = channels * 2
        val totalFrames = pcmFile.length() / inBytesPerFrame
        val md5 = MessageDigest.getInstance("MD5")
        val inBuf = ByteArray(blockSize * inBytesPerFrame)
        val md5Scratch24 = if (bitsPerSample == 24) ByteArray(blockSize * channels * 3) else null

        var frameNumber = 0L
        var minFrameSize = Int.MAX_VALUE
        var maxFrameSize = 0
        var processedFrames = 0L

        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            // "fLaC" magic + last-metadata-block STREAMINFO placeholder (42 bytes total)
            out.write("fLaC".toByteArray())
            out.write(ByteArray(38))

            BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = readBlockFully(input, inBuf, inBuf.size)
                    if (read <= 0) break
                    val aligned = read - (read % inBytesPerFrame)
                    if (aligned <= 0) break
                    if (md5Scratch24 != null) {
                        var op = 0
                        var i = 0
                        while (i < aligned) {
                            md5Scratch24[op++] = 0
                            md5Scratch24[op++] = inBuf[i]
                            md5Scratch24[op++] = inBuf[i + 1]
                            i += 2
                        }
                        md5.update(md5Scratch24, 0, op)
                    } else {
                        md5.update(inBuf, 0, aligned)
                    }

                    val framesInBlock = aligned / inBytesPerFrame
                    val frameBytes = buildVerbatimFlacFrame(
                        pcmBytes = inBuf,
                        frames = framesInBlock,
                        sampleRate = sampleRate,
                        channels = channels,
                        bitsPerSample = bitsPerSample,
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
        }

        // Patch STREAMINFO metadata block at offset 4 after output stream is fully closed
        val safeMinBlock = min(blockSize, processedFrames.toInt().coerceAtLeast(16))
        val streamInfo = buildStreamInfo(
            minBlockSize = safeMinBlock,
            maxBlockSize = blockSize,
            minFrameSize = if (minFrameSize == Int.MAX_VALUE) 0 else minFrameSize,
            maxFrameSize = maxFrameSize,
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            totalSamples = processedFrames,
            md5Digest = md5.digest(),
        )
        RandomAccessFile(outputFile, "rw").use { raf ->
            raf.seek(4)
            raf.write(streamInfo)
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
        bitsPerSample: Int,
        frameNumber: Long,
    ): ByteArray {
        val header = ArrayList<Byte>(20)
        header.add(0xFF.toByte())
        header.add(0xF8.toByte()) // fixed blocksize sync code
        val bsCode = if (frames == 4096) 0x0C else 0x07 // 0x07 = 16-bit (blockSize-1) follows
        // RFC 9639 §9.1.1 sample rate codes
        val srCode = when (sampleRate) {
            192000 -> 0x0C // 8-bit sample rate in kHz follows (192)
            176400 -> 0x0E // 16-bit sample rate in tens of Hz follows (17640)
            96000 -> 0x0B
            88200 -> 0x0E // 16-bit sample rate in tens of Hz follows (8820)
            48000 -> 0x0A
            44100 -> 0x09
            32000 -> 0x08
            24000 -> 0x07
            22050 -> 0x06
            16000 -> 0x05
            8000 -> 0x04
            else -> 0x00
        }
        header.add(((bsCode shl 4) or srCode).toByte())
        val chCode = (channels - 1) and 0x0F
        val bpsCode = if (bitsPerSample == 24) 0x06 else 0x04
        header.add(((chCode shl 4) or (bpsCode shl 1)).toByte())
        // UTF-8 coded frame number
        header.addAll(encodeUtf8Number(frameNumber).toList())
        if (bsCode == 0x07) {
            val n = frames - 1
            header.add(((n shr 8) and 0xFF).toByte())
            header.add((n and 0xFF).toByte())
        }
        when (srCode) {
            0x0C -> header.add((sampleRate / 1000).toByte())
            0x0E -> {
                val tens = sampleRate / 10
                header.add(((tens shr 8) and 0xFF).toByte())
                header.add((tens and 0xFF).toByte())
            }
        }
        val headerArr = header.toByteArray()
        val crc8 = computeCrc8(headerArr)

        // Subframe bytes (each channel VERBATIM: 1 byte header 0x02 + big-endian 16/24-bit samples)
        val outBytesPerSample = if (bitsPerSample == 24) 3 else 2
        val payloadSize = channels * (1 + frames * outBytesPerSample)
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
                if (bitsPerSample == 24) {
                    frame[pos++] = 0
                }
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

    /**
     * Pure-Kotlin Sun .snd / .au encoder using ITU-T G.711 8-bit μ-law lossy compression (2:1 ratio).
     */
    private suspend fun encodeAuMuLaw(
        pcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit,
    ) {
        val inDataSize = pcmFile.length()
        val sampleCount = inDataSize / 2L
        val dataSize = sampleCount.coerceAtMost(0xFFFFFFFFL).toInt()

        val header = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0x2E736E64) // ".snd" magic
            putInt(24)         // data offset
            putInt(dataSize)   // data size in bytes (1 byte/sample)
            putInt(1)          // encoding = 1 (8-bit ITU-T G.711 mu-law)
            putInt(sampleRate)
            putInt(channels)
        }.array()

        val inBuf = ByteArray(64 * 1024)
        val outBuf = ByteArray(32 * 1024)
        var copied = 0L

        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            out.write(header)
            BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(inBuf)
                    if (read <= 0) break
                    val aligned = read - (read % 2)
                    var op = 0
                    var i = 0
                    while (i < aligned) {
                        val lo = inBuf[i].toInt() and 0xFF
                        val hi = inBuf[i + 1].toInt() shl 8
                        val sample = (hi or lo).toShort().toInt()
                        outBuf[op++] = linearToMuLaw(sample)
                        i += 2
                    }
                    out.write(outBuf, 0, op)
                    copied += aligned
                    onProgress((copied.toFloat() / inDataSize.coerceAtLeast(1L)).coerceIn(0f, 1f))
                }
            }
            out.flush()
        }
        onProgress(1f)
    }

    internal fun linearToMuLaw(sample: Int): Byte {
        val bias = 0x84 // 132
        val clip = 32635
        val sign = if (sample < 0) 0x80 else 0x00
        var magnitude = if (sample < 0) -sample else sample
        if (magnitude > clip) magnitude = clip
        magnitude += bias

        var exponent = 7
        var mask = 0x4000
        while (exponent > 0 && (magnitude and mask) == 0) {
            exponent--
            mask = mask ushr 1
        }
        val mantissa = (magnitude shr (exponent + 3)) and 0x0F
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    /**
     * Writes TRUE 24-bit signed little-endian WAV directly from 32-bit float PCM (no 16-bit truncation).
     */
    private suspend fun encodeWav24FromFloat(
        floatPcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit,
    ) {
        val inDataSize = floatPcmFile.length()
        val sampleCount = inDataSize / 4L
        val outDataSize = sampleCount * 3L
        val byteRate = sampleRate * channels * 3
        val blockAlign = (channels * 3).toShort()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + outDataSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(24)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(outDataSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }.array()

        val inBuf = ByteArray(64 * 1024)
        val inBb = ByteBuffer.wrap(inBuf).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteArray((64 * 1024 / 4) * 3)
        var copied = 0L

        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            out.write(header)
            BufferedInputStream(FileInputStream(floatPcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(inBuf)
                    if (read <= 0) break
                    val samples = read / 4
                    var op = 0
                    for (i in 0 until samples) {
                        val s24 = MultiTrackMixer.floatToInt24Sample(inBb.getFloat(i * 4))
                        outBuf[op++] = (s24 and 0xFF).toByte()
                        outBuf[op++] = ((s24 shr 8) and 0xFF).toByte()
                        outBuf[op++] = ((s24 shr 16) and 0xFF).toByte()
                    }
                    out.write(outBuf, 0, op)
                    copied += samples * 4L
                    onProgress((copied.toFloat() / inDataSize.coerceAtLeast(1L)).coerceIn(0f, 1f))
                }
            }
            out.flush()
        }
        onProgress(1f)
    }

    /**
     * Writes TRUE 24-bit signed big-endian AIFF directly from 32-bit float PCM (no 16-bit truncation).
     */
    private suspend fun encodeAiff24FromFloat(
        floatPcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit,
    ) {
        val inDataSize = floatPcmFile.length()
        val sampleCount = inDataSize / 4L
        val outDataSize = sampleCount * 3L
        val numFrames = sampleCount / channels
        val ssndChunkSize = 8L + outDataSize
        val formChunkSize = 4L + 26L + 8L + ssndChunkSize

        val header = ByteBuffer.allocate(54).order(ByteOrder.BIG_ENDIAN).apply {
            put("FORM".toByteArray(Charsets.US_ASCII))
            putInt(formChunkSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put("AIFF".toByteArray(Charsets.US_ASCII))
            put("COMM".toByteArray(Charsets.US_ASCII))
            putInt(18)
            putShort(channels.toShort())
            putInt(numFrames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            putShort(24)
            put(AiffConverter.encodeExtended80(sampleRate))
            put("SSND".toByteArray(Charsets.US_ASCII))
            putInt(ssndChunkSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            putInt(0)
            putInt(0)
        }.array()

        val inBuf = ByteArray(64 * 1024)
        val inBb = ByteBuffer.wrap(inBuf).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteArray((64 * 1024 / 4) * 3)
        var copied = 0L

        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            out.write(header)
            BufferedInputStream(FileInputStream(floatPcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(inBuf)
                    if (read <= 0) break
                    val samples = read / 4
                    var op = 0
                    for (i in 0 until samples) {
                        val s24 = MultiTrackMixer.floatToInt24Sample(inBb.getFloat(i * 4))
                        outBuf[op++] = ((s24 shr 16) and 0xFF).toByte()
                        outBuf[op++] = ((s24 shr 8) and 0xFF).toByte()
                        outBuf[op++] = (s24 and 0xFF).toByte()
                    }
                    out.write(outBuf, 0, op)
                    copied += samples * 4L
                    onProgress((copied.toFloat() / inDataSize.coerceAtLeast(1L)).coerceIn(0f, 1f))
                }
            }
            if ((outDataSize and 1L) != 0L) out.write(0)
            out.flush()
        }
        onProgress(1f)
    }

    /**
     * Writes spec-compliant TRUE 24-bit lossless FLAC directly from 32-bit float PCM
     * with valid CRC-8, CRC-16, and exact 24-bit little-endian MD5 signature.
     */
    private suspend fun encodeFlac24FromFloat(
        floatPcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        onProgress: (Float) -> Unit,
    ) {
        val blockSize = 4096
        val inBytesPerFrame = channels * 4
        val totalFrames = floatPcmFile.length() / inBytesPerFrame
        val md5 = MessageDigest.getInstance("MD5")
        val inBuf = ByteArray(blockSize * inBytesPerFrame)
        val inBb = ByteBuffer.wrap(inBuf).order(ByteOrder.LITTLE_ENDIAN)
        val samples24 = IntArray(blockSize * channels)
        val md5Buf = ByteArray(blockSize * channels * 3)

        var frameNumber = 0L
        var minFrameSize = Int.MAX_VALUE
        var maxFrameSize = 0
        var processedFrames = 0L

        BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
            out.write("fLaC".toByteArray())
            out.write(ByteArray(38))

            BufferedInputStream(FileInputStream(floatPcmFile), 64 * 1024).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = readBlockFully(input, inBuf, inBuf.size)
                    if (read <= 0) break
                    val aligned = read - (read % inBytesPerFrame)
                    if (aligned <= 0) break

                    val framesInBlock = aligned / inBytesPerFrame
                    val sampleCount = framesInBlock * channels
                    var mp = 0
                    for (i in 0 until sampleCount) {
                        val s24 = MultiTrackMixer.floatToInt24Sample(inBb.getFloat(i * 4))
                        samples24[i] = s24
                        md5Buf[mp++] = (s24 and 0xFF).toByte()
                        md5Buf[mp++] = ((s24 shr 8) and 0xFF).toByte()
                        md5Buf[mp++] = ((s24 shr 16) and 0xFF).toByte()
                    }
                    md5.update(md5Buf, 0, mp)

                    val frameBytes = buildVerbatimFlac24Frame(
                        samples24 = samples24,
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
        }

        val safeMinBlock = min(blockSize, processedFrames.toInt().coerceAtLeast(16))
        val streamInfo = buildStreamInfo(
            minBlockSize = safeMinBlock,
            maxBlockSize = blockSize,
            minFrameSize = if (minFrameSize == Int.MAX_VALUE) 0 else minFrameSize,
            maxFrameSize = maxFrameSize,
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = 24,
            totalSamples = processedFrames,
            md5Digest = md5.digest(),
        )
        RandomAccessFile(outputFile, "rw").use { raf ->
            raf.seek(4)
            raf.write(streamInfo)
        }
        onProgress(1f)
    }

    private fun buildVerbatimFlac24Frame(
        samples24: IntArray,
        frames: Int,
        sampleRate: Int,
        channels: Int,
        frameNumber: Long,
    ): ByteArray {
        val header = ArrayList<Byte>(20)
        header.add(0xFF.toByte())
        header.add(0xF8.toByte())
        val bsCode = if (frames == 4096) 0x0C else 0x07
        val srCode = when (sampleRate) {
            192000 -> 0x0C
            176400 -> 0x0E
            96000 -> 0x0B
            88200 -> 0x0E
            48000 -> 0x0A
            44100 -> 0x09
            32000 -> 0x08
            24000 -> 0x07
            22050 -> 0x06
            16000 -> 0x05
            8000 -> 0x04
            else -> 0x00
        }
        header.add(((bsCode shl 4) or srCode).toByte())
        val chCode = (channels - 1) and 0x0F
        header.add(((chCode shl 4) or (0x06 shl 1)).toByte()) // 24-bit bpsCode = 0x06
        header.addAll(encodeUtf8Number(frameNumber).toList())
        if (bsCode == 0x07) {
            val n = frames - 1
            header.add(((n shr 8) and 0xFF).toByte())
            header.add((n and 0xFF).toByte())
        }
        when (srCode) {
            0x0C -> header.add((sampleRate / 1000).toByte())
            0x0E -> {
                val tens = sampleRate / 10
                header.add(((tens shr 8) and 0xFF).toByte())
                header.add((tens and 0xFF).toByte())
            }
        }
        val headerArr = header.toByteArray()
        val crc8 = computeCrc8(headerArr)

        val payloadSize = channels * (1 + frames * 3)
        val frame = ByteArray(headerArr.size + 1 + payloadSize + 2)
        System.arraycopy(headerArr, 0, frame, 0, headerArr.size)
        var pos = headerArr.size
        frame[pos++] = crc8.toByte()

        for (c in 0 until channels) {
            frame[pos++] = 0x02 // SUBFRAME_VERBATIM
            for (f in 0 until frames) {
                val s24 = samples24[f * channels + c]
                frame[pos++] = ((s24 shr 16) and 0xFF).toByte()
                frame[pos++] = ((s24 shr 8) and 0xFF).toByte()
                frame[pos++] = (s24 and 0xFF).toByte()
            }
        }
        val crc16 = computeCrc16(frame, pos)
        frame[pos++] = ((crc16 shr 8) and 0xFF).toByte()
        frame[pos] = (crc16 and 0xFF).toByte()
        return frame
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
