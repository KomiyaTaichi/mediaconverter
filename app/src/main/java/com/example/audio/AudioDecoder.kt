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
        val sourceBitDepth: Int = 16,
    )

    /**
     * Decodes any supported audio track (including 8/16/24/32-bit & float WAV/AIFF and all
     * MediaCodec formats) into interleaved 32-bit IEEE float little-endian PCM at the requested
     * sample rate and channel count using a band-limited windowed-sinc resampler.
     */
    suspend fun decodeTrackToFloatPcm(
        track: AudioTrackItem,
        outputFloatFile: File,
        targetSampleRate: Int,
        targetChannels: Int,
        onProgress: (Float) -> Unit = {},
    ): DecodedInfo {
        outputFloatFile.parentFile?.mkdirs()
        val srcFile = File(track.sourcePath)

        // Primary path: native FFmpeg decoder (bit-exact FLAC/ALAC/WAV/AIFF/APE/WV/Opus/Vorbis/AAC/MP3,
        // no vendor MediaCodec quirks). Falls through cleanly if unavailable or on error.
        if (FfmpegEngine.isAvailable()) {
            val ffDecoded = runCatching {
                FfmpegEngine.decodeTrackToFloatPcm(
                    track = track,
                    outputFloatFile = outputFloatFile,
                    targetSampleRate = targetSampleRate,
                    targetChannels = targetChannels,
                    onProgress = onProgress,
                )
            }.getOrNull()
            if (ffDecoded != null) return ffDecoded
        }

        // Direct RIFF/WAVE fast-path: handles 8/16/24/32-bit integer and 32/64-bit IEEE float accurately
        val wavInfo = if (track.containerTrackIndex == 0 && WavPcmReader.isWavFile(srcFile)) {
            WavPcmReader.inspectInfo(srcFile)
        } else {
            null
        }
        if (wavInfo != null) {
            val resampler = FloatResampler(wavInfo.sampleRate, wavInfo.channels, targetSampleRate, targetChannels)
            val totalFrames = wavInfo.frameCount.coerceAtLeast(1L)
            var readFrames = 0L
            var writtenFrames = 0L
            var cancelledOrFailed: Throwable? = null

            BufferedOutputStream(FileOutputStream(outputFloatFile), 64 * 1024).use { out ->
                val corCtx = currentCoroutineContext()
                WavPcmReader.streamFloatChunks(srcFile, wavInfo) { chunk, frames ->
                    try {
                        corCtx.ensureActive()
                    } catch (t: Throwable) {
                        cancelledOrFailed = t
                        return@streamFloatChunks false
                    }
                    val converted = resampler.process(chunk)
                    if (converted.isNotEmpty()) {
                        writeFloats(out, converted)
                        writtenFrames += converted.size / targetChannels
                    }
                    readFrames += frames
                    onProgress((readFrames.toFloat() / totalFrames).coerceIn(0f, 0.99f))
                    true
                }
                cancelledOrFailed?.let { throw it }
                val tail = resampler.flush()
                if (tail.isNotEmpty()) {
                    writeFloats(out, tail)
                    writtenFrames += tail.size / targetChannels
                }
                out.flush()
            }
            onProgress(1f)
            return DecodedInfo(
                pcmFile = outputFloatFile,
                frameCount = writtenFrames,
                sampleRate = targetSampleRate,
                channels = targetChannels,
                sourceBitDepth = if (wavInfo.isFloat) 32 else wavInfo.bitsPerSample,
            )
        }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var writtenFrames = 0L
        var detectedBitDepth = 16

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

            // Raw PCM passthrough via MediaExtractor (respects KEY_PCM_ENCODING)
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
                val pcmEncoding = detectPcmEncoding(format)
                detectedBitDepth = bitDepthForPcmEncoding(pcmEncoding)
                val resampler = FloatResampler(srcRate, srcCh, targetSampleRate, targetChannels)
                val byteBuf = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)

                BufferedOutputStream(FileOutputStream(outputFloatFile), 64 * 1024).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        byteBuf.clear()
                        val read = extractor.readSampleData(byteBuf, 0)
                        if (read < 0) break
                        byteBuf.position(0)
                        byteBuf.limit(read)
                        val bytes = ByteArray(read)
                        byteBuf.get(bytes)
                        val floats = pcmBytesToFloats(bytes, pcmEncoding)
                        val converted = resampler.process(floats)
                        if (converted.isNotEmpty()) {
                            writeFloats(out, converted)
                            writtenFrames += converted.size / targetChannels
                        }
                        onProgress((extractor.sampleTime.toFloat() / durationUs).coerceIn(0f, 0.99f))
                        extractor.advance()
                    }
                    val tail = resampler.flush()
                    if (tail.isNotEmpty()) {
                        writeFloats(out, tail)
                        writtenFrames += tail.size / targetChannels
                    }
                    out.flush()
                }
                onProgress(1f)
                return DecodedInfo(outputFloatFile, writtenFrames, targetSampleRate, targetChannels, detectedBitDepth)
            }

            // Hint decoder to preserve maximum precision on Android 7+ when supported;
            // negotiated PCM encoding is always verified from codec.outputFormat below.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                (mime.equals("audio/flac", ignoreCase = true) ||
                    mime.equals("audio/alac", ignoreCase = true) ||
                    mime.equals("audio/opus", ignoreCase = true) ||
                    mime.equals("audio/vorbis", ignoreCase = true))
            ) {
                runCatching {
                    format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
                }
            }

            codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(format, null, null, 0)
            } catch (_: Exception) {
                // Retry without float hint if vendor decoder rejects ENCODING_PCM_FLOAT
                val fallbackFormat = extractor.getTrackFormat(safeIndex)
                codec.reset()
                codec.configure(fallbackFormat, null, null, 0)
            }
            codec.start()

            val origFormat = extractor.getTrackFormat(safeIndex)
            var srcRate = if (origFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                origFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                track.sampleRate
            }
            var srcChannels = if (origFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                origFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                track.channelCount
            }
            // IMPORTANT: Always read negotiated PCM encoding from codec.outputFormat, never from
            // the mutated input `format` where ENCODING_PCM_FLOAT was requested as a hint.
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            runCatching {
                val outFmt = codec.outputFormat
                if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                }
                if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
                pcmEncoding = detectPcmEncoding(outFmt)
            }
            detectedBitDepth = bitDepthForPcmEncoding(pcmEncoding)

            var resampler = FloatResampler(srcRate, srcChannels, targetSampleRate, targetChannels)
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            BufferedOutputStream(FileOutputStream(outputFloatFile), 64 * 1024).use { out ->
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
                            val newRate = if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            } else {
                                srcRate
                            }
                            val newChannels = if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            } else {
                                srcChannels
                            }
                            pcmEncoding = detectPcmEncoding(newFmt)
                            detectedBitDepth = bitDepthForPcmEncoding(pcmEncoding)
                            if (newRate != srcRate || newChannels != srcChannels) {
                                val tail = resampler.flush()
                                if (tail.isNotEmpty()) {
                                    writeFloats(out, tail)
                                    writtenFrames += tail.size / targetChannels
                                }
                                srcRate = newRate
                                srcChannels = newChannels
                                resampler = FloatResampler(srcRate, srcChannels, targetSampleRate, targetChannels)
                            }
                        }

                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val chunk = ByteArray(bufferInfo.size)
                                outBuf.get(chunk)
                                val floats = pcmBytesToFloats(chunk, pcmEncoding)
                                val converted = resampler.process(floats)
                                if (converted.isNotEmpty()) {
                                    writeFloats(out, converted)
                                    writtenFrames += converted.size / targetChannels
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
                val tail = resampler.flush()
                if (tail.isNotEmpty()) {
                    writeFloats(out, tail)
                    writtenFrames += tail.size / targetChannels
                }
                out.flush()
            }
            onProgress(1f)
            return DecodedInfo(outputFloatFile, writtenFrames, targetSampleRate, targetChannels, detectedBitDepth)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    suspend fun decodeTrackToPcm(
        track: AudioTrackItem,
        outputPcmFile: File,
        targetSampleRate: Int,
        targetChannels: Int,
        onProgress: (Float) -> Unit = {},
    ): DecodedInfo {
        val tempFloat = File(outputPcmFile.parentFile, "${outputPcmFile.name}.f32")
        try {
            val info = decodeTrackToFloatPcm(
                track = track,
                outputFloatFile = tempFloat,
                targetSampleRate = targetSampleRate,
                targetChannels = targetChannels,
                onProgress = { onProgress(it * 0.9f) },
            )
            MultiTrackMixer.convertFloatFileToInt16Pcm(
                floatFile = tempFloat,
                outputPcmFile = outputPcmFile,
                applyDither = info.sourceBitDepth > 16,
            )
            onProgress(1f)
            return info.copy(pcmFile = outputPcmFile)
        } finally {
            tempFloat.delete()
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
        val srcFile = File(track.sourcePath)
        val wavInfo = if (track.containerTrackIndex == 0 && WavPcmReader.isWavFile(srcFile)) {
            WavPcmReader.inspectInfo(srcFile)
        } else {
            null
        }
        if (wavInfo != null) {
            val outCh = wavInfo.channels.coerceIn(1, 2)
            onFormatReady(wavInfo.sampleRate, outCh)
            val downmixer = FloatResampler(wavInfo.sampleRate, wavInfo.channels, wavInfo.sampleRate, outCh)
            var framesSent = 0L
            WavPcmReader.streamFloatChunks(srcFile, wavInfo) { floats, frames ->
                val readyFloats = downmixer.process(floats)
                val shorts = ShortArray(readyFloats.size)
                for (i in readyFloats.indices) {
                    shorts[i] = (readyFloats[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                val posMs = (framesSent * 1000L) / wavInfo.sampleRate.coerceAtLeast(1)
                framesSent += frames
                onChunk(shorts, posMs)
            }
            return
        }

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
                val enc = detectPcmEncoding(format)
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
                    val shorts = floatsToShorts(pcmBytesToFloats(bytes, enc))
                    val stereoSafe = downmixIfNeeded(shorts, channels)
                    if (!onChunk(stereoSafe, extractor.sampleTime / 1000L)) break
                    extractor.advance()
                }
                return
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var isFloatPcm = runCatching {
                val outFmt = codec.outputFormat
                sampleRate = if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else {
                    sampleRate
                }
                channels = if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else {
                    channels
                }
                outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            }.getOrDefault(false)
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

    private fun detectPcmEncoding(format: MediaFormat): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            return format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        }
        return AudioFormat.ENCODING_PCM_16BIT
    }

    private fun bitDepthForPcmEncoding(encoding: Int): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) return 24
            if (encoding == AudioFormat.ENCODING_PCM_32BIT) return 32
        }
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> 32
            AudioFormat.ENCODING_PCM_8BIT -> 8
            else -> 16
        }
    }

    private fun pcmBytesToFloats(bytes: ByteArray, encoding: Int): FloatArray {
        if (bytes.isEmpty()) return FloatArray(0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) {
                val count = bytes.size / 3
                val out = FloatArray(count)
                WavPcmReader.decodeToFloat(bytes, count, 24, false, out)
                return out
            }
            if (encoding == AudioFormat.ENCODING_PCM_32BIT) {
                val count = bytes.size / 4
                val out = FloatArray(count)
                WavPcmReader.decodeToFloat(bytes, count, 32, false, out)
                return out
            }
        }
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val count = bytes.size / 4
                val out = FloatArray(count)
                WavPcmReader.decodeToFloat(bytes, count, 32, true, out)
                out
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val count = bytes.size
                val out = FloatArray(count)
                WavPcmReader.decodeToFloat(bytes, count, 8, false, out)
                out
            }
            else -> {
                val count = bytes.size / 2
                val out = FloatArray(count)
                WavPcmReader.decodeToFloat(bytes, count, 16, false, out)
                out
            }
        }
    }

    private fun floatsToShorts(floats: FloatArray): ShortArray {
        val shorts = ShortArray(floats.size)
        for (i in floats.indices) {
            val scaled = (floats[i].coerceIn(-1f, 1f) * 32767f)
            shorts[i] = kotlin.math.round(scaled).toInt().coerceIn(-32768, 32767).toShort()
        }
        return shorts
    }

    private fun writeFloats(out: BufferedOutputStream, floats: FloatArray) {
        if (floats.isEmpty()) return
        val bytes = ByteArray(floats.size * 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(floats)
        out.write(bytes)
    }
}
