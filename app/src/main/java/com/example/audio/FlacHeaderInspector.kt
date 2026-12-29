package com.example.audio

import java.io.File
import java.io.RandomAccessFile

/**
 * Lightweight RFC 9639 FLAC header & STREAMINFO parser/validator.
 *
 * Used to:
 * 1. Detect true source bit depth (16 / 24 / 32) on imported `.flac` files without spawning FFprobe.
 * 2. Verify every exported `.flac` file before reporting success — catching non-standard 32-bit
 *    streams, missing `fLaC` magic bytes, zero `totalSamples`, or missing audio frame sync codes.
 */
object FlacHeaderInspector {

    data class FlacInfo(
        val minBlockSize: Int,
        val maxBlockSize: Int,
        val minFrameSize: Int,
        val maxFrameSize: Int,
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val totalSamples: Long,
        val audioDataOffset: Long,
        val hasValidFirstFrameSync: Boolean,
        val firstFrameSampleRateCode: Int,
        val firstFrameBpsCode: Int,
    ) {
        val durationMs: Long
            get() = if (sampleRate > 0 && totalSamples > 0L) {
                (totalSamples * 1000L) / sampleRate
            } else {
                0L
            }

        fun isStandardPlayable(expectedBitDepth: Int? = null): Boolean {
            if (sampleRate <= 0 || channels !in 1..8) return false
            if (bitsPerSample !in 8..24) return false
            if (expectedBitDepth != null && bitsPerSample != expectedBitDepth) return false
            if (totalSamples <= 0L) return false
            if (minBlockSize < 16 || maxBlockSize < minBlockSize) return false
            return hasValidFirstFrameSync
        }
    }

    fun inspect(file: File): FlacInfo? {
        if (!file.exists() || file.length() < 46L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                if (raf.read(magic) != 4) return@use null
                if (magic[0] != 'f'.code.toByte() ||
                    magic[1] != 'L'.code.toByte() ||
                    magic[2] != 'a'.code.toByte() ||
                    magic[3] != 'C'.code.toByte()
                ) {
                    return@use null
                }

                var pos = 4L
                var foundStreamInfo = false
                var minBlock = 0
                var maxBlock = 0
                var minFrame = 0
                var maxFrame = 0
                var sampleRate = 0
                var channels = 0
                var bps = 0
                var totalSamples = 0L

                while (pos + 4L <= raf.length()) {
                    raf.seek(pos)
                    val hdr = ByteArray(4)
                    if (raf.read(hdr) != 4) return@use null
                    val isLast = (hdr[0].toInt() and 0x80) != 0
                    val blockType = hdr[0].toInt() and 0x7F
                    val blockLen = ((hdr[1].toInt() and 0xFF) shl 16) or
                        ((hdr[2].toInt() and 0xFF) shl 8) or
                        (hdr[3].toInt() and 0xFF)

                    if (blockType == 127) return@use null // Invalid metadata block type
                    val payloadPos = pos + 4L
                    if (payloadPos + blockLen > raf.length()) return@use null

                    if (blockType == 0) {
                        if (blockLen != 34) return@use null
                        val si = ByteArray(34)
                        if (raf.read(si) != 34) return@use null
                        minBlock = ((si[0].toInt() and 0xFF) shl 8) or (si[1].toInt() and 0xFF)
                        maxBlock = ((si[2].toInt() and 0xFF) shl 8) or (si[3].toInt() and 0xFF)
                        minFrame = ((si[4].toInt() and 0xFF) shl 16) or
                            ((si[5].toInt() and 0xFF) shl 8) or
                            (si[6].toInt() and 0xFF)
                        maxFrame = ((si[7].toInt() and 0xFF) shl 16) or
                            ((si[8].toInt() and 0xFF) shl 8) or
                            (si[9].toInt() and 0xFF)
                        sampleRate = ((si[10].toInt() and 0xFF) shl 12) or
                            ((si[11].toInt() and 0xFF) shl 4) or
                            ((si[12].toInt() and 0xF0) ushr 4)
                        channels = ((si[12].toInt() and 0x0E) ushr 1) + 1
                        val bpsMinus1 = ((si[12].toInt() and 0x01) shl 4) or ((si[13].toInt() and 0xF0) ushr 4)
                        bps = bpsMinus1 + 1
                        totalSamples = ((si[13].toLong() and 0x0FL) shl 32) or
                            ((si[14].toLong() and 0xFFL) shl 24) or
                            ((si[15].toLong() and 0xFFL) shl 16) or
                            ((si[16].toLong() and 0xFFL) shl 8) or
                            (si[17].toLong() and 0xFFL)
                        foundStreamInfo = true
                    }

                    pos = payloadPos + blockLen
                    if (isLast) break
                }

                if (!foundStreamInfo || pos + 4L > raf.length()) return@use null
                raf.seek(pos)
                val frameHdr = ByteArray(4)
                if (raf.read(frameHdr) != 4) return@use null
                val b0 = frameHdr[0].toInt() and 0xFF
                val b1 = frameHdr[1].toInt() and 0xFF
                val hasSync = b0 == 0xFF && (b1 and 0xFE) == 0xF8
                val srCode = frameHdr[2].toInt() and 0x0F
                val bpsCode = (frameHdr[3].toInt() and 0x0E) ushr 1

                FlacInfo(
                    minBlockSize = minBlock,
                    maxBlockSize = maxBlock,
                    minFrameSize = minFrame,
                    maxFrameSize = maxFrame,
                    sampleRate = sampleRate,
                    channels = channels,
                    bitsPerSample = bps,
                    totalSamples = totalSamples,
                    audioDataOffset = pos,
                    hasValidFirstFrameSync = hasSync,
                    firstFrameSampleRateCode = srCode,
                    firstFrameBpsCode = bpsCode,
                )
            }
        }.getOrNull()
    }
}
