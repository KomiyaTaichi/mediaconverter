package com.example.audio

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Java LAME MP3 encoder powered by `de.sciss.jump3r.mp3.*`.
 * Avoids `de.sciss.jump3r.lowlevel.LameEncoder` because Android does not ship `javax.sound.sampled`.
 */
object Mp3Encoder {

    private const val CHUNK_FRAMES = 4096
    // LAME worst-case output buffer formula: 1.25 * numSamples + 7200
    private const val MP3_BUFFER_SIZE = 16384

    suspend fun encode(
        pcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        onProgress: (Float) -> Unit = {},
    ) {
        val safeChannels = channels.coerceIn(1, 2)
        val safeSampleRate = coerceMp3SampleRate(sampleRate)
        // MPEG-1 (32/44.1/48 kHz) supports 32..320 kbps; MPEG-2 (16/22.05/24 kHz) caps at 160 kbps.
        val maxBitrate = if (safeSampleRate < 32000) 160 else 320
        val safeBitrate = bitrateKbps.coerceIn(32, maxBitrate)

        val lame = createWiredLame()
        val gfp = lame.lame_init()
            ?: throw IllegalStateException("無法初始化 MP3 編碼器")

        try {
            gfp.num_channels = safeChannels
            gfp.in_samplerate = safeSampleRate
            gfp.out_samplerate = safeSampleRate
            gfp.brate = safeBitrate
            gfp.VBR = VbrMode.vbr_off
            gfp.quality = 0 // 0 = highest LAME psychoacoustic quality
            gfp.mode = if (safeChannels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
            gfp.bWriteVbrTag = false
            gfp.write_id3tag_automatic = false

            val initRc = lame.lame_init_params(gfp)
            if (initRc < 0) {
                throw IllegalStateException("MP3 編碼參數無效 (code=$initRc, sr=$safeSampleRate, ch=$safeChannels, kbps=$safeBitrate)")
            }

            val bytesPerFrame = safeChannels * 2
            val totalBytes = pcmFile.length().coerceAtLeast(1L)
            val pcmBuf = ByteArray(CHUNK_FRAMES * bytesPerFrame)
            val left = IntArray(CHUNK_FRAMES)
            val right = if (safeChannels == 2) IntArray(CHUNK_FRAMES) else left
            val mp3Buf = ByteArray(MP3_BUFFER_SIZE)
            var bytesReadTotal = 0L

            BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
                BufferedInputStream(FileInputStream(pcmFile), 64 * 1024).use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = readAvailableFrames(input, pcmBuf, bytesPerFrame)
                        if (read <= 0) break
                        val frames = read / bytesPerFrame

                        val shorts = ByteBuffer.wrap(pcmBuf, 0, read)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer()
                        if (safeChannels == 1) {
                            for (i in 0 until frames) {
                                // jump3r's lame_encode_buffer_int multiplies by 1/65536, so scale 16-bit PCM to 32-bit.
                                left[i] = shorts.get(i).toInt() shl 16
                            }
                        } else {
                            for (i in 0 until frames) {
                                val base = i * 2
                                left[i] = shorts.get(base).toInt() shl 16
                                right[i] = shorts.get(base + 1).toInt() shl 16
                            }
                        }

                        val encoded = lame.lame_encode_buffer_int(
                            gfp, left, right, frames, mp3Buf, 0, mp3Buf.size,
                        )
                        if (encoded < 0) {
                            throw IllegalStateException("MP3 編碼失敗 (code=$encoded)")
                        }
                        if (encoded > 0) {
                            out.write(mp3Buf, 0, encoded)
                        }

                        bytesReadTotal += read
                        onProgress((bytesReadTotal.toFloat() / totalBytes).coerceIn(0f, 0.96f))
                    }
                }

                val flushed = lame.lame_encode_flush(gfp, mp3Buf, 0, mp3Buf.size)
                if (flushed > 0) {
                    out.write(mp3Buf, 0, flushed)
                }
                out.flush()
            }
            onProgress(1f)
        } finally {
            runCatching { lame.lame_close(gfp) }
        }
    }

    /**
     * Direct 32-bit IEEE float LE -> LAME MP3 encoder at quality=0 (best).
     * Avoids intermediate 16-bit quantization so the psychoacoustic model sees full dynamic resolution.
     */
    suspend fun encodeFromFloat(
        floatPcmFile: File,
        outputFile: File,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        onProgress: (Float) -> Unit = {},
    ) {
        val safeChannels = channels.coerceIn(1, 2)
        val safeSampleRate = coerceMp3SampleRate(sampleRate)
        val maxBitrate = if (safeSampleRate < 32000) 160 else 320
        val safeBitrate = bitrateKbps.coerceIn(32, maxBitrate)

        val lame = createWiredLame()
        val gfp = lame.lame_init()
            ?: throw IllegalStateException("無法初始化 MP3 編碼器")

        try {
            gfp.num_channels = safeChannels
            gfp.in_samplerate = safeSampleRate
            gfp.out_samplerate = safeSampleRate
            gfp.brate = safeBitrate
            gfp.VBR = VbrMode.vbr_off
            gfp.quality = 0 // 0 = highest LAME psychoacoustic quality
            gfp.mode = if (safeChannels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
            gfp.bWriteVbrTag = false
            gfp.write_id3tag_automatic = false

            val initRc = lame.lame_init_params(gfp)
            if (initRc < 0) {
                throw IllegalStateException("MP3 編碼參數無效 (code=$initRc, sr=$safeSampleRate, ch=$safeChannels, kbps=$safeBitrate)")
            }

            val bytesPerFrame = safeChannels * 4
            val totalBytes = floatPcmFile.length().coerceAtLeast(1L)
            val pcmBuf = ByteArray(CHUNK_FRAMES * bytesPerFrame)
            val left = IntArray(CHUNK_FRAMES)
            val right = if (safeChannels == 2) IntArray(CHUNK_FRAMES) else left
            val mp3Buf = ByteArray(MP3_BUFFER_SIZE)
            var bytesReadTotal = 0L

            BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
                BufferedInputStream(FileInputStream(floatPcmFile), 64 * 1024).use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = readAvailableFrames(input, pcmBuf, bytesPerFrame)
                        if (read <= 0) break
                        val frames = read / bytesPerFrame

                        val bb = ByteBuffer.wrap(pcmBuf, 0, read).order(ByteOrder.LITTLE_ENDIAN)
                        if (safeChannels == 1) {
                            for (i in 0 until frames) {
                                left[i] = floatToInt32(bb.getFloat(i * 4))
                            }
                        } else {
                            for (i in 0 until frames) {
                                val base = i * 8
                                left[i] = floatToInt32(bb.getFloat(base))
                                right[i] = floatToInt32(bb.getFloat(base + 4))
                            }
                        }

                        val encoded = lame.lame_encode_buffer_int(
                            gfp, left, right, frames, mp3Buf, 0, mp3Buf.size,
                        )
                        if (encoded < 0) {
                            throw IllegalStateException("MP3 編碼失敗 (code=$encoded)")
                        }
                        if (encoded > 0) {
                            out.write(mp3Buf, 0, encoded)
                        }

                        bytesReadTotal += read
                        onProgress((bytesReadTotal.toFloat() / totalBytes).coerceIn(0f, 0.96f))
                    }
                }

                val flushed = lame.lame_encode_flush(gfp, mp3Buf, 0, mp3Buf.size)
                if (flushed > 0) {
                    out.write(mp3Buf, 0, flushed)
                }
                out.flush()
            }
            onProgress(1f)
        } finally {
            runCatching { lame.lame_close(gfp) }
        }
    }

    private fun floatToInt32(value: Float): Int {
        val clamped = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        return (clamped * 2147483647.0).toLong().coerceIn(-2147483648L, 2147483647L).toInt()
    }

    private fun createWiredLame(): Lame {
        val lame = Lame()
        val ga = GainAnalysis()
        val bs = BitStream()
        val p = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val id3 = ID3Tag()
        val rv = Reservoir()
        val tak = Takehiro()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()

        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        p.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)
        return lame
    }

    private fun coerceMp3SampleRate(sampleRate: Int): Int {
        val validRates = intArrayOf(16000, 22050, 24000, 32000, 44100, 48000)
        if (sampleRate in validRates) return sampleRate
        return validRates.minByOrNull { kotlin.math.abs(it - sampleRate) } ?: 44100
    }

    private fun readAvailableFrames(
        input: BufferedInputStream,
        buffer: ByteArray,
        bytesPerFrame: Int,
    ): Int {
        val first = input.read(buffer, 0, buffer.size)
        if (first <= 0) return -1
        var total = first
        val remainder = total % bytesPerFrame
        if (remainder != 0) {
            val need = bytesPerFrame - remainder
            var extra = 0
            while (extra < need) {
                val r = input.read(buffer, total + extra, need - extra)
                if (r <= 0) break
                extra += r
            }
            total += extra
        }
        return total - (total % bytesPerFrame)
    }
}
