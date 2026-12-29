package com.example.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import com.example.model.AudioTrackItem
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Decodes any MediaExtractor-supported audio track (Opus, Vorbis, AAC, FLAC, MP3, PCM, etc.)
 * into normalized 16-bit signed little-endian PCM at the requested sample rate and channel count.
 */
object AudioDecoder {

    private const val TIMEOUT_US = 10_000L

    data class DecodedInfo(
        val pcmFile: File,
        val frameCount: Long,
        val sampleRate: Int,
        val channels: Int,
    )

    suspend fun decodeTrackToPcm(
        track: AudioTrackItem,
        outputPcmFile: File,
        targetSampleRate: Int,
        targetChannels: Int,
        onProgress: (Float) -> Unit = {},
    ): DecodedInfo {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var writtenFrames = 0L

        try {
            extractor.setDataSource(track.sourcePath)
            val safeIndex = track.containerTrackIndex.coerceIn(0, (extractor.trackCount - 1).coerceAtLeast(0))
            extractor.selectTrack(safeIndex)
            val format = extractor.getTrackFormat(safeIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("無法讀取音軌 MIME 類型")
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else {
                (track.durationMs * 1000L).coerceAtLeast(1L)
            }

            // Raw PCM passthrough fast-path
            if (mime.equals(MediaFormat.MIMETYPE_AUDIO_RAW, ignoreCase = true)) {
                val srcRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else {
                    targetSampleRate
                }
                val srcCh = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else {
                    targetChannels
                }
                val resampler = PcmResampler(srcRate, srcCh, targetSampleRate, targetChannels)
                val byteBuf = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
                outputPcmFile.parentFile?.mkdirs()
                BufferedOutputStream(FileOutputStream(outputPcmFile), 64 * 1024).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        byteBuf.clear()
                        val read = extractor.readSampleData(byteBuf, 0)
                        if (read < 0) break
                        byteBuf.position(0)
                        byteBuf.limit(read)
                        val samples = ByteArray(read)
                        byteBuf.get(samples)
                        val shortArr = bytesToShorts(samples)
                        val converted = resampler.process(shortArr)
                        writeShorts(out, converted)
                        writtenFrames += converted.size / targetChannels
                        onProgress((extractor.sampleTime.toFloat() / durationUs).coerceIn(0f, 1f))
                        extractor.advance()
                    }
                    out.flush()
                }
                return DecodedInfo(outputPcmFile, writtenFrames, targetSampleRate, targetChannels)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var srcRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                track.sampleRate
            }
            var srcChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                track.channelCount
            }
            var isFloatPcm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                format.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            } else {
                false
            }

            var resampler = PcmResampler(srcRate, srcChannels, targetSampleRate, targetChannels)
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            outputPcmFile.parentFile?.mkdirs()
            BufferedOutputStream(FileOutputStream(outputPcmFile), 64 * 1024).use { out ->
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputDone = true
                                } else {
                                    val pts = extractor.sampleTime.coerceAtLeast(0L)
                                    codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                    extractor.advance()
                                    onProgress((pts.toFloat() / durationUs).coerceIn(0f, 0.99f))
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = codec.outputFormat
                            srcRate = if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            } else {
                                srcRate
                            }
                            srcChannels = if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            } else {
                                srcChannels
                            }
                            isFloatPcm = newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            resampler = PcmResampler(srcRate, srcChannels, targetSampleRate, targetChannels)
                        }

                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val chunk = ByteArray(bufferInfo.size)
                                outBuf.get(chunk)
                                val shorts = if (isFloatPcm) {
                                    floatBytesToShorts(chunk)
                                } else {
                                    bytesToShorts(chunk)
                                }
                                val converted = resampler.process(shorts)
                                writeShorts(out, converted)
                                writtenFrames += converted.size / targetChannels
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
                out.flush()
            }
            onProgress(1f)
            return DecodedInfo(outputPcmFile, writtenFrames, targetSampleRate, targetChannels)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /**
     * Streams decoded 16-bit PCM chunks directly to a callback (used by AudioPreviewPlayer).
     */
    suspend fun streamTrackPcm(
        track: AudioTrackItem,
        onFormatReady: (sampleRate: Int, channels: Int) -> Unit,
        onChunk: (pcmShorts: ShortArray, positionMs: Long) -> Boolean,
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(track.sourcePath)
            val safeIndex = track.containerTrackIndex.coerceIn(0, (extractor.trackCount - 1).coerceAtLeast(0))
            extractor.selectTrack(safeIndex)
            val format = extractor.getTrackFormat(safeIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return

            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                track.sampleRate
            }
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                track.channelCount
            }

            if (mime.equals(MediaFormat.MIMETYPE_AUDIO_RAW, ignoreCase = true)) {
                onFormatReady(sampleRate, channels.coerceIn(1, 2))
                val byteBuf = ByteBuffer.allocateDirect(16 * 1024).order(ByteOrder.LITTLE_ENDIAN)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    byteBuf.clear()
                    val read = extractor.readSampleData(byteBuf, 0)
                    if (read < 0) break
                    val bytes = ByteArray(read)
                    byteBuf.position(0)
                    byteBuf.limit(read)
                    byteBuf.get(bytes)
                    val stereoSafe = downmixIfNeeded(bytesToShorts(bytes), channels)
                    if (!onChunk(stereoSafe, extractor.sampleTime / 1000L)) break
                    extractor.advance()
                }
                return
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var isFloatPcm = false
            var formatReported = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                currentCoroutineContext().ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIdx, 0, sampleSize, extractor.sampleTime.coerceAtLeast(0L), 0,
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = codec.outputFormat
                        sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        } else {
                            sampleRate
                        }
                        channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } else {
                            channels
                        }
                        isFloatPcm = fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        onFormatReady(sampleRate, channels.coerceIn(1, 2))
                        formatReported = true
                    }

                    outIdx >= 0 -> {
                        if (!formatReported) {
                            onFormatReady(sampleRate, channels.coerceIn(1, 2))
                            formatReported = true
                        }
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val chunk = ByteArray(info.size)
                            outBuf.get(chunk)
                            val shorts = if (isFloatPcm) {
                                floatBytesToShorts(chunk)
                            } else {
                                bytesToShorts(chunk)
                            }
                            val readyShorts = downmixIfNeeded(shorts, channels)
                            val keepGoing = onChunk(readyShorts, info.presentationTimeUs / 1000L)
                            if (!keepGoing) {
                                codec.releaseOutputBuffer(outIdx, false)
                                break
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /**
     * Fast waveform peak extraction across [barCount] bins using sparse packet decoding.
     */
    suspend fun extractWaveformPeaks(track: AudioTrackItem, barCount: Int = 48): List<Float> {
        val bins = FloatArray(barCount)
        val durationMs = track.durationMs.coerceAtLeast(1000L)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var decodedSamples = 0
        try {
            extractor.setDataSource(track.sourcePath)
            val safeIndex = track.containerTrackIndex.coerceIn(0, (extractor.trackCount - 1).coerceAtLeast(0))
            extractor.selectTrack(safeIndex)
            val format = extractor.getTrackFormat(safeIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return fallbackWaveform(track.id, barCount)

            // Sample up to 48 evenly distributed points across the track for instant UI rendering
            val useSeekSampling = durationMs > 6000L
            if (useSeekSampling && !mime.equals(MediaFormat.MIMETYPE_AUDIO_RAW, ignoreCase = true)) {
                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var isFloat = false
                for (bin in 0 until barCount) {
                    currentCoroutineContext().ensureActive()
                    val targetUs = ((bin.toLong() * durationMs * 1000L) / barCount)
                    extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    var maxPeak = 0f
                    var attempts = 0
                    while (attempts < 4) {
                        val inIdx = codec.dequeueInputBuffer(3_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val sz = extractor.readSampleData(inBuf, 0)
                                if (sz > 0) {
                                    codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime.coerceAtLeast(0L), 0)
                                    extractor.advance()
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                                }
                            }
                        }
                        val outIdx = codec.dequeueOutputBuffer(info, 4_000L)
                        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val fmt = codec.outputFormat
                            isFloat = fmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        } else if (outIdx >= 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val bytes = ByteArray(info.size)
                                outBuf.get(bytes)
                                val peak = computeChunkPeak(bytes, isFloat)
                                maxPeak = max(maxPeak, peak)
                                decodedSamples++
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (maxPeak > 0f) break
                        }
                        attempts++
                    }
                    bins[bin] = maxPeak
                }
            } else {
                // Short clip: read sequentially
                streamTrackPcm(
                    track = track,
                    onFormatReady = { _, _ -> },
                    onChunk = { shorts, posMs ->
                        val bin = ((posMs * barCount) / durationMs).toInt().coerceIn(0, barCount - 1)
                        var localPeak = 0f
                        var i = 0
                        while (i < shorts.size) {
                            val v = abs(shorts[i].toInt()) / 32768f
                            if (v > localPeak) localPeak = v
                            i += 4
                        }
                        if (localPeak > bins[bin]) bins[bin] = localPeak
                        decodedSamples++
                        true
                    },
                )
            }
        } catch (_: Exception) {
            // Fall through to normalize or fallback
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }

        val maxVal = bins.maxOrNull() ?: 0f
        if (decodedSamples == 0 || maxVal <= 0.0005f) {
            return fallbackWaveform(track.id, barCount)
        }
        return bins.map { (it / maxVal).coerceIn(0.08f, 1f) }
    }

    private fun computeChunkPeak(bytes: ByteArray, isFloat: Boolean): Float {
        var maxPeak = 0f
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (isFloat) {
            val count = bytes.size / 4
            var i = 0
            while (i < count) {
                val v = abs(bb.getFloat(i * 4)).coerceIn(0f, 1f)
                if (v > maxPeak) maxPeak = v
                i += 4
            }
        } else {
            val count = bytes.size / 2
            var i = 0
            while (i < count) {
                val v = abs(bb.getShort(i * 2).toInt()) / 32768f
                if (v > maxPeak) maxPeak = v
                i += 4
            }
        }
        return maxPeak
    }

    private fun fallbackWaveform(seed: String, count: Int): List<Float> {
        var hash = seed.hashCode().toLong()
        return List(count) { i ->
            hash = (hash * 6364136223846793005L + 1442695040888963407L)
            val norm = ((hash ushr 33) and 0xFFFF).toFloat() / 65535f
            val env = kotlin.math.sin((i.toDouble() / count) * Math.PI).toFloat().coerceAtLeast(0.25f)
            (0.18f + norm * 0.72f * env).coerceIn(0.12f, 0.96f)
        }
    }

    private fun downmixIfNeeded(shorts: ShortArray, channels: Int): ShortArray {
        if (channels <= 2) return shorts
        val frames = shorts.size / channels
        val out = ShortArray(frames * 2)
        for (f in 0 until frames) {
            val base = f * channels
            out[f * 2] = shorts[base]
            out[f * 2 + 1] = shorts[base + 1]
        }
        return out
    }

    private fun bytesToShorts(bytes: ByteArray): ShortArray {
        val count = bytes.size / 2
        val shorts = ShortArray(count)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        return shorts
    }

    private fun floatBytesToShorts(bytes: ByteArray): ShortArray {
        val count = bytes.size / 4
        val shorts = ShortArray(count)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val clamped = bb.getFloat(i * 4).coerceIn(-1f, 1f)
            shorts[i] = (clamped * 32767f).toInt().toShort()
        }
        return shorts
    }

    private fun writeShorts(out: BufferedOutputStream, shorts: ShortArray) {
        if (shorts.isEmpty()) return
        val bytes = ByteArray(shorts.size * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts)
        out.write(bytes)
    }

    /**
     * Converts channel layout (mono / stereo / multichannel) and sample rate linearly.
     */
    private class PcmResampler(
        private val srcRate: Int,
        private val srcChannels: Int,
        private val dstRate: Int,
        private val dstChannels: Int,
    ) {
        private var fracPos = 0.0
        private val step = srcRate.toDouble() / dstRate.toDouble()

        fun process(input: ShortArray): ShortArray {
            if (input.isEmpty()) return ShortArray(0)
            val safeSrcCh = srcChannels.coerceAtLeast(1)
            val srcFrames = input.size / safeSrcCh
            if (srcFrames <= 0) return ShortArray(0)

            // Fast path when sample rate and channels match
            if (srcRate == dstRate && safeSrcCh == dstChannels) {
                return input
            }

            // First convert channels per frame into temporary stereo/mono buffer
            val chConverted = ShortArray(srcFrames * dstChannels)
            for (f in 0 until srcFrames) {
                val base = f * safeSrcCh
                if (dstChannels == 1) {
                    var sum = 0
                    for (c in 0 until safeSrcCh) {
                        sum += input[base + c].toInt()
                    }
                    chConverted[f] = (sum / safeSrcCh).coerceIn(-32768, 32767).toShort()
                } else {
                    if (safeSrcCh == 1) {
                        val s = input[base]
                        chConverted[f * 2] = s
                        chConverted[f * 2 + 1] = s
                    } else {
                        chConverted[f * 2] = input[base]
                        chConverted[f * 2 + 1] = input[base + 1]
                    }
                }
            }

            if (srcRate == dstRate) {
                return chConverted
            }

            val outFramesList = ArrayList<Short>(((srcFrames / step).toInt() + 8) * dstChannels)
            var pos = fracPos
            val maxFrame = (srcFrames - 1).coerceAtLeast(0)
            while (pos < srcFrames.toDouble()) {
                val idx0 = min(pos.toInt(), maxFrame)
                val idx1 = min(idx0 + 1, maxFrame)
                val t = (pos - idx0).toFloat()
                for (c in 0 until dstChannels) {
                    val s0 = chConverted[idx0 * dstChannels + c].toFloat()
                    val s1 = chConverted[idx1 * dstChannels + c].toFloat()
                    val interp = (s0 + (s1 - s0) * t).toInt().coerceIn(-32768, 32767).toShort()
                    outFramesList.add(interp)
                }
                pos += step
            }
            fracPos = pos - srcFrames
            val out = ShortArray(outFramesList.size)
            for (i in outFramesList.indices) out[i] = outFramesList[i]
            return out
        }
    }
}
