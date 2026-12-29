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
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Mixes decoded 16-bit PCM track files in 32-bit float headroom.
 * Supports OVERLAY (simultaneous mix with gain, pan, offset) and CONCATENATE (sequential join),
 * optional soft-clipping limiter, and peak normalization to -0.5 dBFS.
 */
object MultiTrackMixer {

    data class TrackPcmSource(
        val track: AudioTrackItem,
        val pcmFile: File,
        val frameCount: Long,
    )

    data class MixResult(
        val mixedPcmFile: File,
        val totalFrames: Long,
        val durationMs: Long,
        val peakAmplitude: Float,
    )

    private const val CHUNK_FRAMES = 4096
    private const val TARGET_PEAK = 0.944f // ~ -0.5 dBFS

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
        val anySolo = sources.any { it.track.isSolo }
        val activeSources = sources.filter { src ->
            if (anySolo) src.track.isSolo else !src.track.isMuted
        }

        if (activeSources.isEmpty()) {
            outputPcmFile.parentFile?.mkdirs()
            outputPcmFile.writeBytes(ByteArray(0))
            return MixResult(outputPcmFile, 0L, 0L, 0f)
        }

        val tempFloatFile = File(outputPcmFile.parentFile, "${outputPcmFile.name}.f32")
        val totalFrames: Long
        var maxPeak = 0f

