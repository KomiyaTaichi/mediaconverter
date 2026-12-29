package com.example.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Streaming band-limited windowed-sinc (Blackman) floating-point resampler and
 * ITU-style multichannel downmixer.
 *
 * Key properties:
 * - Seamless cross-chunk history (no boundary clicks or zipper artifacts).
 * - Proper anti-aliasing low-pass cutoff scaled by min(1.0, dstRate / srcRate) when downsampling.
 * - Zero processing overhead fast-path when srcRate == dstRate and srcChannels == dstChannels.
 */
class FloatResampler(
    private val srcRate: Int,
    private val srcChannels: Int,
    private val dstRate: Int,
    private val dstChannels: Int,
    private val halfTaps: Int = 16,
) {
    private val safeSrcCh = srcChannels.coerceAtLeast(1)
    private val safeDstCh = dstChannels.coerceIn(1, 8)
    private val step = srcRate.toDouble() / dstRate.toDouble()

    // Cutoff normalized to source Nyquist (1.0 = fs_src / 2).
    // Slight guard band (0.94) avoids aliasing right at the Nyquist edge.
    private val cutoff = if (dstRate < srcRate) {
        (dstRate.toDouble() / srcRate.toDouble()) * 0.94
    } else {
        0.96
    }

    // Carry-over buffer in dstChannels layout so every chunk boundary is continuous
    private var history = FloatArray(0)
    private var historyFrames = 0

    // Current fractional read position relative to start of [history]
    private var readPos = halfTaps.toDouble()
    private var primed = false

    fun process(input: FloatArray): FloatArray {
        if (input.isEmpty()) return FloatArray(0)
        val inFrames = input.size / safeSrcCh
        if (inFrames <= 0) return FloatArray(0)

        if (srcRate == dstRate && safeSrcCh == safeDstCh) {
            return input
        }

        val chConverted = convertChannels(input, inFrames)
        if (srcRate == dstRate) {
            return chConverted
        }

        // Append converted frames to rolling buffer
        val combinedFrames = historyFrames + inFrames
        val combined = FloatArray(combinedFrames * safeDstCh)
        if (historyFrames > 0) {
            System.arraycopy(history, 0, combined, 0, historyFrames * safeDstCh)
        }
        System.arraycopy(chConverted, 0, combined, historyFrames * safeDstCh, inFrames * safeDstCh)

        // Zero-pad leading halfTaps only on the very first chunk
        val workBuf: FloatArray
        val workFrames: Int
        if (!primed) {
            workFrames = combinedFrames + halfTaps
            workBuf = FloatArray(workFrames * safeDstCh)
            System.arraycopy(combined, 0, workBuf, halfTaps * safeDstCh, combinedFrames * safeDstCh)
            primed = true
        } else {
            workBuf = combined
            workFrames = combinedFrames
        }

        val maxSafeCenter = workFrames - halfTaps - 1
        val outFrames = if (readPos <= maxSafeCenter.toDouble()) {
            val est = (((maxSafeCenter - readPos) / step).toInt() + 8).coerceAtLeast(16)
            val list = FloatArray(est * safeDstCh)
            var outIdx = 0
            while (readPos <= maxSafeCenter.toDouble()) {
                val needed = (outIdx + 1) * safeDstCh
                if (needed > list.size) {
                    return processWithGrowable(workBuf, workFrames, maxSafeCenter, list, outIdx)
                }
                interpolateFrame(workBuf, readPos, list, outIdx * safeDstCh)
                outIdx++
                readPos += step
            }
            list.copyOf(outIdx * safeDstCh)
        } else {
            FloatArray(0)
        }

        // Retain only frames still needed by future kernel windows
        val keepFrom = (floor(readPos).toInt() - halfTaps).coerceIn(0, workFrames)
        val keepFrames = workFrames - keepFrom
        history = FloatArray(keepFrames * safeDstCh)
        if (keepFrames > 0) {
            System.arraycopy(workBuf, keepFrom * safeDstCh, history, 0, keepFrames * safeDstCh)
        }
        historyFrames = keepFrames
        readPos -= keepFrom
        return outFrames
    }

    private fun processWithGrowable(
        workBuf: FloatArray,
        workFrames: Int,
        maxSafeCenter: Int,
        initial: FloatArray,
        startOutIdx: Int,
    ): FloatArray {
        var buf = initial
        var outIdx = startOutIdx
        while (readPos <= maxSafeCenter.toDouble()) {
            val needed = (outIdx + 1) * safeDstCh
            if (needed > buf.size) {
                buf = buf.copyOf(buf.size * 2)
            }
            interpolateFrame(workBuf, readPos, buf, outIdx * safeDstCh)
            outIdx++
            readPos += step
        }
        val keepFrom = (floor(readPos).toInt() - halfTaps).coerceIn(0, workFrames)
        val keepFrames = workFrames - keepFrom
        history = FloatArray(keepFrames * safeDstCh)
        if (keepFrames > 0) {
            System.arraycopy(workBuf, keepFrom * safeDstCh, history, 0, keepFrames * safeDstCh)
        }
        historyFrames = keepFrames
        readPos -= keepFrom
        return buf.copyOf(outIdx * safeDstCh)
    }

    /**
     * Flushes any trailing samples still held in the filter delay line.
     */
    fun flush(): FloatArray {
        if (srcRate == dstRate || !primed || historyFrames == 0) return FloatArray(0)
        val paddedFrames = historyFrames + halfTaps
        val workBuf = FloatArray(paddedFrames * safeDstCh)
        System.arraycopy(history, 0, workBuf, 0, historyFrames * safeDstCh)

        val endPos = (historyFrames - 1).toDouble()
        if (readPos > endPos) return FloatArray(0)

        val est = (((endPos - readPos) / step).toInt() + 4).coerceAtLeast(1)
        var out = FloatArray(est * safeDstCh)
        var outIdx = 0
        while (readPos <= endPos) {
            val needed = (outIdx + 1) * safeDstCh
            if (needed > out.size) {
                out = out.copyOf(out.size * 2)
            }
            interpolateFrame(workBuf, readPos, out, outIdx * safeDstCh)
            outIdx++
            readPos += step
        }
        history = FloatArray(0)
        historyFrames = 0
        return out.copyOf(outIdx * safeDstCh)
    }

    private fun interpolateFrame(
        buf: FloatArray,
        pos: Double,
        dst: FloatArray,
        dstOffset: Int,
    ) {
        val center = floor(pos).toInt()
        val frac = pos - center
        val maxFrame = (buf.size / safeDstCh) - 1
        val windowDenom = halfTaps.toDouble()

        val acc = DoubleArray(safeDstCh)
        var weightSum = 0.0

        for (k in -halfTaps + 1..halfTaps) {
            val sampleIdx = (center + k).coerceIn(0, maxFrame)
            val d = k - frac
            val normD = d / windowDenom
            if (normD < -1.0 || normD > 1.0) continue

            // Blackman window * normalized sinc
            val w = 0.42 + 0.5 * cos(PI * normD) + 0.08 * cos(2.0 * PI * normD)
            val x = cutoff * d
            val s = if (kotlin.math.abs(x) < 1e-9) {
                1.0
            } else {
                val px = PI * x
                sin(px) / px
            }
            val coeff = w * s
            weightSum += coeff

            val base = sampleIdx * safeDstCh
            for (c in 0 until safeDstCh) {
                acc[c] += buf[base + c] * coeff
            }
        }

        val inv = if (weightSum != 0.0) 1.0 / weightSum else 0.0
        for (c in 0 until safeDstCh) {
            dst[dstOffset + c] = (acc[c] * inv).toFloat().coerceIn(-1f, 1f)
        }
    }

    /**
     * Converts arbitrary channel layouts to mono or stereo using standard ITU-R BS.775 coefficients
     * so center and surround channels are preserved cleanly without clipping.
     */
    private fun convertChannels(input: FloatArray, frames: Int): FloatArray {
        val out = FloatArray(frames * safeDstCh)
        val invSqrt2 = 0.70710677f

        for (f in 0 until frames) {
            val b = f * safeSrcCh
            if (safeDstCh == 1) {
                val mono = when (safeSrcCh) {
                    1 -> input[b]
                    2 -> 0.5f * (input[b] + input[b + 1])
                    else -> {
                        var sum = 0f
                        for (c in 0 until safeSrcCh) sum += input[b + c]
                        sum / safeSrcCh
                    }
                }
                out[f] = mono.coerceIn(-1f, 1f)
            } else if (safeDstCh > 2) {
                val dstBase = f * safeDstCh
                if (safeSrcCh == safeDstCh) {
                    for (c in 0 until safeDstCh) out[dstBase + c] = input[b + c]
                } else {
                    val l = input[b]
                    val r = if (safeSrcCh > 1) input[b + 1] else l
                    out[dstBase] = l
                    out[dstBase + 1] = r
                    for (c in 2 until safeDstCh) {
                        out[dstBase + c] = if (c < safeSrcCh) input[b + c] else 0f
                    }
                }
            } else {
                when (safeSrcCh) {
                    1 -> {
                        val s = input[b]
                        out[f * 2] = s
                        out[f * 2 + 1] = s
                    }
                    2 -> {
                        out[f * 2] = input[b]
                        out[f * 2 + 1] = input[b + 1]
                    }
                    3 -> {
                        // L, R, C
                        val l = input[b] + input[b + 2] * invSqrt2
                        val r = input[b + 1] + input[b + 2] * invSqrt2
                        val norm = 1f / (1f + invSqrt2)
                        out[f * 2] = (l * norm).coerceIn(-1f, 1f)
                        out[f * 2 + 1] = (r * norm).coerceIn(-1f, 1f)
                    }
                    4 -> {
                        // L, R, Ls, Rs
                        val norm = 1f / (1f + invSqrt2)
                        out[f * 2] = ((input[b] + input[b + 2] * invSqrt2) * norm).coerceIn(-1f, 1f)
                        out[f * 2 + 1] = ((input[b + 1] + input[b + 3] * invSqrt2) * norm).coerceIn(-1f, 1f)
                    }
                    5 -> {
                        // L, R, C, Ls, Rs
                        val norm = 1f / (1f + 2f * invSqrt2)
                        val c = input[b + 2] * invSqrt2
                        out[f * 2] = ((input[b] + c + input[b + 3] * invSqrt2) * norm).coerceIn(-1f, 1f)
                        out[f * 2 + 1] = ((input[b + 1] + c + input[b + 4] * invSqrt2) * norm).coerceIn(-1f, 1f)
                    }
                    else -> {
                        // 5.1 / 7.1+ (L, R, C, LFE, Ls, Rs, ...)
                        val l = input[b]
                        val r = input[b + 1]
                        val c = input[b + 2] * invSqrt2
                        var ls = input[b + 4] * invSqrt2
                        var rs = if (safeSrcCh > 5) input[b + 5] * invSqrt2 else ls
                        var extraNorm = 0f
                        var ch = 6
                        while (ch + 1 < safeSrcCh) {
                            ls += input[b + ch] * 0.5f
                            rs += input[b + ch + 1] * 0.5f
                            extraNorm += 0.5f
                            ch += 2
                        }
                        val norm = 1f / (1f + 2f * invSqrt2 + extraNorm)
                        out[f * 2] = ((l + c + ls) * norm).coerceIn(-1f, 1f)
                        out[f * 2 + 1] = ((r + c + rs) * norm).coerceIn(-1f, 1f)
                    }
                }
            }
        }
        return out
    }
}
