package com.example.audio

import com.example.model.AudioTrackItem
import com.example.model.MergeMode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Full 32-bit floating-point multi-track audio mixer & mastering stage.
 *
 * Improvements over legacy 16-bit mixer:
 * - C¹-continuous smooth-knee soft limiter (zero step discontinuity or harsh crackle).
 * - True 32-bit float intermediate output so 24-bit WAV / AIFF / FLAC preserve full precision.
 * - Optional TPDF dithering + proper rounding when quantizing down to 16-bit PCM.
 */
object MultiTrackMixer {

    data class TrackPcmSource(
        val track: AudioTrackItem,
        val pcmFile: File,
        val frameCount: Long,
        val isFloatPcm: Boolean = false,
    )

    data class MixResult(
        val mixedPcmFile: File,
        val totalFrames: Long,
        val durationMs: Long,
        val peakAmplitude: Float,
        val dspModified: Boolean = false,
    )

    private const val CHUNK_FRAMES = 4096
    private const val TARGET_PEAK = 0.944f // ~ -0.5 dBFS

    /**
     * C¹-continuous smooth-knee soft limiter.
     * - Linear and untouched for |x| <= threshold (bit-transparent).
     * - Smoothly approaches ±1.0f above threshold with matching slope (1.0) at the knee.
     */
    internal fun softLimit(x: Float, threshold: Float = 0.85f): Float {
        val a = abs(x)
        if (a <= threshold) return x
        val safeThresh = threshold.coerceIn(0.1f, 0.99f)
        val headroom = 1f - safeThresh
        val excess = (a - safeThresh) / headroom
        val compressed = safeThresh + headroom * tanh(excess.toDouble()).toFloat()
        return if (x < 0f) -compressed else compressed
    }

