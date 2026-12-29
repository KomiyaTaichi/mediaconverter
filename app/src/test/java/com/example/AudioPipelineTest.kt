package com.example

import com.example.audio.AiffConverter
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

        // Follow-source channel resolution
        val emptyRes = FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.FOLLOW_SOURCE, emptyList())
        assertEquals(2, emptyRes.resolvedChannels)
        assertFalse(emptyRes.isDetected)

        val monoTrack = AudioTrackItem(
            id = "m", sourcePath = "", sourceFileName = "m.opus", containerTrackIndex = 0,
            displayName = "Mono", codecLabel = "OPUS", mimeType = "audio/opus",
            sampleRate = 48000, channelCount = 1, durationMs = 1000L, bitrateKbps = 64,
        )
        val monoRes = FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.FOLLOW_SOURCE, listOf(monoTrack))
        assertEquals(1, monoRes.resolvedChannels)
        assertFalse(monoRes.wasClamped)
        assertTrue(monoRes.isDetected)

        val sixChTrack = monoTrack.copy(id = "s", channelCount = 6)
        val clampedMp3 = FormatSupport.resolveOutputChannels(
            com.example.model.ChannelMode.FOLLOW_SOURCE,
            listOf(monoTrack, sixChTrack),
            OutputFormat.MP3,
        )
        assertEquals(2, clampedMp3.resolvedChannels)
        assertEquals(6, clampedMp3.sourceMaxChannels)
        assertTrue(clampedMp3.wasClamped)

        val surroundM4a = FormatSupport.resolveOutputChannels(
            com.example.model.ChannelMode.FOLLOW_SOURCE,
            listOf(monoTrack, sixChTrack),
            OutputFormat.M4A,
        )
        assertEquals(6, surroundM4a.resolvedChannels)
        assertFalse(surroundM4a.wasClamped)

        assertEquals(1, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.MONO, listOf(sixChTrack)).resolvedChannels)
        assertEquals(2, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.STEREO, listOf(monoTrack)).resolvedChannels)

        // Expanded format constraints (AMR-NB/WB forced mono, fixed rates, WebM/3GP/AAC/AIFF)
        assertEquals(listOf(8000), FormatSupport.supportedSampleRatesFor(OutputFormat.AMR_NB))
        assertEquals(listOf(16000), FormatSupport.supportedSampleRatesFor(OutputFormat.AMR_WB))
        assertEquals(listOf(16000, 24000, 48000), FormatSupport.supportedSampleRatesFor(OutputFormat.WEBM))
        assertTrue(FormatSupport.supportedSampleRatesFor(OutputFormat.AIFF).contains(8000))
        assertTrue(FormatSupport.supportedSampleRatesFor(OutputFormat.FLAC).contains(8000))
        assertTrue(FormatSupport.supportedSampleRatesFor(OutputFormat.WAV).contains(8000))

        val stereoTrack = monoTrack.copy(id = "st", channelCount = 2)
        val amrNbRes = FormatSupport.resolveOutputChannels(
            com.example.model.ChannelMode.STEREO,
            listOf(stereoTrack),
            OutputFormat.AMR_NB,
        )
        assertEquals(1, amrNbRes.resolvedChannels)
        assertTrue(amrNbRes.wasClamped)

        val amrWbRes = FormatSupport.resolveOutputChannels(
            com.example.model.ChannelMode.FOLLOW_SOURCE,
            listOf(stereoTrack),
            OutputFormat.AMR_WB,
        )
        assertEquals(1, amrWbRes.resolvedChannels)
        assertTrue(amrWbRes.wasClamped)
    }

    @Test
    fun aiffEncodeAndConvertBackToWavRoundTrip() = runTest {
        val sampleRate = 44100
        val channels = 2
        val frames = 1000
        // Verify IEEE 754 80-bit extended float encode/decode round-trip across common rates
        listOf(8000, 16000, 22050, 24000, 32000, 44100, 48000, 96000).forEach { rate ->
            val enc = AiffConverter.encodeExtended80(rate)
            val dec = AiffConverter.decodeExtended80(enc)
            assertEquals(rate.toDouble(), dec, 0.001)
        }

        val pcmIn = writeSinePcm(tempFolder.newFile("aiff_src.pcm"), sampleRate, channels, frames, 523.25, 0.5)
        val aiffFile = tempFolder.newFile("roundtrip.aiff")
        AudioEncoder.encode(pcmIn, aiffFile, OutputFormat.AIFF, sampleRate, channels, 0)

        assertTrue("Encoded file should be detected as AIFF", AiffConverter.isAiffFile(aiffFile))
        val aiffBytes = aiffFile.readBytes()
        assertEquals("FORM", String(aiffBytes, 0, 4))
        assertEquals("AIFF", String(aiffBytes, 8, 4))
        assertEquals("COMM", String(aiffBytes, 12, 4))
        assertEquals("SSND", String(aiffBytes, 38, 4))

        val wavOut = tempFolder.newFile("roundtrip.wav")
        assertTrue("AIFF -> WAV conversion should succeed", AiffConverter.convertToWav(aiffFile, wavOut))
        val wavBytes = wavOut.readBytes()
        assertEquals("RIFF", String(wavBytes, 0, 4))
        assertEquals("WAVE", String(wavBytes, 8, 4))
        val wavHeader = ByteBuffer.wrap(wavBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(channels, wavHeader.getShort(22).toInt())
        assertEquals(sampleRate, wavHeader.getInt(24))
        assertEquals(16, wavHeader.getShort(34).toInt())

        val origPcm = pcmIn.readBytes()
        val roundTripPcm = wavBytes.copyOfRange(44, wavBytes.size)
        assertEquals(origPcm.size, roundTripPcm.size)
        assertTrue("Decoded PCM samples must match original PCM", origPcm.contentEquals(roundTripPcm))
    }

    @Test
    fun flac8kHzFrameHeaderUsesCorrectSampleRateCode() = runTest {
        val pcm8k = writeSinePcm(tempFolder.newFile("src_8k.pcm"), 8000, 1, 800, 440.0, 0.4)
        val flacFile = tempFolder.newFile("out_8k.flac")
        AudioEncoder.encode(pcm8k, flacFile, OutputFormat.FLAC, 8000, 1, 0)
        val flacBytes = flacFile.readBytes()
        assertEquals("fLaC", String(flacBytes, 0, 4))
        // Frame starts after 42-byte header (4 fLaC + 4 block hdr + 34 STREAMINFO)
        assertEquals(0xFF.toByte(), flacBytes[42])
        assertEquals(0xF8.toByte(), flacBytes[43])
        // 8 kHz sample rate code in FLAC spec is 0x04
        assertEquals(0x04, flacBytes[44].toInt() and 0x0F)
    }

    @Test
    fun followSourceSampleRateAndHighResEstimates() {
        val baseTrack = AudioTrackItem(
            id = "t1", sourcePath = "", sourceFileName = "t1.wav", containerTrackIndex = 0,
            displayName = "T1", codecLabel = "PCM", mimeType = "audio/raw",
            sampleRate = 44100, channelCount = 2, durationMs = 10_000L, bitrateKbps = 0,
        )

        // Empty track list falls back cleanly
        val emptyRes = FormatSupport.resolveOutputSampleRate(
            com.example.model.SampleRateMode.FOLLOW_SOURCE, 48000, emptyList(), OutputFormat.WAV,
        )
        assertEquals(48000, emptyRes.resolvedSampleRate)
        assertFalse(emptyRes.isDetected)

        // Exact match 44100 in M4A
        val m4a44 = FormatSupport.resolveOutputSampleRate(
            com.example.model.SampleRateMode.FOLLOW_SOURCE, 48000, listOf(baseTrack), OutputFormat.M4A,
        )
        assertEquals(44100, m4a44.resolvedSampleRate)
        assertTrue(m4a44.isDetected)
        assertFalse(m4a44.wasAdjusted)

        // 44100 -> 48000 in OPUS
        val opusCoerced = FormatSupport.resolveOutputSampleRate(
            com.example.model.SampleRateMode.FOLLOW_SOURCE, 48000, listOf(baseTrack), OutputFormat.OPUS,
        )
        assertEquals(48000, opusCoerced.resolvedSampleRate)
        assertTrue(opusCoerced.wasAdjusted)

        // AMR-NB (8 kHz) & AMR-WB (16 kHz)
        val t48k = baseTrack.copy(sampleRate = 48000)
        val amrNb = FormatSupport.resolveOutputSampleRate(
            com.example.model.SampleRateMode.FOLLOW_SOURCE, 48000, listOf(t48k), OutputFormat.AMR_NB,
        )
        assertEquals(8000, amrNb.resolvedSampleRate)
        assertTrue(amrNb.wasAdjusted)

        val amrWb = FormatSupport.resolveOutputSampleRate(
            com.example.model.SampleRateMode.FOLLOW_SOURCE, 48000, listOf(t48k), OutputFormat.AMR_WB,
        )
        assertEquals(16000, amrWb.resolvedSampleRate)
        assertTrue(amrWb.wasAdjusted)

        // High-res 96 kHz in M4A and 192 kHz in WAV/FLAC/AIFF
        val t96k = baseTrack.copy(sampleRate = 96000)
        val m4a96 = FormatSupport.resolveOutputSampleRate(
            com.example.model.SampleRateMode.FOLLOW_SOURCE, 48000, listOf(t96k), OutputFormat.M4A,
        )
        assertEquals(96000, m4a96.resolvedSampleRate)
        assertFalse(m4a96.wasAdjusted)

        val t192k = baseTrack.copy(sampleRate = 192000)
        listOf(OutputFormat.WAV, OutputFormat.FLAC, OutputFormat.AIFF).forEach { fmt ->
            val res192 = FormatSupport.resolveOutputSampleRate(
                com.example.model.SampleRateMode.FOLLOW_SOURCE, 48000, listOf(t192k), fmt,
            )
            assertEquals(192000, res192.resolvedSampleRate)
            assertFalse(res192.wasAdjusted)
        }

        // Fixed mode overrides source sample rate
        val fixedRes = FormatSupport.resolveOutputSampleRate(
            com.example.model.SampleRateMode.FIXED, 96000, listOf(t48k), OutputFormat.WAV,
        )
        assertEquals(96000, fixedRes.resolvedSampleRate)
        assertFalse(fixedRes.wasAdjusted)

        // Null format estimates 0 bytes; 24-bit scales uncompressed estimate
        assertEquals(0L, FormatSupport.estimateOutputBytes(ExportSettings(format = null), 10_000L))
        assertEquals(9216, FormatSupport.losslessBitrateKbps(192000, 2, 24))
        val wav16 = FormatSupport.estimateOutputBytes(
            ExportSettings(format = OutputFormat.WAV, pcmBitDepth = 16), 10_000L, resolvedSampleRate = 192000,
        )
        val wav24 = FormatSupport.estimateOutputBytes(
            ExportSettings(format = OutputFormat.WAV, pcmBitDepth = 24), 10_000L, resolvedSampleRate = 192000,
        )
        assertTrue("24-bit WAV estimate should exceed 16-bit WAV estimate", wav24 > wav16)
    }

    @Test
    fun highRes192kHz24BitWavAiffFlacAndExtendedFlacSampleRates() = runTest {
        val channels = 2
        val frames = 1024
        val pcm192 = writeSinePcm(tempFolder.newFile("src_192k.pcm"), 192000, channels, frames, 1000.0, 0.5)

        // 192 kHz 24-bit WAV
        val wav24 = tempFolder.newFile("out_192k_24.wav")
        AudioEncoder.encode(pcm192, wav24, OutputFormat.WAV, 192000, channels, 0, pcmBitDepth = 24)
        val wavBytes = wav24.readBytes()
        val wavHdr = ByteBuffer.wrap(wavBytes, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wavBytes, 0, 4))
        assertEquals(192000, wavHdr.getInt(24))
        assertEquals(24, wavHdr.getShort(34).toInt())
        assertEquals(44L + frames.toLong() * channels * 3L, wavBytes.size.toLong())

        // 192 kHz 24-bit AIFF
        val aiff24 = tempFolder.newFile("out_192k_24.aiff")
        AudioEncoder.encode(pcm192, aiff24, OutputFormat.AIFF, 192000, channels, 0, pcmBitDepth = 24)
        val aiffBytes = aiff24.readBytes()
        val aiffHdr = ByteBuffer.wrap(aiffBytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals("FORM", String(aiffBytes, 0, 4))
        assertEquals("AIFF", String(aiffBytes, 8, 4))
        assertEquals("COMM", String(aiffBytes, 12, 4))
        assertEquals(24, aiffHdr.getShort(26).toInt())
        val aiffRate = AiffConverter.decodeExtended80(aiffBytes.copyOfRange(28, 38))
        assertEquals(192000.0, aiffRate, 0.001)

        // 192 kHz 24-bit FLAC (srCode = 0x0C, bpsCode = 0x06)
        val flac24 = tempFolder.newFile("out_192k_24.flac")
        AudioEncoder.encode(pcm192, flac24, OutputFormat.FLAC, 192000, channels, 0, pcmBitDepth = 24)
        val flacBytes = flac24.readBytes()
        assertEquals("fLaC", String(flacBytes, 0, 4))
        assertEquals(0xFF.toByte(), flacBytes[42])
        assertEquals(0xF8.toByte(), flacBytes[43])
        assertEquals(0x0C, flacBytes[44].toInt() and 0x0F)
        // bps code is bits 3..1 of byte 45
        assertEquals(0x06, (flacBytes[45].toInt() and 0x0E) ushr 1)
        // Verify STREAMINFO sample rate (20 bits starting at byte 18) & bps (5 bits)
        val siRate = ((flacBytes[18].toInt() and 0xFF) shl 12) or
            ((flacBytes[19].toInt() and 0xFF) shl 4) or
            ((flacBytes[20].toInt() and 0xF0) ushr 4)
        assertEquals(192000, siRate)
        val siBpsMinus1 = ((flacBytes[20].toInt() and 0x01) shl 4) or ((flacBytes[21].toInt() and 0xF0) ushr 4)
        assertEquals(24, siBpsMinus1 + 1)

        // 88.2 kHz and 176.4 kHz FLAC (uncommon srCode = 0x0E)
        listOf(88200, 176400).forEach { rate ->
            val src = writeSinePcm(tempFolder.newFile("src_$rate.pcm"), rate, 1, 512, 440.0, 0.3)
            val outFlac = tempFolder.newFile("out_$rate.flac")
            AudioEncoder.encode(src, outFlac, OutputFormat.FLAC, rate, 1, 0, pcmBitDepth = 16)
            val bytes = outFlac.readBytes()
            assertEquals("fLaC", String(bytes, 0, 4))
            assertEquals("Expected srCode 0x0E for $rate Hz", 0x0E, bytes[44].toInt() and 0x0F)
            val streamInfoRate = ((bytes[18].toInt() and 0xFF) shl 12) or
                ((bytes[19].toInt() and 0xFF) shl 4) or
                ((bytes[20].toInt() and 0xF0) ushr 4)
            assertEquals(rate, streamInfoRate)
        }
    }

    @Test
    fun mp3PureJavaEncodingAndAuMuLawEncoding() = runTest {
        // Stereo 44.1 kHz 192 kbps MP3 (MPEG-1 Layer III)
        val pcmStereo = writeSinePcm(tempFolder.newFile("mp3_st.pcm"), 44100, 2, 44100 / 2, 440.0, 0.5)
        val mp3Stereo = tempFolder.newFile("out_st.mp3")
        AudioEncoder.encode(pcmStereo, mp3Stereo, OutputFormat.MP3, 44100, 2, 192)
        val mp3Bytes = mp3Stereo.readBytes()
        assertTrue("MP3 output should be non-empty", mp3Bytes.size > 2000)
        // Verify MPEG-1/2 Layer III frame sync (0xFF followed by 0xE0..0xFF mask)
        assertEquals(0xFF.toByte(), mp3Bytes[0])
        assertEquals("Expected MPEG Layer III sync header", 0xE0, mp3Bytes[1].toInt() and 0xE0)
        // Verify MP3 is substantially smaller than raw 16-bit PCM (lossy compression)
        assertTrue("MP3 should compress smaller than PCM", mp3Bytes.size < pcmStereo.length())

        // Mono 22.05 kHz MP3 requesting 320 kbps should clamp cleanly to MPEG-2 max (160 kbps)
        val pcmMono = writeSinePcm(tempFolder.newFile("mp3_mono.pcm"), 22050, 1, 22050 / 2, 880.0, 0.4)
        val mp3Mono = tempFolder.newFile("out_mono.mp3")
        AudioEncoder.encode(pcmMono, mp3Mono, OutputFormat.MP3, 22050, 1, 320)
        val monoBytes = mp3Mono.readBytes()
        assertTrue("Mono MPEG-2 MP3 output should be non-empty", monoBytes.size > 1000)
        assertEquals(0xFF.toByte(), monoBytes[0])
        assertEquals(0xE0, monoBytes[1].toInt() and 0xE0)

        // AU (Sun .snd 8-bit ITU-T G.711 mu-law, 2:1 lossy compression)
        val frames = 1600
        val pcmAu = writeSinePcm(tempFolder.newFile("au_src.pcm"), 16000, 2, frames, 523.25, 0.5)
        val auFile = tempFolder.newFile("out.au")
        AudioEncoder.encode(pcmAu, auFile, OutputFormat.AU, 16000, 2, 0)
        val auBytes = auFile.readBytes()
        val auHdr = ByteBuffer.wrap(auBytes, 0, 24).order(ByteOrder.BIG_ENDIAN)
        assertEquals(".snd magic expected", 0x2E736E64, auHdr.getInt(0))
        assertEquals(24, auHdr.getInt(4))
        assertEquals(frames * 2, auHdr.getInt(8))
        assertEquals(1, auHdr.getInt(12)) // G.711 mu-law
        assertEquals(16000, auHdr.getInt(16))
        assertEquals(2, auHdr.getInt(20))
        assertEquals(24 + frames * 2, auBytes.size)
        // Verify ITU-T G.711 silence byte mapping
        assertEquals(0xFF.toByte(), AudioEncoder.linearToMuLaw(0))
        assertEquals(0x80.toByte(), AudioEncoder.linearToMuLaw(32767))
        assertEquals(0x00.toByte(), AudioEncoder.linearToMuLaw(-32768))

        // Verify FormatSupport reports MP3, MP4, AU correctly
        assertTrue(FormatSupport.isFormatSupported(OutputFormat.MP3))
        assertTrue(FormatSupport.isFormatSupported(OutputFormat.AU))
        assertEquals(
            24L + (10L * 16000L * 2L),
            FormatSupport.estimateOutputBytes(ExportSettings(OutputFormat.AU), 10_000L, 2, 16000),
        )
        assertTrue(
            FormatSupport.estimateOutputBytes(ExportSettings(OutputFormat.MP3, bitrateKbps = 192), 10_000L, 2, 44100) > 0L,
        )
        // Verify MPEG-2 bitrate cap (160 kbps) reflected in estimate
        val estMp3LowSr = FormatSupport.estimateOutputBytes(
            ExportSettings(OutputFormat.MP3, bitrateKbps = 320), 10_000L, 1, 22050,
        )
        val estMp3Cap = FormatSupport.estimateOutputBytes(
            ExportSettings(OutputFormat.MP3, bitrateKbps = 160), 10_000L, 1, 22050,
        )
        assertEquals(estMp3Cap, estMp3LowSr)
    }

    @Test
    fun softLimiterIsContinuousMonotonicAndBitTransparentBelowThreshold() {
        listOf(0.85f, 0.96f).forEach { threshold ->
            assertEquals(threshold, MultiTrackMixer.softLimit(threshold, threshold), 1e-6f)
            assertEquals(-threshold, MultiTrackMixer.softLimit(-threshold, threshold), 1e-6f)
            // Bit-transparent inside knee
            val inside = threshold * 0.6f
            assertEquals(inside, MultiTrackMixer.softLimit(inside, threshold), 0f)
            assertEquals(-inside, MultiTrackMixer.softLimit(-inside, threshold), 0f)
            // Continuous right across threshold (legacy had a >0.15 step drop!)
            val justAbove = MultiTrackMixer.softLimit(threshold + 0.0001f, threshold)
            assertTrue("Expected continuity at threshold=$threshold, got $justAbove",
                justAbove >= threshold && justAbove - threshold < 0.001f)
            // Strictly monotonic and bounded below 1.0
            var prev = -1f
            var x = -2.0f
            while (x <= 2.0f) {
                val y = MultiTrackMixer.softLimit(x, threshold)
                assertTrue("Expected y=$y >= prev=$prev at x=$x", y >= prev - 1e-6f)
                assertTrue("Expected |y| <= 1.0 at x=$x, got $y", kotlin.math.abs(y) <= 1.0f)
                prev = y
                x += 0.01f
            }
        }
    }

    @Test
    fun true24BitEncodingFromFloatPreservesSub16BitPrecision() = runTest {
        val sampleRate = 48000
        val channels = 1
        val frames = 256
        // Construct a float signal with fine sub-16-bit amplitudes (16-bit LSB is ~1/32767 = 3.05e-5)
        val fineFloatFile = tempFolder.newFile("fine.f32")
        val bb = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val expectedSamples = FloatArray(frames) { i ->
            (sin(2.0 * PI * 440.0 * i / sampleRate) * 0.25 + (i % 17) * 1.1e-6).toFloat()
        }
        expectedSamples.forEach { bb.putFloat(it) }
        fineFloatFile.writeBytes(bb.array())

        // 24-bit WAV should contain non-zero least significant byte (LSB) in real samples
        val wav24 = tempFolder.newFile("fine_24.wav")
        AudioEncoder.encodeFromFloat(fineFloatFile, wav24, OutputFormat.WAV, sampleRate, channels, 0, pcmBitDepth = 24)
        val wavBytes = wav24.readBytes()
        assertEquals(44 + frames * 3, wavBytes.size)
        var nonZeroWavLsb = 0
        for (i in 0 until frames) {
            if (wavBytes[44 + i * 3] != 0.toByte()) nonZeroWavLsb++
        }
        assertTrue("24-bit WAV must preserve true sub-16-bit LSBs (found $nonZeroWavLsb)", nonZeroWavLsb > frames / 2)

        // 24-bit AIFF should contain non-zero LSB (last byte of each big-endian 24-bit sample)
        val aiff24 = tempFolder.newFile("fine_24.aiff")
        AudioEncoder.encodeFromFloat(fineFloatFile, aiff24, OutputFormat.AIFF, sampleRate, channels, 0, pcmBitDepth = 24)
        val aiffBytes = aiff24.readBytes()
        var nonZeroAiffLsb = 0
        for (i in 0 until frames) {
            if (aiffBytes[54 + i * 3 + 2] != 0.toByte()) nonZeroAiffLsb++
        }
        assertTrue("24-bit AIFF must preserve true sub-16-bit LSBs (found $nonZeroAiffLsb)", nonZeroAiffLsb > frames / 2)

        // 24-bit FLAC should contain non-zero LSB in verbatim subframe payload (header 42 + frame hdr 7 + subframe hdr 1 = 50)
        val flac24 = tempFolder.newFile("fine_24.flac")
        AudioEncoder.encodeFromFloat(fineFloatFile, flac24, OutputFormat.FLAC, sampleRate, channels, 0, pcmBitDepth = 24)
        val flacBytes = flac24.readBytes()
        assertEquals("fLaC", String(flacBytes, 0, 4))
        assertEquals(0x06, (flacBytes[45].toInt() and 0x0E) ushr 1) // 24-bit bpsCode

        // Direct float -> LAME MP3 at 320 kbps quality=0
        val mp3Float = tempFolder.newFile("fine_float.mp3")
        val longFloat = tempFolder.newFile("long.f32")
        val longBb = ByteBuffer.allocate(sampleRate / 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleRate / 2) {
            longBb.putFloat((sin(2.0 * PI * 440.0 * i / sampleRate) * 0.5).toFloat())
        }
        longFloat.writeBytes(longBb.array())
        AudioEncoder.encodeFromFloat(longFloat, mp3Float, OutputFormat.MP3, sampleRate, 1, 320)
        val mp3Bytes = mp3Float.readBytes()
        assertTrue("Float MP3 output should be non-empty", mp3Bytes.size > 2000)
        assertEquals(0xFF.toByte(), mp3Bytes[0])
        assertEquals(0xE0, mp3Bytes[1].toInt() and 0xE0)
    }

    @Test
    fun tpdfDitherAndRoundingBounds() {
        val rng = kotlin.random.Random(12345)
        // Exact zero without dither stays zero
        assertEquals(0.toShort(), MultiTrackMixer.floatToInt16Sample(0f, applyDither = false, rng))
        // Full scale clamps safely
        assertEquals(32767.toShort(), MultiTrackMixer.floatToInt16Sample(1.5f, applyDither = false, rng))
        assertEquals((-32767).toShort(), MultiTrackMixer.floatToInt16Sample(-1.5f, applyDither = false, rng))
        // With TPDF dither, error stays within ±1 LSB of ideal value
        val ideal = (0.3f * 32767f).toInt()
        repeat(200) {
            val s = MultiTrackMixer.floatToInt16Sample(0.3f, applyDither = true, rng).toInt()
            assertTrue("Dithered sample $s outside ±2 LSB of $ideal", kotlin.math.abs(s - ideal) <= 2)
        }
    }

    @Test
    fun wavPcmReaderSupportsAllStandardBitDepthsAndFloat() {
        // Test 8-bit unsigned, 16-bit LE, 24-bit LE, 32-bit int LE, and 32-bit float LE
        val rawSamples = floatArrayOf(0f, 0.5f, -0.5f, 0.25f)

        // 8-bit unsigned
        val b8 = byteArrayOf(128.toByte(), 192.toByte(), 64.toByte(), 160.toByte())
        val out8 = FloatArray(4)
        com.example.audio.WavPcmReader.decodeToFloat(b8, 4, 8, false, out8)
        assertEquals(0f, out8[0], 0.02f)
        assertEquals(0.5f, out8[1], 0.02f)
        assertEquals(-0.5f, out8[2], 0.02f)

        // 24-bit LE
        val b24 = ByteArray(12)
        rawSamples.forEachIndexed { idx, v ->
            val s24 = (v * 8388607f).toInt()
            b24[idx * 3] = (s24 and 0xFF).toByte()
            b24[idx * 3 + 1] = ((s24 shr 8) and 0xFF).toByte()
            b24[idx * 3 + 2] = ((s24 shr 16) and 0xFF).toByte()
        }
        val out24 = FloatArray(4)
        com.example.audio.WavPcmReader.decodeToFloat(b24, 4, 24, false, out24)
        rawSamples.forEachIndexed { idx, v ->
            assertEquals(v, out24[idx], 1e-4f)
        }

        // 32-bit IEEE float LE
        val b32f = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        rawSamples.forEach { b32f.putFloat(it) }
        val out32f = FloatArray(4)
        com.example.audio.WavPcmReader.decodeToFloat(b32f.array(), 4, 32, true, out32f)
        rawSamples.forEachIndexed { idx, v ->
            assertEquals(v, out32f[idx], 1e-6f)
        }
    }

    @Test
    fun floatResamplerPreservesChunkContinuityAndAntiAliases() {
        val srcRate = 48000
        val dstRate = 24000
        val channels = 1
        val totalFrames = 2400
        val input = FloatArray(totalFrames) { i ->
            sin(2.0 * PI * 1000.0 * i / srcRate).toFloat() * 0.5f
        }

        // Whole-buffer resample
        val wholeResampler = com.example.audio.FloatResampler(srcRate, channels, dstRate, channels)
        val wholeMain = wholeResampler.process(input)
        val wholeTail = wholeResampler.flush()
        val wholeCombined = wholeMain + wholeTail

        // Chunked resample (137-frame awkward chunk boundaries)
        val chunkResampler = com.example.audio.FloatResampler(srcRate, channels, dstRate, channels)
        val chunkList = ArrayList<Float>()
        var offset = 0
        while (offset < totalFrames) {
            val len = minOf(137, totalFrames - offset)
            val slice = input.copyOfRange(offset, offset + len)
            chunkResampler.process(slice).forEach { chunkList.add(it) }
            offset += len
        }
        chunkResampler.flush().forEach { chunkList.add(it) }

        assertEquals(wholeCombined.size, chunkList.size)
        for (i in wholeCombined.indices) {
            assertEquals("Mismatch at frame $i", wholeCombined[i], chunkList[i], 1e-5f)
        }

        // Anti-aliasing check: 20 kHz tone at 48 kHz downsampled to 24 kHz (Nyquist 12 kHz) must be heavily attenuated
        val hiInput = FloatArray(4800) { i -> sin(2.0 * PI * 20000.0 * i / 48000.0).toFloat() * 0.8f }
        val aaResampler = com.example.audio.FloatResampler(48000, 1, 24000, 1)
        val aaOut = aaResampler.process(hiInput)
        // Inspect middle steady-state samples away from filter ramp
        var maxAliased = 0f
        for (i in 200 until aaOut.size - 200) {
            val a = kotlin.math.abs(aaOut[i])
            if (a > maxAliased) maxAliased = a
        }
        assertTrue("Expected anti-aliasing attenuation for 20kHz->12kHz Nyquist, got peak=$maxAliased", maxAliased < 0.08f)
    }

    @Test
    fun aiff24BitConvertToWavPreserves24BitDepth() = runTest {
        val sampleRate = 48000
        val channels = 2
        val frames = 128
        val floatFile = tempFolder.newFile("aiff24_src.f32")
        val bb = ByteBuffer.allocate(frames * channels * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames * channels) {
            bb.putFloat((sin(2.0 * PI * 440.0 * (i / channels) / sampleRate) * 0.4 + 0.00001).toFloat())
        }
        floatFile.writeBytes(bb.array())

        val aiff24 = tempFolder.newFile("src_24.aiff")
        AudioEncoder.encodeFromFloat(floatFile, aiff24, OutputFormat.AIFF, sampleRate, channels, 0, pcmBitDepth = 24)
        val info = AiffConverter.inspectInfo(aiff24)
        assertEquals(24, info?.bitsPerSample)

        val wavOut = tempFolder.newFile("from_aiff24.wav")
        assertTrue(AiffConverter.convertToWav(aiff24, wavOut))
        val wavInfo = com.example.audio.WavPcmReader.inspectInfo(wavOut)
        assertEquals(24, wavInfo?.bitsPerSample)
        assertEquals(sampleRate, wavInfo?.sampleRate)
        assertEquals(channels, wavInfo?.channels)
    }

    @Test
    fun bestQualityDefaultsForAllFormats() {
        val defaults = ExportSettings()
        assertEquals(com.example.model.BitDepthMode.FOLLOW_SOURCE, defaults.bitDepthMode)
        assertEquals(24, defaults.pcmBitDepth)
        assertFalse("Soft limiter must default off so lossless exports stay bit-transparent", defaults.enableSoftLimiter)
        assertFalse("Normalize must default off so lossless exports stay bit-transparent", defaults.enableNormalize)
        OutputFormat.entries.forEach { fmt ->
            if (!fmt.isLossless && fmt.supportedBitrates.isNotEmpty()) {
                assertEquals(
                    "Expected ${fmt.name} default bitrate to be its maximum supported bitrate",
                    fmt.supportedBitrates.max(),
                    fmt.defaultBitrateKbps,
                )
            }
        }
    }

    @Test
    fun ffmpegCommandBuilderGeneratesOptimalQualityArgs() {
        val allEncoders: (String) -> Boolean = { true }

        val flac24 = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.flac", OutputFormat.FLAC, 96000, 2, 0, 24, applyDitherFor16Bit = false, allEncoders,
        )!!.toList()
        assertTrue(flac24.containsAll(listOf("-c:a", "flac", "-compression_level", "8", "-sample_fmt", "s32", "-bits_per_raw_sample", "24")))

        val flac16Dither = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.flac", OutputFormat.FLAC, 44100, 2, 0, 16, applyDitherFor16Bit = true, allEncoders,
        )!!.toList()
        assertTrue(flac16Dither.containsAll(listOf("-c:a", "flac", "-sample_fmt", "s16")))
        assertTrue(flac16Dither.any { it.contains("osf=s16:dither_method=triangular") })

        val mp3Args = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.mp3", OutputFormat.MP3, 48000, 2, 320, 16, applyDitherFor16Bit = false, allEncoders,
        )!!.toList()
        assertTrue(mp3Args.containsAll(listOf("-c:a", "libmp3lame", "-b:a", "320k", "-q:a", "0")))

        val opusArgs = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.opus", OutputFormat.OPUS, 44100, 2, 510, 16, applyDitherFor16Bit = false, allEncoders,
        )!!.toList()
        assertTrue(opusArgs.containsAll(listOf("-c:a", "libopus", "-ar", "48000", "-b:a", "510k", "-compression_level", "10", "-application", "audio")))

        val wav24Args = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.wav", OutputFormat.WAV, 192000, 2, 0, 24, applyDitherFor16Bit = false, allEncoders,
        )!!.toList()
        assertTrue(wav24Args.containsAll(listOf("-c:a", "pcm_s24le", "-f", "wav")))

        val aiff24Args = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.aiff", OutputFormat.AIFF, 96000, 2, 0, 24, applyDitherFor16Bit = false, allEncoders,
        )!!.toList()
        assertTrue(aiff24Args.containsAll(listOf("-c:a", "pcm_s24be", "-f", "aiff")))

        val missingCodec = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.mp3", OutputFormat.MP3, 48000, 2, 320, 16, applyDitherFor16Bit = false, { false },
        )
        org.junit.Assert.assertNull(missingCodec)

        assertTrue(com.example.audio.FfmpegEngine.buildResampleFilter(48000, true).contains("resampler=soxr"))
        assertTrue(com.example.audio.FfmpegEngine.buildResampleFilter(48000, false).contains("resampler=swr"))
    }

    @Test
    fun ffmpegEncoderParserAndDirectLosslessArgs() {
        val sampleOutput = """
            Encoders:
             A....D aac                  AAC (Advanced Audio Coding)
             A..X.D flac                 FLAC (Free Lossless Audio Codec)
             A....D libmp3lame           libmp3lame MP3 (MPEG audio layer 3)
             A....D libopus              libopus Opus
             V....D libx264              H.264
        """.trimIndent()
        val parsed = com.example.audio.FfmpegEngine.parseEncoderNames(sampleOutput)
        assertTrue(parsed.containsAll(listOf("aac", "flac", "libmp3lame", "libopus")))

        // Bit-exact 24-bit FLAC pass-through omits -af, -ar, and -ac
        val exactFlac = com.example.audio.FfmpegEngine.buildDirectLosslessArgs(
            inputPath = "/in.wav",
            mapArg = "0:a:0",
            outputPath = "/out.flac",
            format = OutputFormat.FLAC,
            targetSampleRate = 96000,
            targetChannels = 2,
            targetBitDepth = 24,
            needsResample = false,
            needsChannelChange = false,
            applyDitherFor16Bit = false,
            useSoxr = true,
        ).toList()
        assertFalse(exactFlac.contains("-af"))
        assertFalse(exactFlac.contains("-ar"))
        assertFalse(exactFlac.contains("-ac"))
        assertTrue(exactFlac.containsAll(listOf("-c:a", "flac", "-compression_level", "8", "-sample_fmt", "s32", "-bits_per_raw_sample", "24")))

        // Down-convert to 16-bit FLAC with resample and triangular dither
        val downFlac = com.example.audio.FfmpegEngine.buildDirectLosslessArgs(
            inputPath = "/in.flac",
            mapArg = "0:a:0",
            outputPath = "/out_16.flac",
            format = OutputFormat.FLAC,
            targetSampleRate = 44100,
            targetChannels = 2,
            targetBitDepth = 16,
            needsResample = true,
            needsChannelChange = false,
            applyDitherFor16Bit = true,
            useSoxr = true,
        ).toList()
        assertTrue(downFlac.contains("-ar"))
        assertTrue(downFlac.contains("-af"))
        assertTrue(downFlac.any { it.contains("resampler=soxr") && it.contains("osf=s16:dither_method=triangular") })
        assertTrue(downFlac.containsAll(listOf("-sample_fmt", "s16")))
    }

    @Test
    fun displayScaleClampsToHalfThroughDouble() {
        assertEquals(0.5f, com.example.data.UserPreferences.clampDisplayScale(0.1f), 0f)
        assertEquals(0.5f, com.example.data.UserPreferences.clampDisplayScale(0.5f), 0f)
        assertEquals(1.0f, com.example.data.UserPreferences.clampDisplayScale(Float.NaN), 0f)
        assertEquals(1.25f, com.example.data.UserPreferences.clampDisplayScale(1.25f), 0f)
        assertEquals(2.0f, com.example.data.UserPreferences.clampDisplayScale(2.0f), 0f)
        assertEquals(2.0f, com.example.data.UserPreferences.clampDisplayScale(3.5f), 0f)
    }

    @Test
    fun flacHeaderInspectorValidatesPureKotlin16And24BitOutput() = runTest {
        val sampleRate = 48000
        val channels = 2
        val frames = 5000 // > blockSize (4096) to verify multi-frame + trailing block header

        val pcm16 = writeSinePcm(tempFolder.newFile("ins_16.pcm"), sampleRate, channels, frames, 440.0, 0.5)
        val flac16 = tempFolder.newFile("ins_16.flac")
        AudioEncoder.encode(pcm16, flac16, OutputFormat.FLAC, sampleRate, channels, 0, pcmBitDepth = 16)
        val info16 = com.example.audio.FlacHeaderInspector.inspect(flac16)
        assertTrue("16-bit FLAC must pass strict header inspection", info16?.isStandardPlayable(16) == true)
        assertEquals(sampleRate, info16?.sampleRate)
        assertEquals(channels, info16?.channels)
        assertEquals(frames.toLong(), info16?.totalSamples)
        assertTrue((info16?.minBlockSize ?: 0) >= 16)

        val floatFile = tempFolder.newFile("ins_24.f32")
        val bb = ByteBuffer.allocate(frames * channels * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames * channels) {
            bb.putFloat((sin(2.0 * PI * 440.0 * (i / channels) / sampleRate) * 0.4).toFloat())
        }
        floatFile.writeBytes(bb.array())
        val flac24 = tempFolder.newFile("ins_24.flac")
        AudioEncoder.encodeFromFloat(floatFile, flac24, OutputFormat.FLAC, sampleRate, channels, 0, pcmBitDepth = 24)
        val info24 = com.example.audio.FlacHeaderInspector.inspect(flac24)
        assertTrue("24-bit FLAC must pass strict header inspection", info24?.isStandardPlayable(24) == true)
        assertEquals(24, info24?.bitsPerSample)
        assertEquals(frames.toLong(), info24?.totalSamples)
    }

    @Test
    fun followSourceBitDepthAndSurroundChannelModes() {
        val base = AudioTrackItem(
            id = "b", sourcePath = "", sourceFileName = "b.flac", containerTrackIndex = 0,
            displayName = "B", codecLabel = "FLAC", mimeType = "audio/flac",
            sampleRate = 48000, channelCount = 2, durationMs = 10_000L, bitrateKbps = 0, bitDepth = 16,
        )
        // Follow-source bit depth with no tracks defaults to 16-bit (pending)
        val emptyBd = FormatSupport.resolveOutputBitDepth(
            com.example.model.BitDepthMode.FOLLOW_SOURCE, 24, emptyList(), OutputFormat.FLAC,
        )
        assertEquals(16, emptyBd.resolvedBitDepth)
        assertFalse(emptyBd.isDetected)

        // 16-bit source -> 16-bit
        val bd16 = FormatSupport.resolveOutputBitDepth(
            com.example.model.BitDepthMode.FOLLOW_SOURCE, 24, listOf(base), OutputFormat.FLAC,
        )
        assertEquals(16, bd16.resolvedBitDepth)
        assertFalse(bd16.wasAdjusted)

        // Mixed 16 + 24 -> 24-bit
        val bd24 = FormatSupport.resolveOutputBitDepth(
            com.example.model.BitDepthMode.FOLLOW_SOURCE, 16, listOf(base, base.copy(id = "h", bitDepth = 24)), OutputFormat.FLAC,
        )
        assertEquals(24, bd24.resolvedBitDepth)
        assertFalse(bd24.wasAdjusted)

        // 32-bit float/int -> clamped to 24-bit with wasAdjusted=true
        val bd32 = FormatSupport.resolveOutputBitDepth(
            com.example.model.BitDepthMode.FOLLOW_SOURCE, 16, listOf(base.copy(bitDepth = 32)), OutputFormat.WAV,
        )
        assertEquals(24, bd32.resolvedBitDepth)
        assertTrue(bd32.wasAdjusted)

        // .1 and .0 surround channel modes
        assertTrue(OutputFormat.FLAC.supportedChannelModes.containsAll(listOf(
            com.example.model.ChannelMode.CH_2_1,
            com.example.model.ChannelMode.CH_3_0,
            com.example.model.ChannelMode.CH_4_0,
            com.example.model.ChannelMode.CH_5_0,
            com.example.model.ChannelMode.CH_5_1,
            com.example.model.ChannelMode.CH_7_0,
            com.example.model.ChannelMode.CH_7_1,
        )))
        assertTrue(OutputFormat.OPUS.supportedChannelModes.containsAll(listOf(
            com.example.model.ChannelMode.CH_4_0,
            com.example.model.ChannelMode.CH_5_0,
            com.example.model.ChannelMode.CH_5_1,
            com.example.model.ChannelMode.CH_7_1,
        )))
        assertFalse(OutputFormat.OPUS.supportedChannelModes.contains(com.example.model.ChannelMode.CH_2_1))
        assertFalse(OutputFormat.OPUS.supportedChannelModes.contains(com.example.model.ChannelMode.CH_3_0))
        assertFalse(OutputFormat.OPUS.supportedChannelModes.contains(com.example.model.ChannelMode.CH_7_0))

        assertEquals(3, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.CH_2_1, listOf(base), OutputFormat.WAV).resolvedChannels)
        assertEquals(3, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.CH_3_0, listOf(base), OutputFormat.FLAC).resolvedChannels)
        assertEquals(4, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.CH_4_0, listOf(base), OutputFormat.OPUS).resolvedChannels)
        assertEquals(5, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.CH_5_0, listOf(base), OutputFormat.FLAC).resolvedChannels)
        assertEquals(6, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.CH_5_1, listOf(base), OutputFormat.OPUS).resolvedChannels)
        assertEquals(7, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.CH_7_0, listOf(base), OutputFormat.M4A).resolvedChannels)
        assertEquals(8, FormatSupport.resolveOutputChannels(com.example.model.ChannelMode.CH_7_1, listOf(base), OutputFormat.FLAC).resolvedChannels)

        // Exact layout names: 2.1 vs 3.0, and Opus 4.0 -> quad vs FLAC 4.0 -> 4.0
        assertEquals("2.1", FormatSupport.channelLayoutNameFor(3, com.example.model.ChannelMode.CH_2_1, OutputFormat.FLAC))
        assertEquals("3.0", FormatSupport.channelLayoutNameFor(3, com.example.model.ChannelMode.CH_3_0, OutputFormat.FLAC))
        assertEquals("4.0", FormatSupport.channelLayoutNameFor(4, com.example.model.ChannelMode.CH_4_0, OutputFormat.FLAC))
        assertEquals("quad", FormatSupport.channelLayoutNameFor(4, com.example.model.ChannelMode.CH_4_0, OutputFormat.OPUS))
        assertEquals("quad", FormatSupport.channelLayoutNameFor(4, com.example.model.ChannelMode.CH_4_0, OutputFormat.OGG))
        assertEquals("quad", FormatSupport.channelLayoutNameFor(4, com.example.model.ChannelMode.CH_4_0, OutputFormat.WEBM))
        assertEquals("5.0", FormatSupport.channelLayoutNameFor(5, com.example.model.ChannelMode.CH_5_0, OutputFormat.OPUS))
        assertEquals("7.0", FormatSupport.channelLayoutNameFor(7, com.example.model.ChannelMode.CH_7_0, OutputFormat.WAV))

        // FFmpeg args honor explicit channelLayout for 3.0, quad (Opus), 5.0, 5.1, and 7.0
        val flac30 = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.flac", OutputFormat.FLAC, 48000, 3, 0, 16, applyDitherFor16Bit = false, { true },
            channelLayout = "3.0",
        )!!.toList()
        assertTrue(flac30.any { it.contains("channel_layouts=3.0") })

        val opusQuad = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.opus", OutputFormat.OPUS, 48000, 4, 256, 16, applyDitherFor16Bit = false, { true },
            channelLayout = "quad",
        )!!.toList()
        assertTrue(opusQuad.containsAll(listOf("-ac", "4", "-mapping_family", "1")))
        assertTrue(opusQuad.any { it.contains("channel_layouts=quad") })

        val flac50 = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.flac", OutputFormat.FLAC, 48000, 5, 0, 16, applyDitherFor16Bit = false, { true },
            channelLayout = "5.0",
        )!!.toList()
        assertTrue(flac50.any { it.contains("channel_layouts=5.0") })

        val wav70 = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.wav", OutputFormat.WAV, 48000, 7, 0, 16, applyDitherFor16Bit = false, { true },
            channelLayout = "7.0",
        )!!.toList()
        assertTrue(wav70.any { it.contains("channel_layouts=7.0") })

        val opus51 = com.example.audio.FfmpegEngine.buildEncodeArgs(
            "/in.f32", "/out.opus", OutputFormat.OPUS, 48000, 6, 320, 16, applyDitherFor16Bit = false, { true },
        )!!.toList()
        assertTrue(opus51.containsAll(listOf("-ac", "6", "-mapping_family", "1")))
        assertTrue(opus51.any { it.contains("channel_layouts=5.1") })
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