        try {
            if (mergeMode == MergeMode.OVERLAY) {
                val trackOffsets = activeSources.map { (it.track.offsetMs * sampleRate) / 1000L }
                totalFrames = activeSources.indices.maxOf { i ->
                    trackOffsets[i] + activeSources[i].frameCount
                }

                // Pre-calculate equal-power pan gains
                val leftGains = FloatArray(activeSources.size)
                val rightGains = FloatArray(activeSources.size)
                activeSources.forEachIndexed { idx, src ->
                    val g = src.track.gain.coerceIn(0f, 2f)
                    if (channels == 1) {
                        leftGains[idx] = g
                        rightGains[idx] = g
                    } else {
                        val angle = ((src.track.pan.coerceIn(-1f, 1f) + 1f) * 0.25f * PI).toFloat()
                        leftGains[idx] = g * cos(angle) * 1.4142135f
                        rightGains[idx] = g * sin(angle) * 1.4142135f
                    }
                }

                val readers = activeSources.map {
                    BufferedInputStream(FileInputStream(it.pcmFile), 32 * 1024)
                }
                val mixBuf = FloatArray(CHUNK_FRAMES * channels)
                val rawBytes = ByteArray(CHUNK_FRAMES * channels * 2)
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
                                val startOffset = trackOffsets[sIdx]
                                val srcEnd = startOffset + activeSources[sIdx].frameCount
                                val chunkEnd = currentFrame + framesThisChunk
                                if (chunkEnd <= startOffset || currentFrame >= srcEnd) continue

                                val overlapStartFrame = max(currentFrame, startOffset)
                                val overlapEndFrame = min(chunkEnd, srcEnd)
                                val framesToRead = (overlapEndFrame - overlapStartFrame).toInt()
                                if (framesToRead <= 0) continue

                                val dstFrameOffset = (overlapStartFrame - currentFrame).toInt()
                                val bytesToRead = framesToRead * channels * 2
                                val read = readFully(readers[sIdx], rawBytes, bytesToRead)
                                if (read <= 0) continue

                                val shorts = ByteBuffer.wrap(rawBytes, 0, read)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer()
                                val framesRead = read / (channels * 2)
                                val lg = leftGains[sIdx]
                                val rg = rightGains[sIdx]

                                if (channels == 1) {
                                    for (f in 0 until framesRead) {
                                        val sample = (shorts.get(f).toFloat() / 32768f) * lg
                                        mixBuf[dstFrameOffset + f] += sample
                                    }
                                } else {
                                    for (f in 0 until framesRead) {
                                        val l = (shorts.get(f * 2).toFloat() / 32768f) * lg
                                        val r = (shorts.get(f * 2 + 1).toFloat() / 32768f) * rg
                                        val dst = (dstFrameOffset + f) * 2
                                        mixBuf[dst] += l
                                        mixBuf[dst + 1] += r
                                    }
                                }
                            }

                            outByteBuf.clear()
                            for (i in 0 until sampleCount) {
                                val v = if (enableSoftLimiter) {
                                    // Smooth tanh saturation only when exceeding 0.85 headroom
                                    val x = mixBuf[i]
                                    if (abs(x) <= 0.85f) x else tanh(x.toDouble()).toFloat()
                                } else {
                                    mixBuf[i]
                                }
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
                // CONCATENATE mode: join tracks sequentially with gentle 5ms fade edges to avoid clicks
                totalFrames = activeSources.sumOf { it.frameCount }
                val fadeFrames = (sampleRate * 0.005).toInt().coerceAtLeast(16)
                val rawBytes = ByteArray(CHUNK_FRAMES * channels * 2)
                val outBytes = ByteArray(CHUNK_FRAMES * channels * 4)
                val outByteBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)

                BufferedOutputStream(FileOutputStream(tempFloatFile), 64 * 1024).use { floatOut ->
                    var processedFrames = 0L
                    for (src in activeSources) {
                        val g = src.track.gain.coerceIn(0f, 2f)
                        val lg: Float
                        val rg: Float
                        if (channels == 1) {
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
                                val alignedBytes = read - (read % (channels * 2))
                                if (alignedBytes <= 0) continue

                                val framesRead = alignedBytes / (channels * 2)
                                val shorts = ByteBuffer.wrap(rawBytes, 0, alignedBytes)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer()

                                outByteBuf.clear()
                                for (f in 0 until framesRead) {
                                    val absFrame = trackPos + f
                                    val fadeIn = if (absFrame < fadeFrames) absFrame.toFloat() / fadeFrames else 1f
                                    val rem = (src.frameCount - absFrame).coerceAtLeast(0L)
                                    val fadeOut = if (rem < fadeFrames) rem.toFloat() / fadeFrames else 1f
                                    val env = min(fadeIn, fadeOut)

                                    if (channels == 1) {
                                        var v = (shorts.get(f).toFloat() / 32768f) * lg * env
                                        if (enableSoftLimiter && abs(v) > 0.85f) v = tanh(v.toDouble()).toFloat()
                                        if (abs(v) > maxPeak) maxPeak = abs(v)
                                        outByteBuf.putFloat(v)
                                    } else {
                                        var l = (shorts.get(f * 2).toFloat() / 32768f) * lg * env
                                        var r = (shorts.get(f * 2 + 1).toFloat() / 32768f) * rg * env
                                        if (enableSoftLimiter && abs(l) > 0.85f) l = tanh(l.toDouble()).toFloat()
                                        if (enableSoftLimiter && abs(r) > 0.85f) r = tanh(r.toDouble()).toFloat()
                                        if (abs(l) > maxPeak) maxPeak = abs(l)
                                        if (abs(r) > maxPeak) maxPeak = abs(r)
                                        outByteBuf.putFloat(l)
                                        outByteBuf.putFloat(r)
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

            // Pass 2: Normalize if requested (and avoid boosting pure silence)
            val normGain = if (enableNormalize && maxPeak > 0.005f) {
                (TARGET_PEAK / maxPeak).coerceAtMost(6.0f)
            } else {
                1.0f
            }

            val inBytes = ByteArray(CHUNK_FRAMES * channels * 4)
            val inByteBuf = ByteBuffer.wrap(inBytes).order(ByteOrder.LITTLE_ENDIAN)
            val outBytes = ByteArray(CHUNK_FRAMES * channels * 2)
            val outShortBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var writtenFrames = 0L

            outputPcmFile.parentFile?.mkdirs()
            BufferedInputStream(FileInputStream(tempFloatFile), 64 * 1024).use { floatIn ->
                BufferedOutputStream(FileOutputStream(outputPcmFile), 64 * 1024).use { pcmOut ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = floatIn.read(inBytes)
                        if (read <= 0) break
                        val sampleCount = read / 4
                        inByteBuf.position(0)
                        inByteBuf.limit(sampleCount * 4)
                        outShortBuf.clear()
                        for (i in 0 until sampleCount) {
                            var v = inByteBuf.getFloat(i * 4) * normGain
                            if (enableSoftLimiter && abs(v) > 0.96f) {
                                v = tanh(v.toDouble()).toFloat()
                            }
                            val s = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                            outShortBuf.put(s)
                        }
                        pcmOut.write(outBytes, 0, sampleCount * 2)
                        writtenFrames += sampleCount / channels
                        onProgress(0.65f + (writtenFrames.toFloat() / totalFrames.coerceAtLeast(1L)) * 0.35f)
                    }
                    pcmOut.flush()
                }
            }

            val durationMs = (writtenFrames * 1000L) / sampleRate
            return MixResult(outputPcmFile, writtenFrames, durationMs, (maxPeak * normGain).coerceAtMost(1f))
        } finally {
            tempFloatFile.delete()
        }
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