    /**
     * Mixes either 32-bit float LE or 16-bit LE track sources and writes a 32-bit IEEE float LE
     * mixed file preserving full headroom and sub-16-bit resolution.
     */
    suspend fun mixFloat(
        sources: List<TrackPcmSource>,
        outputFloatFile: File,
        sampleRate: Int,
        channels: Int,
        mergeMode: MergeMode,
        enableSoftLimiter: Boolean,
        enableNormalize: Boolean,
        onProgress: (Float) -> Unit = {},
    ): MixResult {
        val anySolo = sources.any { it.track.isSolo }
        val activeSources = sources.filter { src ->
            if (anySolo) src.track.isSolo else !src.track.isMuted
        }

        if (activeSources.isEmpty()) {
            outputFloatFile.parentFile?.mkdirs()
            outputFloatFile.writeBytes(ByteArray(0))
            return MixResult(outputFloatFile, 0L, 0L, 0f, dspModified = false)
        }

        val tempFloatFile = File(outputFloatFile.parentFile, "${outputFloatFile.name}.rawf32")
        val totalFrames: Long
        var maxPeak = 0f
        var dspModified = activeSources.size > 1 ||
            activeSources.any { it.track.gain != 1f || it.track.pan != 0f || it.track.offsetMs != 0L }

        try {
            if (mergeMode == MergeMode.OVERLAY) {
                val trackOffsets = activeSources.map { (it.track.offsetMs * sampleRate) / 1000L }
                totalFrames = activeSources.indices.maxOf { i ->
                    trackOffsets[i] + activeSources[i].frameCount
                }

                // Equal-power pan gains (at center pan=0, cos(pi/4)*sqrt(2) == 1.0 exact)
                val leftGains = FloatArray(activeSources.size)
                val rightGains = FloatArray(activeSources.size)
                activeSources.forEachIndexed { idx, src ->
                    val g = src.track.gain.coerceIn(0f, 2f)
                    if (channels == 1) {
                        leftGains[idx] = g
                        rightGains[idx] = g
                    } else if (src.track.pan == 0f) {
                        leftGains[idx] = g
                        rightGains[idx] = g
                    } else {
                        val angle = ((src.track.pan.coerceIn(-1f, 1f) + 1f) * 0.25f * PI).toFloat()
                        leftGains[idx] = g * cos(angle) * 1.4142135f
                        rightGains[idx] = g * sin(angle) * 1.4142135f
                    }
                }

                val readers = activeSources.map {
                    BufferedInputStream(FileInputStream(it.pcmFile), 64 * 1024)
                }
                val mixBuf = FloatArray(CHUNK_FRAMES * channels)
                val rawBufs = Array(activeSources.size) { idx ->
                    val bpf = channels * if (activeSources[idx].isFloatPcm) 4 else 2
                    ByteArray(CHUNK_FRAMES * bpf)
                }
                val outBytes = ByteArray(CHUNK_FRAMES * channels * 4)
                val outByteBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)

                try {
                    BufferedOutputStream(FileOutputStream(tempFloatFile), 64 * 1024).use { floatOut ->
                        var currentFrame = 0L
                        while (currentFrame < totalFrames) {
                            currentCoroutineContext().ensureActive()
                            val framesThisChunk = min(CHUNK_FRAMES.toLong(), totalFrames - currentFrame).toInt()
                            val sampleCount = framesThisChunk * channels
                            for (i in 0 until sampleCount) mixBuf[i] = 0f

                            for (sIdx in activeSources.indices) {
                                val src = activeSources[sIdx]
                                val startOffset = trackOffsets[sIdx]
                                val srcEnd = startOffset + src.frameCount
                                val chunkEnd = currentFrame + framesThisChunk
                                if (chunkEnd <= startOffset || currentFrame >= srcEnd) continue

                                val overlapStartFrame = max(currentFrame, startOffset)
                                val overlapEndFrame = min(chunkEnd, srcEnd)
                                val framesToRead = (overlapEndFrame - overlapStartFrame).toInt()
                                if (framesToRead <= 0) continue

                                val dstFrameOffset = (overlapStartFrame - currentFrame).toInt()
                                val bytesPerSample = if (src.isFloatPcm) 4 else 2
                                val bytesToRead = framesToRead * channels * bytesPerSample
                                val buf = rawBufs[sIdx]
                                val read = readFully(readers[sIdx], buf, bytesToRead)
                                if (read <= 0) continue

                                val framesRead = read / (channels * bytesPerSample)
                                val lg = leftGains[sIdx]
                                val rg = rightGains[sIdx]
                                val bb = ByteBuffer.wrap(buf, 0, read).order(ByteOrder.LITTLE_ENDIAN)

                                if (channels == 1) {
                                    for (f in 0 until framesRead) {
                                        val s = if (src.isFloatPcm) {
                                            bb.getFloat(f * 4)
                                        } else {
                                            bb.getShort(f * 2).toFloat() / 32768f
                                        }
                                        mixBuf[dstFrameOffset + f] += s * lg
                                    }
                                } else if (channels == 2) {
                                    for (f in 0 until framesRead) {
                                        val l: Float
                                        val r: Float
                                        if (src.isFloatPcm) {
                                            l = bb.getFloat(f * 8) * lg
                                            r = bb.getFloat(f * 8 + 4) * rg
                                        } else {
                                            l = (bb.getShort(f * 4).toFloat() / 32768f) * lg
                                            r = (bb.getShort(f * 4 + 2).toFloat() / 32768f) * rg
                                        }
                                        val dst = (dstFrameOffset + f) * 2
                                        mixBuf[dst] += l
                                        mixBuf[dst + 1] += r
                                    }
                                } else {
                                    val g = src.track.gain.coerceIn(0f, 2f)
                                    val frameBytes = channels * bytesPerSample
                                    for (f in 0 until framesRead) {
                                        val srcBase = f * frameBytes
                                        val dstBase = (dstFrameOffset + f) * channels
                                        for (c in 0 until channels) {
                                            val sample = if (src.isFloatPcm) {
                                                bb.getFloat(srcBase + c * 4)
                                            } else {
                                                bb.getShort(srcBase + c * 2).toFloat() / 32768f
                                            }
                                            val gain = when (c) {
                                                0 -> lg
                                                1 -> rg
                                                else -> g
                                            }
                                            mixBuf[dstBase + c] += sample * gain
                                        }
                                    }
                                }
                            }

                            outByteBuf.clear()
                            for (i in 0 until sampleCount) {
                                val v = mixBuf[i].let { if (it.isFinite()) it else 0f }
                                val a = abs(v)
                                if (a > maxPeak) maxPeak = a
                                outByteBuf.putFloat(v)
                            }
                            floatOut.write(outBytes, 0, sampleCount * 4)
                            currentFrame += framesThisChunk
                            onProgress((currentFrame.toFloat() / totalFrames.coerceAtLeast(1L)) * 0.65f)
                        }
                        floatOut.flush()
                    }
                } finally {
                    readers.forEach { runCatching { it.close() } }
                }
            } else {
                // CONCATENATE mode: gentle 5ms fade edges only when concatenating multiple tracks
                val applyCrossfade = activeSources.size > 1
                if (applyCrossfade) dspModified = true
                totalFrames = activeSources.sumOf { it.frameCount }
                val fadeFrames = if (applyCrossfade) (sampleRate * 0.005).toInt().coerceAtLeast(16) else 0
                val outBytes = ByteArray(CHUNK_FRAMES * channels * 4)
                val outByteBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)

                BufferedOutputStream(FileOutputStream(tempFloatFile), 64 * 1024).use { floatOut ->
                    var processedFrames = 0L
                    for (src in activeSources) {
                        val bytesPerSample = if (src.isFloatPcm) 4 else 2
                        val rawBytes = ByteArray(CHUNK_FRAMES * channels * bytesPerSample)
                        val g = src.track.gain.coerceIn(0f, 2f)
                        val lg: Float
                        val rg: Float
                        if (channels == 1 || src.track.pan == 0f) {
                            lg = g
                            rg = g
                        } else {
                            val angle = ((src.track.pan.coerceIn(-1f, 1f) + 1f) * 0.25f * PI).toFloat()
                            lg = g * cos(angle) * 1.4142135f
                            rg = g * sin(angle) * 1.4142135f
                        }

                        var trackPos = 0L
                        BufferedInputStream(FileInputStream(src.pcmFile), 64 * 1024).use { reader ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = reader.read(rawBytes)
                                if (read <= 0) break
                                val bpf = channels * bytesPerSample
                                val alignedBytes = read - (read % bpf)
                                if (alignedBytes <= 0) continue

                                val framesRead = alignedBytes / bpf
                                val bb = ByteBuffer.wrap(rawBytes, 0, alignedBytes).order(ByteOrder.LITTLE_ENDIAN)

                                outByteBuf.clear()
                                for (f in 0 until framesRead) {
                                    val absFrame = trackPos + f
                                    val env = if (fadeFrames > 0) {
                                        val fadeIn = if (absFrame < fadeFrames) absFrame.toFloat() / fadeFrames else 1f
                                        val rem = (src.frameCount - absFrame).coerceAtLeast(0L)
                                        val fadeOut = if (rem < fadeFrames) rem.toFloat() / fadeFrames else 1f
                                        min(fadeIn, fadeOut)
                                    } else {
                                        1f
                                    }

                                    if (channels == 1) {
                                        val raw = if (src.isFloatPcm) {
                                            bb.getFloat(f * 4)
                                        } else {
                                            bb.getShort(f * 2).toFloat() / 32768f
                                        }
                                        val v = (raw * lg * env).let { if (it.isFinite()) it else 0f }
                                        val a = abs(v)
                                        if (a > maxPeak) maxPeak = a
                                        outByteBuf.putFloat(v)
                                    } else if (channels == 2) {
                                        val rawL: Float
                                        val rawR: Float
                                        if (src.isFloatPcm) {
                                            rawL = bb.getFloat(f * 8)
                                            rawR = bb.getFloat(f * 8 + 4)
                                        } else {
                                            rawL = bb.getShort(f * 4).toFloat() / 32768f
                                            rawR = bb.getShort(f * 4 + 2).toFloat() / 32768f
                                        }
                                        val l = (rawL * lg * env).let { if (it.isFinite()) it else 0f }
                                        val r = (rawR * rg * env).let { if (it.isFinite()) it else 0f }
                                        val al = abs(l)
                                        val ar = abs(r)
                                        if (al > maxPeak) maxPeak = al
                                        if (ar > maxPeak) maxPeak = ar
                                        outByteBuf.putFloat(l)
                                        outByteBuf.putFloat(r)
                                    } else {
                                        val frameBytes = channels * bytesPerSample
                                        val srcBase = f * frameBytes
                                        for (c in 0 until channels) {
                                            val raw = if (src.isFloatPcm) {
                                                bb.getFloat(srcBase + c * 4)
                                            } else {
                                                bb.getShort(srcBase + c * 2).toFloat() / 32768f
                                            }
                                            val gain = when (c) {
                                                0 -> lg
                                                1 -> rg
                                                else -> g
                                            }
                                            val v = (raw * gain * env).let { if (it.isFinite()) it else 0f }
                                            val a = abs(v)
                                            if (a > maxPeak) maxPeak = a
                                            outByteBuf.putFloat(v)
                                        }
                                    }
                                }
                                outByteBuf.flip()
                                floatOut.write(outBytes, 0, framesRead * channels * 4)
                                trackPos += framesRead
                                processedFrames += framesRead
                                onProgress((processedFrames.toFloat() / totalFrames.coerceAtLeast(1L)) * 0.65f)
                            }
                        }
                    }
                    floatOut.flush()
                }
            }

            // Pass 2: Apply normalization gain (if enabled) and single-stage C¹ smooth limiter
            val normGain = if (enableNormalize && maxPeak > 0.005f) {
                (TARGET_PEAK / maxPeak).coerceAtMost(6.0f)
            } else {
                1.0f
            }
            if (normGain != 1.0f) dspModified = true
            val limitThreshold = if (enableNormalize) 0.96f else 0.85f
            if (enableSoftLimiter && maxPeak * normGain > limitThreshold) {
                dspModified = true
            }

            val inBytes = ByteArray(CHUNK_FRAMES * channels * 4)
            val inByteBuf = ByteBuffer.wrap(inBytes).order(ByteOrder.LITTLE_ENDIAN)
            val outBytes = ByteArray(CHUNK_FRAMES * channels * 4)
            val outByteBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
            var writtenFrames = 0L
            var finalPeak = 0f

            outputFloatFile.parentFile?.mkdirs()
            BufferedInputStream(FileInputStream(tempFloatFile), 64 * 1024).use { floatIn ->
                BufferedOutputStream(FileOutputStream(outputFloatFile), 64 * 1024).use { floatOut ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = floatIn.read(inBytes)
                        if (read <= 0) break
                        val sampleCount = read / 4
                        inByteBuf.position(0)
                        inByteBuf.limit(sampleCount * 4)
                        outByteBuf.clear()
                        for (i in 0 until sampleCount) {
                            var v = inByteBuf.getFloat(i * 4) * normGain
                            if (enableSoftLimiter) {
                                v = softLimit(v, threshold = limitThreshold)
                            }
                            v = v.coerceIn(-1f, 1f)
                            val a = abs(v)
                            if (a > finalPeak) finalPeak = a
                            outByteBuf.putFloat(v)
                        }
                        floatOut.write(outBytes, 0, sampleCount * 4)
                        writtenFrames += sampleCount / channels
                        onProgress(0.65f + (writtenFrames.toFloat() / totalFrames.coerceAtLeast(1L)) * 0.35f)
                    }
                    floatOut.flush()
                }
            }

            val durationMs = (writtenFrames * 1000L) / sampleRate
            return MixResult(
                mixedPcmFile = outputFloatFile,
                totalFrames = writtenFrames,
                durationMs = durationMs,
                peakAmplitude = finalPeak.coerceAtMost(1f),
                dspModified = dspModified,
            )
        } finally {
            tempFloatFile.delete()
        }
    }

    /**
     * Backward-compatible 16-bit PCM mixer delegating through the clean 32-bit float pipeline.
     */
    suspend fun mix(
        sources: List<TrackPcmSource>,
        outputPcmFile: File,
        sampleRate: Int,
        channels: Int,
        mergeMode: MergeMode,
        enableSoftLimiter: Boolean,
        enableNormalize: Boolean,
        onProgress: (Float) -> Unit = {},
    ): MixResult {
        val tempFloatOut = File(outputPcmFile.parentFile, "${outputPcmFile.name}.mixf32")
        try {
            val res = mixFloat(
                sources = sources,
                outputFloatFile = tempFloatOut,
                sampleRate = sampleRate,
                channels = channels,
                mergeMode = mergeMode,
                enableSoftLimiter = enableSoftLimiter,
                enableNormalize = enableNormalize,
                onProgress = { onProgress(it * 0.9f) },
            )
            convertFloatFileToInt16Pcm(
                floatFile = tempFloatOut,
                outputPcmFile = outputPcmFile,
                applyDither = res.dspModified,
            )
            onProgress(1f)
            return res.copy(mixedPcmFile = outputPcmFile)
        } finally {
            tempFloatOut.delete()
        }
    }

    /**
     * Converts a 32-bit IEEE float LE PCM file into 16-bit signed LE PCM with proper rounding
     * and optional TPDF (Triangular Probability Density Function) dithering.
     */
    fun convertFloatFileToInt16Pcm(
        floatFile: File,
        outputPcmFile: File,
        applyDither: Boolean,
    ) {
        val inBuf = ByteArray(64 * 1024)
        val outBuf = ByteArray(32 * 1024)
        val inBb = ByteBuffer.wrap(inBuf).order(ByteOrder.LITTLE_ENDIAN)
        val outSb = ByteBuffer.wrap(outBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val rng = Random(0x5A17C9E2)

        outputPcmFile.parentFile?.mkdirs()
        BufferedInputStream(FileInputStream(floatFile), 64 * 1024).use { input ->
            BufferedOutputStream(FileOutputStream(outputPcmFile), 64 * 1024).use { out ->
                while (true) {
                    val read = input.read(inBuf)
                    if (read <= 0) break
                    val sampleCount = read / 4
                    inBb.position(0)
                    inBb.limit(sampleCount * 4)
                    outSb.clear()
                    for (i in 0 until sampleCount) {
                        val s = floatToInt16Sample(inBb.getFloat(i * 4), applyDither, rng)
                        outSb.put(s)
                    }
                    out.write(outBuf, 0, sampleCount * 2)
                }
                out.flush()
            }
        }
    }

    internal fun floatToInt16Sample(value: Float, applyDither: Boolean, rng: Random): Short {
        val clamped = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        var scaled = clamped * 32767f
        if (applyDither) {
            // 1 LSB peak-to-peak TPDF dither eliminates harmonic quantization distortion
            scaled += (rng.nextFloat() - rng.nextFloat())
        }
        return scaled.roundToInt().coerceIn(-32768, 32767).toShort()
    }

    internal fun floatToInt24Sample(value: Float): Int {
        val clamped = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        return (clamped * 8388607.0).roundToInt().coerceIn(-8388608, 8388607)
    }

    private fun readFully(input: BufferedInputStream, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = input.read(buffer, total, length - total)
            if (read <= 0) break
            total += read
        }
        return total
    }
}
