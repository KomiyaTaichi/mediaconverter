package com.example.audio

import android.media.MediaCodecList
import android.os.Build
import com.example.model.AudioTrackItem
import com.example.model.ChannelMode
import com.example.model.ExportSettings
import com.example.model.OutputFormat
import com.example.model.SampleRateMode
import java.util.Locale

object FormatSupport {

    fun isFormatSupported(format: OutputFormat): Boolean {
        return when (format) {
            OutputFormat.MP3, OutputFormat.AU -> true // Native libmp3lame / pure-Java LAME & G.711 mu-law AU
            OutputFormat.WAV, OutputFormat.AIFF -> true
            OutputFormat.FLAC -> true // Native FFmpeg FLAC (16/24-bit compressed) with Kotlin fallback
            OutputFormat.M4A, OutputFormat.MP4, OutputFormat.AAC, OutputFormat.THREE_GP ->
                FfmpegEngine.hasEncoder("aac") || hasEncoderForMime("audio/mp4a-latm")
            OutputFormat.OPUS, OutputFormat.OGG, OutputFormat.WEBM -> {
                FfmpegEngine.hasEncoder("libopus") ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasEncoderForMime("audio/opus"))
            }
            OutputFormat.AMR_WB -> FfmpegEngine.hasEncoder("libvo_amrwbenc") || hasEncoderForMime("audio/amr-wb")
            OutputFormat.AMR_NB -> FfmpegEngine.hasEncoder("libopencore_amrnb") || hasEncoderForMime("audio/3gpp")
        }
    }

    fun hasEncoderForMime(mime: String): Boolean {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    fun supportedSampleRatesFor(format: OutputFormat): List<Int> {
        return when (format) {
            OutputFormat.AMR_NB -> listOf(8000)
            OutputFormat.AMR_WB -> listOf(16000)
            OutputFormat.MP3 -> listOf(16000, 22050, 24000, 32000, 44100, 48000)
            OutputFormat.AU -> listOf(8000, 16000, 22050, 24000, 32000, 44100, 48000)
            OutputFormat.OPUS, OutputFormat.OGG, OutputFormat.WEBM -> listOf(16000, 24000, 48000)
            OutputFormat.THREE_GP -> listOf(16000, 24000, 44100, 48000)
            OutputFormat.M4A, OutputFormat.MP4, OutputFormat.AAC ->
                listOf(16000, 24000, 44100, 48000, 88200, 96000)
            OutputFormat.WAV, OutputFormat.FLAC, OutputFormat.AIFF ->
                listOf(8000, 16000, 24000, 44100, 48000, 88200, 96000, 176400, 192000)
        }
    }

    fun coerceSampleRate(format: OutputFormat, requested: Int): Int {
        val supported = supportedSampleRatesFor(format)
        if (requested in supported) return requested
        return when (format) {
            OutputFormat.AMR_NB -> 8000
            OutputFormat.AMR_WB -> 16000
            else -> supported.last()
        }
    }

    data class ChannelResolution(
        val resolvedChannels: Int,
        val sourceMaxChannels: Int,
        val wasClamped: Boolean,
        val isDetected: Boolean,
    )

    fun resolveOutputChannels(
        channelMode: ChannelMode,
        activeTracks: List<AudioTrackItem>,
        format: OutputFormat = OutputFormat.M4A,
    ): ChannelResolution {
        val maxSupported = format.maxChannels.coerceIn(1, 8)
        val sourceMax = activeTracks.maxOfOrNull { it.channelCount.coerceAtLeast(1) } ?: 0
        return when (channelMode) {
            ChannelMode.MONO -> ChannelResolution(
                resolvedChannels = 1,
                sourceMaxChannels = sourceMax,
                wasClamped = false,
                isDetected = true,
            )
            ChannelMode.STEREO -> ChannelResolution(
                resolvedChannels = minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = maxSupported < 2,
                isDetected = true,
            )
            ChannelMode.CH_2_1 -> ChannelResolution(
                resolvedChannels = if (ChannelMode.CH_2_1 in format.supportedChannelModes) 3 else minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = ChannelMode.CH_2_1 !in format.supportedChannelModes,
                isDetected = true,
            )
            ChannelMode.CH_3_0 -> ChannelResolution(
                resolvedChannels = if (ChannelMode.CH_3_0 in format.supportedChannelModes) 3 else minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = ChannelMode.CH_3_0 !in format.supportedChannelModes,
                isDetected = true,
            )
            ChannelMode.CH_4_0 -> ChannelResolution(
                resolvedChannels = if (ChannelMode.CH_4_0 in format.supportedChannelModes) 4 else minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = ChannelMode.CH_4_0 !in format.supportedChannelModes,
                isDetected = true,
            )
            ChannelMode.CH_5_0 -> ChannelResolution(
                resolvedChannels = if (ChannelMode.CH_5_0 in format.supportedChannelModes) 5 else minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = ChannelMode.CH_5_0 !in format.supportedChannelModes,
                isDetected = true,
            )
            ChannelMode.CH_5_1 -> ChannelResolution(
                resolvedChannels = if (ChannelMode.CH_5_1 in format.supportedChannelModes) 6 else minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = ChannelMode.CH_5_1 !in format.supportedChannelModes,
                isDetected = true,
            )
            ChannelMode.CH_7_0 -> ChannelResolution(
                resolvedChannels = if (ChannelMode.CH_7_0 in format.supportedChannelModes) 7 else minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = ChannelMode.CH_7_0 !in format.supportedChannelModes,
                isDetected = true,
            )
            ChannelMode.CH_7_1 -> ChannelResolution(
                resolvedChannels = if (ChannelMode.CH_7_1 in format.supportedChannelModes) 8 else minOf(2, maxSupported),
                sourceMaxChannels = sourceMax,
                wasClamped = ChannelMode.CH_7_1 !in format.supportedChannelModes,
                isDetected = true,
            )
            ChannelMode.FOLLOW_SOURCE -> {
                if (activeTracks.isEmpty()) {
                    ChannelResolution(
                        resolvedChannels = minOf(2, maxSupported),
                        sourceMaxChannels = 0,
                        wasClamped = false,
                        isDetected = false,
                    )
                } else {
                    val resolved = sourceMax.coerceIn(1, maxSupported)
                    ChannelResolution(
                        resolvedChannels = resolved,
                        sourceMaxChannels = sourceMax,
                        wasClamped = sourceMax > maxSupported,
                        isDetected = true,
                    )
                }
            }
        }
    }

    fun channelLayoutNameFor(
        channels: Int,
        mode: ChannelMode = ChannelMode.FOLLOW_SOURCE,
        format: OutputFormat? = null,
    ): String? {
        val isOpusFamily = format == OutputFormat.OPUS || format == OutputFormat.OGG || format == OutputFormat.WEBM
        return when (mode) {
            ChannelMode.CH_2_1 -> "2.1"
            ChannelMode.CH_3_0 -> "3.0"
            ChannelMode.CH_4_0 -> if (isOpusFamily) "quad" else "4.0"
            ChannelMode.CH_5_0 -> "5.0"
            ChannelMode.CH_5_1 -> "5.1"
            ChannelMode.CH_7_0 -> "7.0"
            ChannelMode.CH_7_1 -> "7.1"
            else -> when (channels) {
                1 -> "mono"
                2 -> "stereo"
                3 -> "2.1"
                4 -> if (isOpusFamily) "quad" else "4.0"
                5 -> "5.0"
                6 -> "5.1"
                7 -> "7.0"
                8 -> "7.1"
                else -> null
            }
        }
    }

    data class BitDepthResolution(
        val resolvedBitDepth: Int,
        val sourceMaxBitDepth: Int,
        val wasAdjusted: Boolean,
        val isDetected: Boolean,
    )

    fun resolveOutputBitDepth(
        bitDepthMode: com.example.model.BitDepthMode,
        requestedBitDepth: Int,
        activeTracks: List<AudioTrackItem>,
        format: OutputFormat,
    ): BitDepthResolution {
        val supported = format.supportedBitDepths
        if (supported.isEmpty()) {
            val safe = if (requestedBitDepth == 24) 24 else 16
            return BitDepthResolution(safe, 0, false, false)
        }
        val minSup = supported.min()
        val maxSup = supported.max()
        val sourceMax = activeTracks.maxOfOrNull { it.bitDepth.coerceAtLeast(0) } ?: 0
        return when (bitDepthMode) {
            com.example.model.BitDepthMode.FIXED -> {
                val safe = if (requestedBitDepth in supported) requestedBitDepth else maxSup
                BitDepthResolution(
                    resolvedBitDepth = safe,
                    sourceMaxBitDepth = sourceMax,
                    wasAdjusted = safe != requestedBitDepth,
                    isDetected = true,
                )
            }
            com.example.model.BitDepthMode.FOLLOW_SOURCE -> {
                if (activeTracks.isEmpty() || sourceMax <= 0) {
                    BitDepthResolution(
                        resolvedBitDepth = minSup,
                        sourceMaxBitDepth = 0,
                        wasAdjusted = false,
                        isDetected = false,
                    )
                } else {
                    val resolved = when {
                        sourceMax in supported -> sourceMax
                        sourceMax > maxSup -> maxSup
                        else -> supported.firstOrNull { it >= sourceMax } ?: minSup
                    }
                    BitDepthResolution(
                        resolvedBitDepth = resolved,
                        sourceMaxBitDepth = sourceMax,
                        wasAdjusted = sourceMax > maxSup,
                        isDetected = true,
                    )
                }
            }
        }
    }

    data class SampleRateResolution(
        val resolvedSampleRate: Int,
        val sourceMaxSampleRate: Int,
        val wasAdjusted: Boolean,
        val isDetected: Boolean,
    )

    fun resolveOutputSampleRate(
        sampleRateMode: SampleRateMode,
        requestedSampleRate: Int,
        activeTracks: List<AudioTrackItem>,
        format: OutputFormat,
    ): SampleRateResolution {
        val supported = supportedSampleRatesFor(format)
        val sourceMax = activeTracks.maxOfOrNull { it.sampleRate.coerceAtLeast(8000) } ?: 0
        return when (sampleRateMode) {
            SampleRateMode.FIXED -> {
                val coerced = coerceSampleRate(format, requestedSampleRate)
                SampleRateResolution(
                    resolvedSampleRate = coerced,
                    sourceMaxSampleRate = sourceMax,
                    wasAdjusted = coerced != requestedSampleRate,
                    isDetected = true,
                )
            }
            SampleRateMode.FOLLOW_SOURCE -> {
                if (activeTracks.isEmpty() || sourceMax <= 0) {
                    val fallback = if (48000 in supported) 48000 else supported.last()
                    SampleRateResolution(
                        resolvedSampleRate = fallback,
                        sourceMaxSampleRate = 0,
                        wasAdjusted = false,
                        isDetected = false,
                    )
                } else {
                    val resolved = when {
                        sourceMax in supported -> sourceMax
                        else -> supported.firstOrNull { it > sourceMax } ?: supported.last()
                    }
                    SampleRateResolution(
                        resolvedSampleRate = resolved,
                        sourceMaxSampleRate = sourceMax,
                        wasAdjusted = resolved != sourceMax,
                        isDetected = true,
                    )
                }
            }
        }
    }

    fun losslessBitrateKbps(sampleRate: Int, channels: Int, bitDepth: Int): Int {
        val safeDepth = if (bitDepth == 24) 24 else 16
        return ((sampleRate.toLong() * channels.coerceIn(1, 8) * safeDepth) / 1000L).toInt()
    }

    fun estimateOutputBytes(
        settings: ExportSettings,
        durationMs: Long,
        resolvedChannels: Int = 2,
        resolvedSampleRate: Int = settings.sampleRate,
        resolvedBitDepth: Int = settings.pcmBitDepth,
    ): Long {
        val format = settings.format ?: return 0L
        if (durationMs <= 0L) return 0L
        val seconds = durationMs / 1000.0
        val ch = resolvedChannels.coerceIn(1, format.maxChannels.coerceIn(1, 8))
        val sr = coerceSampleRate(format, resolvedSampleRate)
        val bytesPerSample = if (resolvedBitDepth == 24) 3 else 2
        return when (format) {
            OutputFormat.WAV -> {
                44L + (seconds * sr * ch * bytesPerSample).toLong()
            }
            OutputFormat.AIFF -> {
                54L + (seconds * sr * ch * bytesPerSample).toLong()
            }
            OutputFormat.FLAC -> {
                // Approximate typical lossless compression ratio ~62% of raw PCM
                (seconds * sr * ch * bytesPerSample * 0.62).toLong()
            }
            OutputFormat.AU -> {
                // Sun .snd header (24 bytes) + 1 byte per sample per channel (8-bit G.711 mu-law)
                24L + (seconds * sr * ch).toLong()
            }
            OutputFormat.MP3,
            OutputFormat.M4A,
            OutputFormat.MP4,
            OutputFormat.AAC,
            OutputFormat.OPUS,
            OutputFormat.OGG,
            OutputFormat.WEBM,
            OutputFormat.THREE_GP,
            OutputFormat.AMR_WB,
            OutputFormat.AMR_NB,
            -> {
                val effectiveKbps = if (format == OutputFormat.MP3 && sr < 32000) {
                    settings.bitrateKbps.coerceAtMost(160)
                } else {
                    settings.bitrateKbps
                }
                val bps = effectiveKbps * 1000.0
                (seconds * bps / 8.0 * 1.05).toLong()
            }
        }
    }

    fun formatDuration(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val totalSeconds = clamped / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSampleRate(hz: Int): String {
        return if (hz % 1000 == 0) {
            "${hz / 1000} kHz"
        } else {
            String.format(Locale.US, "%.1f kHz", hz / 1000.0)
        }
    }

    fun sanitizeFileName(raw: String, fallback: String = "媒體轉換_輸出"): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim('.')
            .trim()
        return if (cleaned.isEmpty()) fallback else cleaned.take(80)
    }

    fun codecLabelFromMime(mime: String): String {
        val lower = mime.lowercase(Locale.US)
        return when {
            lower.contains("opus") -> "OPUS"
            lower.contains("vorbis") -> "VORBIS"
            lower.contains("mp4a") || lower.contains("aac") -> "AAC"
            lower.contains("alac") -> "ALAC"
            lower.contains("flac") -> "FLAC"
            lower.contains("mpeg") || lower.contains("mp3") -> "MP3"
            lower.contains("mp2") -> "MP2"
            lower.contains("aiff") -> "AIFF"
            lower.contains("wma") -> "WMA"
            lower.contains("ape") -> "APE"
            lower.contains("amr-wb") -> "AMR-WB"
            lower.contains("3gpp") || lower.contains("amr") -> "AMR-NB"
            lower.contains("g711-mlaw") || lower.contains("ulaw") -> "u-Law"
            lower.contains("g711-alaw") || lower.contains("alaw") -> "A-Law"
            lower.contains("eac3") -> "E-AC3"
            lower.contains("ac3") -> "AC3"
            lower.contains("dts") -> "DTS"
            lower.contains("raw") || lower.contains("pcm") -> "PCM"
            else -> lower.substringAfter('/').uppercase(Locale.US).take(6)
        }
    }
}
