package com.example.model

enum class OutputFormat(
    val displayName: String,
    val shortLabel: String,
    val extension: String,
    val mimeType: String,
    val codecMime: String,
    val isLossless: Boolean,
    val defaultBitrateKbps: Int,
    val supportedBitrates: List<Int>,
    val maxChannels: Int = 2,
    val supportedBitDepths: List<Int> = emptyList(),
) {
    M4A(
        displayName = "M4A (AAC-LC)",
        shortLabel = "M4A",
        extension = "m4a",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        isLossless = false,
        defaultBitrateKbps = 192,
        supportedBitrates = listOf(64, 96, 128, 192, 256, 320, 384, 512),
    ),
    AAC(
        displayName = "AAC (ADTS)",
        shortLabel = "AAC",
        extension = "aac",
        mimeType = "audio/aac",
        codecMime = "audio/mp4a-latm",
        isLossless = false,
        defaultBitrateKbps = 160,
        supportedBitrates = listOf(64, 96, 128, 160, 192, 256, 320, 384, 512),
    ),
    WAV(
        displayName = "WAV (PCM)",
        shortLabel = "WAV",
        extension = "wav",
        mimeType = "audio/wav",
        codecMime = "audio/raw",
        isLossless = true,
        defaultBitrateKbps = 0,
        supportedBitrates = emptyList(),
        supportedBitDepths = listOf(16, 24),
    ),
    FLAC(
        displayName = "FLAC",
        shortLabel = "FLAC",
        extension = "flac",
        mimeType = "audio/flac",
        codecMime = "audio/flac",
        isLossless = true,
        defaultBitrateKbps = 0,
        supportedBitrates = emptyList(),
        supportedBitDepths = listOf(16, 24),
    ),
    AIFF(
        displayName = "AIFF (PCM)",
        shortLabel = "AIFF",
        extension = "aiff",
        mimeType = "audio/aiff",
        codecMime = "audio/raw",
        isLossless = true,
        defaultBitrateKbps = 0,
        supportedBitrates = emptyList(),
        supportedBitDepths = listOf(16, 24),
    ),
    OPUS(
        displayName = "OPUS",
        shortLabel = "OPUS",
        extension = "opus",
        mimeType = "audio/opus",
        codecMime = "audio/opus",
        isLossless = false,
        defaultBitrateKbps = 128,
        supportedBitrates = listOf(32, 64, 96, 128, 160, 256, 320, 510),
    ),
    OGG(
        displayName = "OGG (Opus)",
        shortLabel = "OGG",
        extension = "ogg",
        mimeType = "audio/ogg",
        codecMime = "audio/opus",
        isLossless = false,
        defaultBitrateKbps = 128,
        supportedBitrates = listOf(32, 64, 96, 128, 160, 256, 320, 510),
    ),
    WEBM(
        displayName = "WebM (Opus)",
        shortLabel = "WEBM",
        extension = "webm",
        mimeType = "audio/webm",
        codecMime = "audio/opus",
        isLossless = false,
        defaultBitrateKbps = 128,
        supportedBitrates = listOf(32, 64, 96, 128, 160, 256, 320, 510),
    ),
    THREE_GP(
        displayName = "3GP (AAC)",
        shortLabel = "3GP",
        extension = "3gp",
        mimeType = "audio/3gpp",
        codecMime = "audio/mp4a-latm",
        isLossless = false,
        defaultBitrateKbps = 96,
        supportedBitrates = listOf(64, 96, 128, 160, 192),
    ),
    AMR_WB(
        displayName = "AMR-WB (16 kHz)",
        shortLabel = "AWB",
        extension = "awb",
        mimeType = "audio/amr-wb",
        codecMime = "audio/amr-wb",
        isLossless = false,
        defaultBitrateKbps = 24,
        supportedBitrates = listOf(12, 16, 20, 24),
        maxChannels = 1,
    ),
    AMR_NB(
        displayName = "AMR-NB (8 kHz)",
        shortLabel = "AMR",
        extension = "amr",
        mimeType = "audio/amr",
        codecMime = "audio/3gpp",
        isLossless = false,
        defaultBitrateKbps = 12,
        supportedBitrates = listOf(5, 7, 8, 10, 12),
        maxChannels = 1,
    ),
}

enum class MergeMode {
    OVERLAY,
    CONCATENATE,
}

enum class ChannelMode {
    FOLLOW_SOURCE,
    STEREO,
    MONO,
}

enum class SampleRateMode {
    FOLLOW_SOURCE,
    FIXED,
}

enum class ConversionStage {
    DECODING,
    MIXING,
    ENCODING,
}

enum class ConversionStatus {
    IN_PROGRESS,
    COMPLETED,
    FAILED,
}

data class AudioTrackItem(
    val id: String,
    val sourcePath: String,
    val sourceFileName: String,
    val containerTrackIndex: Int,
    val isDemuxedOgg: Boolean = false,
    val displayName: String,
    val codecLabel: String,
    val mimeType: String,
    val sampleRate: Int,
    val channelCount: Int,
    val durationMs: Long,
    val bitrateKbps: Int,
    val language: String? = null,
    val isSelected: Boolean = true,
    val gain: Float = 1.0f,
    val pan: Float = 0.0f,
    val offsetMs: Long = 0L,
    val isMuted: Boolean = false,
    val isSolo: Boolean = false,
    val accentIndex: Int = 0,
    val waveformPeaks: List<Float> = emptyList(),
    val isLoadingWaveform: Boolean = false,
)

data class ExportSettings(
    val format: OutputFormat? = null,
    val sampleRateMode: SampleRateMode = SampleRateMode.FOLLOW_SOURCE,
    val sampleRate: Int = 48000,
    val channelMode: ChannelMode = ChannelMode.FOLLOW_SOURCE,
    val bitrateKbps: Int = 192,
    val pcmBitDepth: Int = 16,
    val mergeMode: MergeMode = MergeMode.OVERLAY,
    val enableSoftLimiter: Boolean = true,
    val enableNormalize: Boolean = true,
    val outputFileName: String = "",
)

data class ConversionProgress(
    val stage: ConversionStage = ConversionStage.DECODING,
    val progress: Float = 0f,
    val statusDetail: String = "",
)

data class PlaybackState(
    val activeId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val label: String = "",
    val isHistoryFile: Boolean = false,
)
