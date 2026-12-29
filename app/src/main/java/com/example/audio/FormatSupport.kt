package com.example.audio

import android.media.MediaCodecList
import android.os.Build
import com.example.model.ExportSettings
import com.example.model.OutputFormat
import java.util.Locale

object FormatSupport {

    fun isFormatSupported(format: OutputFormat): Boolean {
        return when (format) {
            OutputFormat.WAV -> true
            OutputFormat.FLAC -> true // Uses MediaCodec FLAC if present, else pure-Kotlin lossless FLAC writer
            OutputFormat.M4A -> hasEncoderForMime("audio/mp4a-latm")
            OutputFormat.OPUS, OutputFormat.OGG -> {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasEncoderForMime("audio/opus")
            }
        }
    }

    fun hasEncoderForMime(mime: String): Boolean {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return list.codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    }

    fun supportedSampleRatesFor(format: OutputFormat): List<Int> {
        return when (format) {
            OutputFormat.OPUS, OutputFormat.OGG -> listOf(16000, 24000, 48000)
            else -> listOf(16000, 24000, 44100, 48000)
        }
    }

    fun coerceSampleRate(format: OutputFormat, requested: Int): Int {
        val supported = supportedSampleRatesFor(format)
        if (requested in supported) return requested
        return when (format) {
            OutputFormat.OPUS, OutputFormat.OGG -> 48000
            else -> 48000
        }
    }

    fun estimateOutputBytes(settings: ExportSettings, durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val seconds = durationMs / 1000.0
        return when (settings.format) {
            OutputFormat.WAV -> {
                44L + (seconds * settings.sampleRate * settings.channels * 2).toLong()
            }
            OutputFormat.FLAC -> {
                // Approximate typical lossless compression ratio ~60% of raw PCM
                (seconds * settings.sampleRate * settings.channels * 2 * 0.62).toLong()
            }
            OutputFormat.M4A, OutputFormat.OPUS, OutputFormat.OGG -> {
                val bps = settings.bitrateKbps * 1000.0
                (seconds * bps / 8.0 * 1.04).toLong()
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
            lower.contains("flac") -> "FLAC"
            lower.contains("mpeg") || lower.contains("mp3") -> "MP3"
            lower.contains("raw") || lower.contains("pcm") -> "PCM"
            lower.contains("amr") -> "AMR"
            lower.contains("ac3") -> "AC3"
            lower.contains("eac3") -> "E-AC3"
            else -> lower.substringAfter('/').uppercase(Locale.US).take(6)
        }
    }
}
