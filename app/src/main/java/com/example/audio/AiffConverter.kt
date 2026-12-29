package com.example.audio

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * Pure-Kotlin AIFF / AIFC (uncompressed PCM 8/16/24-bit) parser and converter to standard
 * 16-bit little-endian WAV so MediaExtractor, AudioDecoder, and AudioPreviewPlayer can
 * inspect, audition, and mix .aiff/.aif files on every Android device.
 */
object AiffConverter {

    fun isAiffFile(file: File): Boolean {
        if (!file.exists() || file.length() < 12) return false
        return runCatching {
            FileInputStream(file).use { fis ->
                val header = ByteArray(12)
                if (fis.read(header) != 12) return@use false
                val form = String(header, 0, 4, Charsets.US_ASCII)
                val type = String(header, 8, 4, Charsets.US_ASCII)
                form == "FORM" && (type == "AIFF" || type == "AIFC")
            }
        }.getOrDefault(false)
    }

    data class AiffInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val numSampleFrames: Long,
        val durationMs: Long,
    )

    fun inspectInfo(file: File): AiffInfo? {
        if (!isAiffFile(file)) return null
        return runCatching {
            var channels = 0
            var numSampleFrames = 0L
            var bitsPerSample = 0
            var sampleRate = 44100
            var supported = true

            DataInputStream(BufferedInputStream(FileInputStream(file), 16 * 1024)).use { dis ->
                dis.skipBytes(8)
                val formTypeBytes = ByteArray(4)
                dis.readFully(formTypeBytes)
                val formType = String(formTypeBytes, Charsets.US_ASCII)
                var pos = 12L
                val totalLen = file.length()

                while (pos + 8 <= totalLen) {
                    val idBytes = ByteArray(4)
                    if (dis.read(idBytes) != 4) break
                    val chunkId = String(idBytes, Charsets.US_ASCII)
                    val chunkSize = dis.readInt().toLong() and 0xFFFFFFFFL
                    pos += 8L

                    if (chunkId == "COMM") {
                        channels = dis.readUnsignedShort()
                        numSampleFrames = dis.readInt().toLong() and 0xFFFFFFFFL
                        bitsPerSample = dis.readUnsignedShort()
                        val extRate = ByteArray(10)
                        dis.readFully(extRate)
                        sampleRate = decodeExtended80(extRate).toInt().coerceIn(8000, 192000)
                        if (formType == "AIFC" && chunkSize >= 22L) {
                            val compBytes = ByteArray(4)
                            dis.readFully(compBytes)
                            val comp = String(compBytes, Charsets.US_ASCII)
                            if (comp != "sowt" && !comp.equals("NONE", ignoreCase = true)) {
                                supported = false
                            }
                        }
                        break
                    } else {
                        skipFully(dis, chunkSize)
                        pos += chunkSize
                    }
                    if ((chunkSize and 1L) != 0L && pos < totalLen) {
                        skipFully(dis, 1L)
                        pos += 1L
                    }
                }
            }

            if (!supported || channels !in 1..16 || numSampleFrames <= 0L) return@runCatching null
            if (bitsPerSample !in listOf(8, 16, 24, 32)) return@runCatching null
            val durationMs = (numSampleFrames * 1000L) / sampleRate.coerceAtLeast(1)
            AiffInfo(sampleRate, channels, bitsPerSample, numSampleFrames, durationMs)
        }.getOrNull()
    }

    fun convertToWav(inputFile: File, outputWav: File): Boolean {
        if (!isAiffFile(inputFile)) return false
        return runCatching {
            var channels = 0
            var numSampleFrames = 0L
            var bitsPerSample = 0
            var sampleRate = 44100
            var ssndOffset = -1L
            var ssndSize = 0L
            var isLittleEndian = false

            DataInputStream(BufferedInputStream(FileInputStream(inputFile), 32 * 1024)).use { dis ->
                val form = ByteArray(4)
                dis.readFully(form) // "FORM"
                dis.readInt() // chunk size
                val formTypeBytes = ByteArray(4)
                dis.readFully(formTypeBytes)
                val formType = String(formTypeBytes, Charsets.US_ASCII)
                var pos = 12L
                val totalLen = inputFile.length()

                while (pos + 8 <= totalLen) {
                    val idBytes = ByteArray(4)
                    if (dis.read(idBytes) != 4) break
                    val chunkId = String(idBytes, Charsets.US_ASCII)
                    val chunkSize = dis.readInt().toLong() and 0xFFFFFFFFL
                    pos += 8L

                    when (chunkId) {
                        "COMM" -> {
                            channels = dis.readUnsignedShort()
                            numSampleFrames = dis.readInt().toLong() and 0xFFFFFFFFL
                            bitsPerSample = dis.readUnsignedShort()
                            val extRate = ByteArray(10)
                            dis.readFully(extRate)
                            sampleRate = decodeExtended80(extRate).toInt().coerceIn(8000, 192000)
                            var consumed = 18L

                            if (formType == "AIFC" && chunkSize >= 22L) {
                                val compBytes = ByteArray(4)
                                dis.readFully(compBytes)
                                consumed += 4L
                                val comp = String(compBytes, Charsets.US_ASCII)
                                if (comp == "sowt") {
                                    isLittleEndian = true
                                } else if (!comp.equals("NONE", ignoreCase = true)) {
                                    // Compressed AIFC not supported in pure-Kotlin PCM reader
                                    return@runCatching false
                                }
                            }
                            val skip = (chunkSize - consumed).coerceAtLeast(0L)
                            skipFully(dis, skip)
                            pos += chunkSize
                        }
                        "SSND" -> {
                            if (chunkSize < 8L) return@runCatching false
                            val dataOffset = dis.readInt().toLong() and 0xFFFFFFFFL
                            dis.readInt() // blockSize
                            ssndOffset = pos + 8L + dataOffset
                            ssndSize = (chunkSize - 8L - dataOffset).coerceAtLeast(0L)
                            val rem = (chunkSize - 8L).coerceAtLeast(0L)
                            skipFully(dis, rem)
                            pos += chunkSize
                        }
                        else -> {
                            skipFully(dis, chunkSize)
                            pos += chunkSize
                        }
                    }

                    // IFF chunks are padded to even byte boundaries
                    if ((chunkSize and 1L) != 0L && pos < totalLen) {
                        skipFully(dis, 1L)
                        pos += 1L
                    }
                }
            }

            if (channels !in 1..16 || numSampleFrames <= 0L || ssndOffset < 0L) return@runCatching false
            if (bitsPerSample != 8 && bitsPerSample != 16 && bitsPerSample != 24 && bitsPerSample != 32) {
                return@runCatching false
            }

            val inBytesPerSample = bitsPerSample / 8
            val outBitsPerSample = if (bitsPerSample == 8) 16 else bitsPerSample
            val outBytesPerSample = outBitsPerSample / 8
            val totalSamples = (ssndSize / inBytesPerSample).coerceAtMost(numSampleFrames * channels)
            val pcmOutSize = totalSamples * outBytesPerSample.toLong()

            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt((36L + pcmOutSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1) // PCM
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(sampleRate * channels * outBytesPerSample)
                putShort((channels * outBytesPerSample).toShort())
                putShort(outBitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmOutSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }.array()

            outputWav.parentFile?.mkdirs()
            BufferedInputStream(FileInputStream(inputFile), 64 * 1024).use { input ->
                skipFully(input, ssndOffset)
                BufferedOutputStream(FileOutputStream(outputWav), 64 * 1024).use { out ->
                    out.write(header)
                    val inBuf = ByteArray(16 * 1024)
                    val outBuf = ByteArray((16 * 1024 / inBytesPerSample) * outBytesPerSample)
                    var remainingSamples = totalSamples
                    while (remainingSamples > 0L) {
                        val toReadSamples = minOf(remainingSamples, (inBuf.size / inBytesPerSample).toLong()).toInt()
                        val toReadBytes = toReadSamples * inBytesPerSample
                        val read = readFully(input, inBuf, toReadBytes)
                        if (read < inBytesPerSample) break
                        val actualSamples = read / inBytesPerSample
                        var op = 0
                        when (bitsPerSample) {
                            8 -> {
                                for (i in 0 until actualSamples) {
                                    // AIFF 8-bit PCM is signed -> widen losslessly to 16-bit LE
                                    val s = inBuf[i].toInt() shl 8
                                    outBuf[op++] = (s and 0xFF).toByte()
                                    outBuf[op++] = ((s shr 8) and 0xFF).toByte()
                                }
                            }
                            16 -> {
                                for (i in 0 until actualSamples) {
                                    val ip = i * 2
                                    if (isLittleEndian) {
                                        outBuf[op++] = inBuf[ip]
                                        outBuf[op++] = inBuf[ip + 1]
                                    } else {
                                        outBuf[op++] = inBuf[ip + 1]
                                        outBuf[op++] = inBuf[ip]
                                    }
                                }
                            }
                            24 -> {
                                for (i in 0 until actualSamples) {
                                    val ip = i * 3
                                    if (isLittleEndian) {
                                        outBuf[op++] = inBuf[ip]
                                        outBuf[op++] = inBuf[ip + 1]
                                        outBuf[op++] = inBuf[ip + 2]
                                    } else {
                                        // Full 24-bit big-endian [MSB, MID, LSB] -> little-endian [LSB, MID, MSB]
                                        outBuf[op++] = inBuf[ip + 2]
                                        outBuf[op++] = inBuf[ip + 1]
                                        outBuf[op++] = inBuf[ip]
                                    }
                                }
                            }
                            32 -> {
                                for (i in 0 until actualSamples) {
                                    val ip = i * 4
                                    if (isLittleEndian) {
                                        outBuf[op++] = inBuf[ip]
                                        outBuf[op++] = inBuf[ip + 1]
                                        outBuf[op++] = inBuf[ip + 2]
                                        outBuf[op++] = inBuf[ip + 3]
                                    } else {
                                        outBuf[op++] = inBuf[ip + 3]
                                        outBuf[op++] = inBuf[ip + 2]
                                        outBuf[op++] = inBuf[ip + 1]
                                        outBuf[op++] = inBuf[ip]
                                    }
                                }
                            }
                        }
                        out.write(outBuf, 0, op)
                        remainingSamples -= actualSamples
                    }
                    out.flush()
                }
            }
            outputWav.exists() && outputWav.length() > 44L
        }.getOrDefault(false)
    }

    /**
     * Converts a 10-byte IEEE 754 big-endian extended precision float into Double (for AIFF COMM sampleRate).
     */
    internal fun decodeExtended80(bytes: ByteArray): Double {
        if (bytes.size < 10) return 44100.0
        val exp = ((bytes[0].toInt() and 0x7F) shl 8) or (bytes[1].toInt() and 0xFF)
        if (exp == 0) return 0.0
        var mantissa = 0L
        for (i in 2..9) {
            mantissa = (mantissa shl 8) or (bytes[i].toLong() and 0xFFL)
        }
        val sign = if ((bytes[0].toInt() and 0x80) != 0) -1.0 else 1.0
        // mantissa represents unsigned 64-bit fixed point with binary point after bit 63
        val unsignedMantissa = if (mantissa >= 0) {
            mantissa.toDouble()
        } else {
            (mantissa ushr 1).toDouble() * 2.0 + (mantissa and 1L).toDouble()
        }
        val shift = exp - 16383 - 63
        return sign * unsignedMantissa * 2.0.pow(shift)
    }

    /**
     * Encodes an integer sample rate into a 10-byte IEEE 754 big-endian extended precision float.
     */
    internal fun encodeExtended80(sampleRate: Int): ByteArray {
        val out = ByteArray(10)
        if (sampleRate <= 0) return out
        var value = sampleRate.toLong()
        var exp = 16383 + 63
        // Normalize so bit 63 is 1
        while (value and (1L shl 62) == 0L) {
            value = value shl 1
            exp--
        }
        value = value shl 1
        exp--
        out[0] = ((exp shr 8) and 0x7F).toByte()
        out[1] = (exp and 0xFF).toByte()
        for (i in 9 downTo 2) {
            out[i] = (value and 0xFFL).toByte()
            value = value ushr 8
        }
        return out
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
