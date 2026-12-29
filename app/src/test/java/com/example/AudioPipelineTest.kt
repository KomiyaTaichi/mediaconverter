package com.example

import com.example.audio.AudioEncoder
import com.example.audio.FormatSupport
import com.example.audio.MultiTrackMixer
import com.example.audio.OggOpusDemuxer
import com.example.model.AudioTrackItem
import com.example.model.ExportSettings
import com.example.model.MergeMode
import com.example.model.OutputFormat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class AudioPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun inspectRealUploadedOpusFile() {
        val candidates = listOf(
            File("/.aistudio/artifacts/brain/16bde2c3-adbe-49ce-952f-866a18b879de/.system_generated/logs/media/step_56_media_0.ogg"),
            File("../.aistudio/artifacts/brain/16bde2c3-adbe-49ce-952f-866a18b879de/.system_generated/logs/media/step_56_media_0.ogg"),
        )
        val file = candidates.firstOrNull { it.exists() }
        if (file == null) {
            println("REAL_OPUS_TEST: File not mounted in JVM test path, skipping direct file read.")
            return
        }
        assertTrue("Uploaded file should be valid Ogg container", OggOpusDemuxer.isOggFile(file))
        val streams = OggOpusDemuxer.inspectStreams(file)
        println("REAL_OPUS_TEST: size=${file.length()} bytes, streams=${streams.size}")
        // Also inspect raw OpusHead & OpusTags packets
        file.inputStream().buffered().use { ins ->
            var pageIdx = 0
            while (pageIdx < 5) {
                val fixed = ByteArray(27)
                if (ins.read(fixed) != 27) break
                val segCount = fixed[26].toInt() and 0xFF
                val segs = ByteArray(segCount)
                if (ins.read(segs) != segCount) break
                val bodySize = segs.sumOf { it.toInt() and 0xFF }
                val body = ByteArray(bodySize)
                var got = 0
                while (got < bodySize) {
                    val r = ins.read(body, got, bodySize - got)
                    if (r <= 0) break
                    got += r
                }
                if (pageIdx == 0) {
                    val hex = body.joinToString(" ") { "%02X".format(it) }
                    println("REAL_OPUS_TEST: OpusHead(${body.size}): $hex")
                } else if (pageIdx == 1) {
                    val bb = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
                    var p = 8
                    val vLen = bb.getInt(p); p += 4
                    val vendor = String(body, p, vLen.coerceAtMost(body.size - p), Charsets.UTF_8)
                    p += vLen
                    val count = if (p + 4 <= body.size) bb.getInt(p) else 0; p += 4
                    println("REAL_OPUS_TEST: OpusTags vendor='$vendor' count=$count")
                    for (i in 0 until count.coerceAtMost(40)) {
                        if (p + 4 > body.size) break
                        val len = bb.getInt(p); p += 4
                        if (len < 0 || p + len > body.size) break
                        println("REAL_OPUS_TEST: tag[$i]=${String(body, p, len, Charsets.UTF_8)}")
                        p += len
                    }
                }
                pageIdx++
            }
        }
        streams.forEachIndexed { idx, s ->
            println(
                "REAL_OPUS_TEST: stream[$idx] serial=${s.serialNumber} ch=${s.channelCount} " +
                    "inSr=${s.inputSampleRate} preSkip=${s.preSkip} durMs=${s.durationMs} " +
                    "bytes=${s.byteCount} title=${s.title} artist=${s.artist} lang=${s.language}",
            )
        }
        assertEquals(1, streams.size)
        assertEquals(12, streams.first().channelCount)
        assertEquals(255, streams.first().mappingFamily)
        assertEquals(6, streams.first().streamCount)
        assertEquals(6, streams.first().coupledCount)
        assertEquals(listOf("vocal", "drums", "bass", "guitar", "piano", "other"), streams.first().stemLabels)

        // Split the real 12-channel 6-stem Opus file losslessly into 6 standalone stereo .opus files!
        val outDir = tempFolder.newFolder("stems")
        val stems = OggOpusDemuxer.splitMultistreamOpus(file, outDir)
        println("REAL_OPUS_TEST: split stems=${stems.size}")
        stems.forEachIndexed { idx, stem ->
            val kbps = if (stem.durationMs > 0) (stem.byteCount * 8L) / stem.durationMs else 0L
            println(
                "REAL_OPUS_TEST: stem[$idx] name='${stem.displayName}' ch=${stem.channelCount} " +
                    "durMs=${stem.durationMs} fileBytes=${stem.file.length()} kbps=$kbps",
            )
            assertTrue("Stem $idx should be valid Ogg", OggOpusDemuxer.isOggFile(stem.file))
            val check = OggOpusDemuxer.inspectStreams(stem.file)
            assertEquals(1, check.size)
            assertEquals(0, check[0].mappingFamily)
            assertEquals(1, check[0].streamCount)
            assertEquals(2, check[0].channelCount)
            assertTrue("Stem $idx should have full duration", check[0].durationMs >= 80_000L)
        }
        assertEquals(6, stems.size)
    }

    @Test
    fun demuxMultiplexedTwoStreamOggOpus() {
        val muxed = tempFolder.newFile("multi.opus")
        val stream1Head = buildOpusHead(channels = 2, preSkip = 312, inputRate = 48000)
        val stream1Tags = buildOpusTags(mapOf("TITLE" to "Vocal", "LANGUAGE" to "jpn"))
        val stream2Head = buildOpusHead(channels = 1, preSkip = 312, inputRate = 48000)
        val stream2Tags = buildOpusTags(mapOf("TITLE" to "Drums", "LANGUAGE" to "eng"))

        ByteArrayOutputStream().use { out ->
            out.write(buildOggPage(serial = 1001, headerType = 0x02, granule = 0L, body = stream1Head))
            out.write(buildOggPage(serial = 2002, headerType = 0x02, granule = 0L, body = stream2Head))
            out.write(buildOggPage(serial = 1001, headerType = 0x00, granule = 0L, body = stream1Tags))
            out.write(buildOggPage(serial = 2002, headerType = 0x00, granule = 0L, body = stream2Tags))
            // 2 seconds at 48kHz = 96000 + preSkip
            out.write(buildOggPage(serial = 1001, headerType = 0x04, granule = 96312L, body = ByteArray(120) { 0x11 }))
            out.write(buildOggPage(serial = 2002, headerType = 0x04, granule = 144312L, body = ByteArray(180) { 0x22 }))
            muxed.writeBytes(out.toByteArray())
        }

        assertTrue(OggOpusDemuxer.isOggFile(muxed))
        val streams = OggOpusDemuxer.inspectStreams(muxed)
        assertEquals(2, streams.size)
        assertEquals("Vocal", streams[0].title)
        assertEquals("jpn", streams[0].language)
        assertEquals(2, streams[0].channelCount)
        assertEquals(2000L, streams[0].durationMs)

        assertEquals("Drums", streams[1].title)
        assertEquals(1, streams[1].channelCount)
        assertEquals(3000L, streams[1].durationMs)

        val out1 = tempFolder.newFile("s1.opus")
        assertTrue(OggOpusDemuxer.demuxStream(muxed, 1001, out1))
        val s1Check = OggOpusDemuxer.inspectStreams(out1)
        assertEquals(1, s1Check.size)
        assertEquals("Vocal", s1Check[0].title)
    }

    @Test
    fun mixOverlayAndConcatenateAndEncodeWavFlac() = runTest {
        val sampleRate = 24000
        val channels = 2
        val halfSecFrames = sampleRate / 2

        val pcmA = writeSinePcm(tempFolder.newFile("a.pcm"), sampleRate, channels, halfSecFrames, 440.0, 0.4)
        val pcmB = writeSinePcm(tempFolder.newFile("b.pcm"), sampleRate, channels, halfSecFrames, 660.0, 0.4)

        val trackA = AudioTrackItem(
            id = "a", sourcePath = pcmA.absolutePath, sourceFileName = "a.pcm",
            containerTrackIndex = 0, displayName = "Track A", codecLabel = "PCM",
            mimeType = "audio/raw", sampleRate = sampleRate, channelCount = channels,
            durationMs = 500L, bitrateKbps = 0, pan = -0.5f,
        )
        val trackB = AudioTrackItem(
            id = "b", sourcePath = pcmB.absolutePath, sourceFileName = "b.pcm",
            containerTrackIndex = 0, displayName = "Track B", codecLabel = "PCM",
            mimeType = "audio/raw", sampleRate = sampleRate, channelCount = channels,
            durationMs = 500L, bitrateKbps = 0, offsetMs = 250L, pan = 0.5f,
        )

        val overlayOut = tempFolder.newFile("overlay.pcm")
        val overlayResult = MultiTrackMixer.mix(
            sources = listOf(
                MultiTrackMixer.TrackPcmSource(trackA, pcmA, halfSecFrames.toLong()),
                MultiTrackMixer.TrackPcmSource(trackB, pcmB, halfSecFrames.toLong()),
            ),
            outputPcmFile = overlayOut,
            sampleRate = sampleRate,
            channels = channels,
            mergeMode = MergeMode.OVERLAY,
            enableSoftLimiter = true,
            enableNormalize = true,
        )
        assertEquals(750L, overlayResult.durationMs)
        assertTrue(overlayResult.peakAmplitude > 0.9f)

        val concatOut = tempFolder.newFile("concat.pcm")
        val concatResult = MultiTrackMixer.mix(
            sources = listOf(
                MultiTrackMixer.TrackPcmSource(trackA, pcmA, halfSecFrames.toLong()),
                MultiTrackMixer.TrackPcmSource(trackB, pcmB, halfSecFrames.toLong()),
            ),
            outputPcmFile = concatOut,
            sampleRate = sampleRate,
            channels = channels,
            mergeMode = MergeMode.CONCATENATE,
            enableSoftLimiter = true,
            enableNormalize = true,
        )
        assertEquals(1000L, concatResult.durationMs)

        // Encode WAV
        val wavFile = tempFolder.newFile("out.wav")
        AudioEncoder.encode(concatOut, wavFile, OutputFormat.WAV, sampleRate, channels, 0)
        val wavBytes = wavFile.readBytes()
        assertEquals("RIFF", String(wavBytes, 0, 4))
        assertEquals("WAVE", String(wavBytes, 8, 4))
        assertEquals(44L + concatOut.length(), wavBytes.size.toLong())

        // Encode pure-Kotlin FLAC (MediaCodec unavailable in JVM unit test -> fallback executes)
        val flacFile = tempFolder.newFile("out.flac")
        AudioEncoder.encode(concatOut, flacFile, OutputFormat.FLAC, sampleRate, channels, 0)
        val flacBytes = flacFile.readBytes()
        assertEquals("fLaC", String(flacBytes, 0, 4))
        assertEquals(0x80.toByte(), flacBytes[4]) // isLast=1, STREAMINFO=0
        assertEquals(34, flacBytes[7].toInt() and 0xFF)
        // First audio frame sync code: 0xFF 0xF8
        assertEquals(0xFF.toByte(), flacBytes[42])
        assertEquals(0xF8.toByte(), flacBytes[43])
        // Verify 24 kHz sample rate code (0x07) in low nibble of byte 44
        assertEquals(0x07, flacBytes[44].toInt() and 0x0F)
    }

    @Test
    fun formatSupportHelpers() {
        assertEquals("01:19", FormatSupport.formatDuration(79_000L))
        assertEquals(48000, FormatSupport.coerceSampleRate(OutputFormat.OPUS, 44100))
        assertEquals(44100, FormatSupport.coerceSampleRate(OutputFormat.M4A, 44100))
        assertEquals("mix_a_b", FormatSupport.sanitizeFileName("mix/a:b"))
        assertFalse(FormatSupport.estimateOutputBytes(ExportSettings(OutputFormat.WAV), 10_000L) <= 0L)
    }

    private fun writeSinePcm(
        file: File,
        sampleRate: Int,
        channels: Int,
        frames: Int,
        freqHz: Double,
        amplitude: Double,
    ): File {
        val bb = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            val s = (sin(2.0 * PI * freqHz * f / sampleRate) * amplitude * 32767.0).toInt().toShort()
            repeat(channels) { bb.putShort(s) }
        }
        file.writeBytes(bb.array())
        return file
    }

    private fun buildOpusHead(channels: Int, preSkip: Int, inputRate: Int): ByteArray {
        val buf = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("OpusHead".toByteArray())
        buf.put(1) // version
        buf.put(channels.toByte())
        buf.putShort(preSkip.toShort())
        buf.putInt(inputRate)
        buf.putShort(0) // output gain
        buf.put(0) // mapping family
        return buf.array()
    }

    private fun buildOpusTags(tags: Map<String, String>): ByteArray {
        val vendor = "OpusMixTest".toByteArray()
        val encoded = tags.map { (k, v) -> "$k=$v".toByteArray() }
        val total = 8 + 4 + vendor.size + 4 + encoded.sumOf { 4 + it.size }
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("OpusTags".toByteArray())
        buf.putInt(vendor.size)
        buf.put(vendor)
        buf.putInt(encoded.size)
        encoded.forEach {
            buf.putInt(it.size)
            buf.put(it)
        }
        return buf.array()
    }

    private fun buildOggPage(serial: Int, headerType: Int, granule: Long, body: ByteArray): ByteArray {
        val segs = mutableListOf<Byte>()
        var rem = body.size
        while (rem >= 255) {
            segs.add(255.toByte())
            rem -= 255
        }
        segs.add(rem.toByte())
        val out = ByteBuffer.allocate(27 + segs.size + body.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("OggS".toByteArray())
        out.put(0) // version
        out.put(headerType.toByte())
        out.putLong(granule)
        out.putInt(serial)
        out.putInt(0) // seq
        out.putInt(0) // crc (not validated by scanner)
        out.put(segs.size.toByte())
        out.put(segs.toByteArray())
        out.put(body)
        return out.array()
    }
}
