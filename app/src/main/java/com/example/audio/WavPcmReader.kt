package com.example.audio

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin RIFF/WAVE reader supporting 8-bit unsigned, 16-bit LE, 24-bit LE,
 * 32-bit int LE, 32-bit IEEE float LE, and 64-bit IEEE float LE (including WAVE_FORMAT_EXTENSIBLE).
 * Emits normalized interleaved 32-bit float samples in [-1f, 1f].
 */
object WavPcmReader {

    data class WavInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val isFloat: Boolean,
        val dataOffset: Long,
        val dataSize: Long,
        val frameCount: Long,
        val durationMs: Long,
    )

    private const val FORMAT_PCM = 1
    private const val FORMAT_IEEE_FLOAT = 3
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    // KSDATAFORMAT_SUBTYPE_PCM: 00000001-0000-0010-8000-00aa00389b71
    private val SUBTYPE_PCM_PREFIX = byteArrayOf(
        0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
    )

    // KSDATAFORMAT_SUBTYPE_IEEE_FLOAT: 00000003-0000-0010-8000-00aa00389b71
    private val SUBTYPE_FLOAT_PREFIX = byteArrayOf(
        0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
    )

    fun isWavFile(file: File): Boolean {
        if (!file.exists() || file.length() < 12L) return false
        return runCatching {
            FileInputStream(file).use { fis ->
                val header = ByteArray(12)
                if (fis.read(header) != 12) return@use false
                String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(header, 8, 4, Charsets.US_ASCII) == "WAVE"
            }
        }.getOrDefault(false)
    }

    fun inspectInfo(file: File): WavInfo? {
        if (!isWavFile(file)) return null
        return runCatching {
            var audioFormat = 0
            var channels = 0
            var sampleRate = 0
            var bitsPerSample = 0
            var isFloat = false
            var dataOffset = -1L
            var dataSize = 0L

            BufferedInputStream(FileInputStream(file), 16 * 1024).use { input ->
                val riff = ByteArray(12)
                if (readFully(input, riff, 12) != 12) return@runCatching null
                var pos = 12L
                val totalLen = file.length()
                val hdr = ByteArray(8)
                val hdrBuf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)

                while (pos + 8L <= totalLen) {
                    if (readFully(input, hdr, 8) != 8) break
                    val id = String(hdr, 0, 4, Charsets.US_ASCII)
                    val chunkSize = hdrBuf.getInt(4).toLong() and 0xFFFFFFFFL
                    pos += 8L

                    when (id) {
                        "fmt " -> {
                            val fmtLen = chunkSize.coerceAtMost(256L).toInt()
                            val fmtBytes = ByteArray(fmtLen)
                            if (readFully(input, fmtBytes, fmtLen) != fmtLen) return@runCatching null
                            val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                            audioFormat = bb.getShort(0).toInt() and 0xFFFF
                            channels = bb.getShort(2).toInt() and 0xFFFF
                            sampleRate = bb.getInt(4)
                            bitsPerSample = bb.getShort(14).toInt() and 0xFFFF

                            isFloat = when (audioFormat) {
                                FORMAT_PCM -> false
                                FORMAT_IEEE_FLOAT -> true
                                FORMAT_EXTENSIBLE -> {
                                    if (fmtLen >= 40) {
                                        val sub = fmtBytes.copyOfRange(24, 32)
                                        when {
                                            sub.contentEquals(SUBTYPE_FLOAT_PREFIX) -> true
                                            sub.contentEquals(SUBTYPE_PCM_PREFIX) -> false
                                            else -> return@runCatching null
                                        }
                                    } else {
                                        return@runCatching null
                                    }
                                }
                                else -> return@runCatching null
                            }

                            val rem = (chunkSize - fmtLen).coerceAtLeast(0L)
                            skipFully(input, rem)
                            pos += chunkSize
                        }
                        "data" -> {
                            dataOffset = pos
                            dataSize = chunkSize.coerceAtMost((totalLen - pos).coerceAtLeast(0L))
                            skipFully(input, chunkSize)
                            pos += chunkSize
                        }
                        else -> {
                            skipFully(input, chunkSize)
                            pos += chunkSize
                        }
                    }

                    if ((chunkSize and 1L) != 0L && pos < totalLen) {
                        skipFully(input, 1L)
                        pos += 1L
                    }
                }
            }

            if (channels !in 1..16 || sampleRate <= 0 || dataOffset < 0L) return@runCatching null
            val supportedDepth = if (isFloat) {
                bitsPerSample == 32 || bitsPerSample == 64
            } else {
                bitsPerSample == 8 || bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32
            }
            if (!supportedDepth) return@runCatching null

            val blockAlign = channels * (bitsPerSample / 8)
            val frameCount = if (blockAlign > 0) dataSize / blockAlign else 0L
            val durationMs = if (sampleRate > 0) (frameCount * 1000L) / sampleRate else 0L

            WavInfo(
                sampleRate = sampleRate,
                channels = channels,
                bitsPerSample = bitsPerSample,
                isFloat = isFloat,
                dataOffset = dataOffset,
                dataSize = dataSize,
                frameCount = frameCount,
                durationMs = durationMs,
            )
        }.getOrNull()
    }

    /**
     * Streams decoded normalized float samples chunk-by-chunk from a WAV file.
     */
    fun streamFloatChunks(
        file: File,
        info: WavInfo,
        chunkFrames: Int = 4096,
        onChunk: (samples: FloatArray, frameCount: Int) -> Boolean,
    ) {
        val bytesPerSample = info.bitsPerSample / 8
        val blockAlign = info.channels * bytesPerSample
        val rawBuf = ByteArray(chunkFrames * blockAlign)
        val floatBuf = FloatArray(chunkFrames * info.channels)
        var remainingBytes = info.dataSize

        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            skipFully(input, info.dataOffset)
            while (remainingBytes >= blockAlign) {
                val toRead = minOf(remainingBytes, rawBuf.size.toLong()).toInt()
                val alignedReq = toRead - (toRead % blockAlign)
                if (alignedReq <= 0) break
                val read = readFully(input, rawBuf, alignedReq)
                val alignedRead = read - (read % blockAlign)
                if (alignedRead <= 0) break

                val sampleCount = alignedRead / bytesPerSample
                decodeToFloat(rawBuf, sampleCount, info.bitsPerSample, info.isFloat, floatBuf)
                val outSlice = if (sampleCount == floatBuf.size) floatBuf else floatBuf.copyOf(sampleCount)
                val keepGoing = onChunk(outSlice, sampleCount / info.channels)
                remainingBytes -= alignedRead
                if (!keepGoing) break
            }
        }
    }

    internal fun decodeToFloat(
        src: ByteArray,
        sampleCount: Int,
        bitsPerSample: Int,
        isFloat: Boolean,
        dst: FloatArray,
    ) {
        if (isFloat) {
            val bb = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN)
            if (bitsPerSample == 64) {
                for (i in 0 until sampleCount) {
                    dst[i] = bb.getDouble(i * 8).toFloat().coerceIn(-1f, 1f)
                }
            } else {
                for (i in 0 until sampleCount) {
                    dst[i] = bb.getFloat(i * 4).let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                }
            }
            return
        }

        when (bitsPerSample) {
            8 -> {
                // WAV 8-bit PCM is unsigned [0..255]
                for (i in 0 until sampleCount) {
                    val u = src[i].toInt() and 0xFF
                    dst[i] = ((u - 128) / 128f).coerceIn(-1f, 1f)
                }
            }
            16 -> {
                for (i in 0 until sampleCount) {
                    val p = i * 2
                    val s = ((src[p + 1].toInt() shl 8) or (src[p].toInt() and 0xFF)).toShort().toInt()
                    dst[i] = s / 32768f
                }
            }
            24 -> {
                for (i in 0 until sampleCount) {
                    val p = i * 3
                    // Sign-extend 24-bit signed LE to 32-bit int
                    val s = (src[p].toInt() and 0xFF) or
                        ((src[p + 1].toInt() and 0xFF) shl 8) or
                        (src[p + 2].toInt() shl 16)
                    dst[i] = s / 8388608f
                }
            }
            32 -> {
                for (i in 0 until sampleCount) {
                    val p = i * 4
                    val s = (src[p].toInt() and 0xFF) or
                        ((src[p + 1].toInt() and 0xFF) shl 8) or
                        ((src[p + 2].toInt() and 0xFF) shl 16) or
                        (src[p + 3].toInt() shl 24)
                    dst[i] = (s.toDouble() / 2147483648.0).toFloat()
                }
            }
        }
    }

    private fun skipFully(input: java.io.InputStream, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) break
                remaining--
            }
        }
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val r = input.read(buf, total, length - total)
            if (r <= 0) break
            total += r
        }
        return total
    }
}
