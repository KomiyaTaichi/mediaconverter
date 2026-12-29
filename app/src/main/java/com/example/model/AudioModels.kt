package com.example.model

enum class OutputFormat(
    val displayName: String,
    val shortLabel: String,
    val extension: String,
    val mimeType: String,
    val codecMime: String,
    val isLossless: Boolean,
    val hint: String,
    val defaultBitrateKbps: Int,
    val supportedBitrates: List<Int>,
) {
    M4A(
        displayName = "M4A (AAC-LC)",
        shortLabel = "M4A",
        extension = "m4a",
        mimeType = "audio/mp4",
        codecMime = "audio/mp4a-latm",
        isLossless = false,
        hint = "全平台相容性最佳，檔案小音質均衡",
        defaultBitrateKbps = 192,
        supportedBitrates = listOf(64, 96, 128, 192, 256, 320),
    ),
    WAV(
        displayName = "WAV (PCM 16-bit)",
        shortLabel = "WAV",
        extension = "wav",
        mimeType = "audio/wav",
        codecMime = "audio/raw",
        isLossless = true,
        hint = "未壓縮無損格式，適合後期剪輯使用",
        defaultBitrateKbps = 0,
        supportedBitrates = emptyList(),
    ),
    FLAC(
        displayName = "FLAC",
        shortLabel = "FLAC",
        extension = "flac",
        mimeType = "audio/flac",
        codecMime = "audio/flac",
        isLossless = true,
        hint = "無損壓縮，完整保留原始動態細節",
        defaultBitrateKbps = 0,
        supportedBitrates = emptyList(),
    ),
    OPUS(
        displayName = "OPUS",
        shortLabel = "OPUS",
        extension = "opus",
        mimeType = "audio/opus",
        codecMime = "audio/opus",
        isLossless = false,
        hint = "低位元率高解析，語音與串流首選",
        defaultBitrateKbps = 128,
        supportedBitrates = listOf(32, 64, 96, 128, 160, 256),
    ),
    OGG(
        displayName = "OGG (Opus)",
        shortLabel = "OGG",
        extension = "ogg",
        mimeType = "audio/ogg",
        codecMime = "audio/opus",
        isLossless = false,
        hint = "標準 Ogg 容器封裝之 Opus 音訊",
        defaultBitrateKbps = 128,
        supportedBitrates = listOf(32, 64, 96, 128, 160, 256),
    ),
}

enum class MergeMode {
    OVERLAY,
    CONCATENATE,
}

enum class ConversionStage {
    DECODING,
    MIXING,
    ENCODING,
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
    val format: OutputFormat = OutputFormat.M4A,
    val sampleRate: Int = 48000,
    val channels: Int = 2,
    val bitrateKbps: Int = 192,
    val mergeMode: MergeMode = MergeMode.OVERLAY,
    val enableSoftLimiter: Boolean = true,
    val enableNormalize: Boolean = true,
    val outputFileName: String = "媒體轉換_輸出",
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
