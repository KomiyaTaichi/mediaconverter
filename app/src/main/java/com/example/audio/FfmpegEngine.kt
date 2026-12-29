package com.example.audio

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.Level
import com.arthenica.ffmpegkit.ReturnCode
import com.example.model.AudioTrackItem
import com.example.model.OutputFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Native FFmpeg engine powered by `ffmpeg-kit-main-full-16kb` (libavcodec / libavformat /
 * libswresample / libmp3lame / libopus / libvorbis / native FLAC / ALAC / AAC).
 *
 * Gracefully reports [isAvailable] = false on environments without Android native `.so` libraries
 * (such as pure JVM unit tests) so callers can cleanly fall back to the Kotlin/MediaCodec pipeline.
 */
object FfmpegEngine {

    private val configured = AtomicBoolean(false)

    private val builtinEncoders = setOf(
        "flac", "aac", "pcm_s16le", "pcm_s24le", "pcm_s16be", "pcm_s24be", "pcm_mulaw",
    )

    @Volatile
    private var availabilityChecked = false

    @Volatile
    private var availableCache = false

    @Volatile
    private var capabilitiesChecked = false

    @Volatile
    private var availableEncoders: Set<String> = emptySet()

    @Volatile
    private var hasSoxrResampler: Boolean = false

    fun isAvailable(): Boolean {
        if (availabilityChecked) return availableCache
        synchronized(this) {
            if (availabilityChecked) return availableCache
            availableCache = runCatching {
                // Keep warnings visible (INFO is temporarily enabled when probing capabilities)
                FFmpegKitConfig.setLogLevel(Level.AV_LOG_WARNING)
                configured.set(true)
                true
            }.getOrDefault(false)
            availabilityChecked = true
            return availableCache
        }
    }

    private fun readSessionText(session: FFmpegSession): String {
        val allLogs = runCatching { session.allLogsAsString }.getOrNull()
        if (!allLogs.isNullOrBlank()) return allLogs
        val joined = runCatching {
            session.logs?.joinToString("\n") { it.message.orEmpty() }
        }.getOrNull()
        if (!joined.isNullOrBlank()) return joined
        return runCatching { session.output }.getOrNull().orEmpty()
    }

    internal fun parseEncoderNames(rawOutput: String): Set<String> {
        val regex = Regex("""^\s*[AVS][F.][S.][X.][B.][D.]\s+([a-zA-Z0-9_]+)\s+""", RegexOption.MULTILINE)
        return regex.findAll(rawOutput).map { it.groupValues[1] }.toSet()
    }

    private fun ensureCapabilities() {
        if (capabilitiesChecked || !isAvailable()) return
        synchronized(this) {
            if (capabilitiesChecked) return
            val prevLevel = runCatching { FFmpegKitConfig.getLogLevel() }.getOrDefault(Level.AV_LOG_WARNING)
            try {
                // CRITICAL: FFmpeg prints -encoders and -buildconf at AV_LOG_INFO!
                FFmpegKitConfig.setLogLevel(Level.AV_LOG_INFO)
                runCatching {
                    val encSession = FFmpegKit.executeWithArguments(arrayOf("-hide_banner", "-encoders"))
                    val encText = readSessionText(encSession)
                    val parsed = parseEncoderNames(encText)
                    if (parsed.isNotEmpty()) {
                        availableEncoders = parsed
                        capabilitiesChecked = true
                    }
                }
                runCatching {
                    val cfgSession = FFmpegKit.executeWithArguments(arrayOf("-hide_banner", "-buildconf"))
                    val cfgText = readSessionText(cfgSession)
                    hasSoxrResampler = cfgText.contains("enable-libsoxr")
                }
            } finally {
                runCatching { FFmpegKitConfig.setLogLevel(prevLevel) }
            }
        }
    }

    fun hasEncoder(encoderName: String): Boolean {
        if (!isAvailable()) return false
        ensureCapabilities()
        if (availableEncoders.isEmpty()) {
            // If capability probe output could not be parsed, still allow FFmpeg's guaranteed built-ins
            return encoderName in builtinEncoders
        }
        return encoderName in availableEncoders || encoderName in builtinEncoders
    }

    fun hasSoxr(): Boolean {
        if (!isAvailable()) return false
        ensureCapabilities()
        return hasSoxrResampler
    }

    fun cancel(sessionId: Long?) {
        if (sessionId == null || !isAvailable()) return
        runCatching { FFmpegKit.cancel(sessionId) }
    }

    /**
     * Resolves the FFmpeg stream specifier for [track], or `null` if we cannot safely match a
     * multi-track container index and should let the caller fall back to MediaExtractor.
     */
    private fun resolveAudioMapArg(track: AudioTrackItem): String? {
        if (track.isDemuxedOgg) return "0:a:0"
        return runCatching {
            val info = FFprobeKit.getMediaInformation(track.sourcePath).mediaInformation
                ?: return@runCatching if (track.containerTrackIndex == 0) "0:a:0" else null
            val streams = info.streams ?: return@runCatching if (track.containerTrackIndex == 0) "0:a:0" else null
            val audioStreams = streams.filter { it.type.equals("audio", ignoreCase = true) }
            if (audioStreams.isEmpty()) return@runCatching null
            if (audioStreams.size == 1) return@runCatching "0:${audioStreams.first().index}"
            val exact = audioStreams.firstOrNull { it.index.toInt() == track.containerTrackIndex }
            if (exact != null) return@runCatching "0:${exact.index}"
            if (track.containerTrackIndex in audioStreams.indices) {
                return@runCatching "0:${audioStreams[track.containerTrackIndex].index}"
            }
            null
        }.getOrNull()
    }

    /**
     * Probes source bit depth (returns 16, 24, or 32) using FFprobe when available.
     */
    fun probeSourceBitDepth(path: String): Int {
        if (!isAvailable()) return 16
        return runCatching {
            val info = FFprobeKit.getMediaInformation(path).mediaInformation ?: return@runCatching 16
            val audioStream = info.streams?.firstOrNull { it.type.equals("audio", ignoreCase = true) }
                ?: return@runCatching 16
            val props = audioStream.allProperties ?: return@runCatching 16
            val rawBits = props.optInt("bits_per_raw_sample", 0)
            val sampleBits = props.optInt("bits_per_sample", 0)
            val sampleFmt = audioStream.sampleFormat.orEmpty().lowercase()
            when {
                rawBits >= 24 || sampleBits >= 24 -> rawBits.coerceAtLeast(sampleBits).coerceAtMost(32)
                sampleFmt.contains("flt") || sampleFmt.contains("dbl") || sampleFmt.contains("s32") -> 32
                sampleFmt.contains("s24") -> 24
                else -> 16
            }
        }.getOrDefault(16)
    }

    /**
     * Probes audio streams via FFprobe as a fallback when Android's MediaExtractor cannot parse
     * a container/codec (e.g., APE, WMA, WavPack, DSF, DTS, AC3, TrueHD).
     */
    fun probeAudioTracks(
        filePath: String,
        fileName: String,
        startAccentIndex: Int,
    ): List<AudioTrackItem> {
        if (!isAvailable()) return emptyList()
        return runCatching {
            val info = FFprobeKit.getMediaInformation(filePath).mediaInformation ?: return@runCatching emptyList()
            val streams = info.streams ?: return@runCatching emptyList()
            val audioStreams = streams.filter { it.type.equals("audio", ignoreCase = true) }
            if (audioStreams.isEmpty()) return@runCatching emptyList()
            val baseName = fileName.substringBeforeLast('.')
            val containerDurationMs = ((info.duration?.toDoubleOrNull() ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
            val fileBytes = File(filePath).length()

            audioStreams.mapIndexed { idx, stream ->
                val sampleRate = stream.sampleRate?.toIntOrNull()?.takeIf { it > 0 } ?: 48000
                val channels = (stream.allProperties?.optInt("channels", 2) ?: 2).coerceIn(1, 16)
                val streamDurMs = ((stream.allProperties?.optString("duration")?.toDoubleOrNull() ?: 0.0) * 1000.0)
                    .toLong()
                    .takeIf { it > 0L } ?: containerDurationMs
                val codecName = stream.codec.orEmpty().uppercase().ifBlank { "AUDIO" }
                val bitrateBps = stream.bitrate?.toLongOrNull() ?: 0L
                val bitrateKbps = when {
                    bitrateBps > 0L -> (bitrateBps / 1000L).toInt()
                    streamDurMs > 0L && audioStreams.size == 1 -> ((fileBytes * 8L) / streamDurMs).toInt()
                    else -> 0
                }
                val tags = stream.allProperties?.optJSONObject("tags")
                val lang = tags?.optString("language")?.takeIf { it.isNotBlank() && it != "und" }
                val title = tags?.optString("title")?.takeIf { it.isNotBlank() }
                val label = title ?: if (audioStreams.size == 1) baseName else "$baseName · #${idx + 1}"
                val finalLabel = if (!lang.isNullOrBlank() && !label.contains(lang, ignoreCase = true)) {
                    "$label ($lang)"
                } else {
                    label
                }
                val props = stream.allProperties
                val rawBits = props?.optInt("bits_per_raw_sample", 0) ?: 0
                val sampleBits = props?.optInt("bits_per_sample", 0) ?: 0
                val sampleFmt = stream.sampleFormat.orEmpty().lowercase()
                val detectedBitDepth = when {
                    rawBits >= 24 || sampleBits >= 24 -> rawBits.coerceAtLeast(sampleBits).coerceAtMost(32)
                    sampleFmt.contains("flt") || sampleFmt.contains("dbl") || sampleFmt.contains("s32") -> 32
                    sampleFmt.contains("s24") -> 24
                    else -> 16
                }
                AudioTrackItem(
                    id = java.util.UUID.randomUUID().toString(),
                    sourcePath = filePath,
                    sourceFileName = fileName,
                    containerTrackIndex = stream.index.toInt(),
                    isDemuxedOgg = false,
                    displayName = finalLabel,
                    codecLabel = codecName,
                    mimeType = "audio/${codecName.lowercase()}",
                    sampleRate = sampleRate,
                    channelCount = channels,
                    durationMs = streamDurMs,
                    bitrateKbps = bitrateKbps,
                    bitDepth = detectedBitDepth,
                    language = lang,
                    accentIndex = startAccentIndex + idx,
                    isLoadingWaveform = true,
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Decodes any FFmpeg-supported audio/video track into interleaved 32-bit IEEE float LE PCM
     * at [targetSampleRate] and [targetChannels], using `libsoxr` (if compiled in) or FFmpeg's
     * high-precision Kaiser-windowed `swr` resampler.
     *
     * Returns `null` if FFmpeg cannot safely decode this track (so caller falls back cleanly).
     */
    suspend fun decodeTrackToFloatPcm(
        track: AudioTrackItem,
        outputFloatFile: File,
        targetSampleRate: Int,
        targetChannels: Int,
        onProgress: (Float) -> Unit = {},
    ): AudioDecoder.DecodedInfo? {
        if (!isAvailable()) return null
        val srcFile = File(track.sourcePath)
        if (!srcFile.exists() || srcFile.length() == 0L) return null

        val mapArg = resolveAudioMapArg(track) ?: return null
        outputFloatFile.parentFile?.mkdirs()
        if (outputFloatFile.exists()) outputFloatFile.delete()

        val sourceBitDepth = probeSourceBitDepth(track.sourcePath)
        val durationMs = track.durationMs.coerceAtLeast(1L)
        val needsResample = track.sampleRate > 0 && track.sampleRate != targetSampleRate
        val needsChannelChange = track.channelCount > 0 && track.channelCount != targetChannels

        val argList = mutableListOf(
            "-y",
            "-hide_banner",
            "-nostdin",
            "-loglevel", "error",
            "-i", track.sourcePath,
            "-map", mapArg,
            "-vn", "-sn", "-dn",
        )
        val filterParts = mutableListOf<String>()
        if (needsResample) {
            filterParts += buildResampleFilter(targetSampleRate, useSoxr = hasSoxr())
        }
        if (needsChannelChange && targetChannels > 2) {
            FormatSupport.channelLayoutNameFor(targetChannels)?.let { layout ->
                filterParts += "aformat=channel_layouts=$layout"
            }
        }
        if (filterParts.isNotEmpty()) {
            argList += listOf("-af", filterParts.joinToString(","))
        }
        if (needsResample) {
            argList += listOf("-ar", targetSampleRate.toString())
        }
        if (needsChannelChange) {
            argList += listOf("-ac", targetChannels.toString())
        }
        argList += listOf(
            "-c:a", "pcm_f32le",
            "-f", "f32le",
            outputFloatFile.absolutePath,
        )
        val args = argList.toTypedArray()

        val ok = executeAsync(args, durationMs, onProgress)
        if (!ok || !outputFloatFile.exists() || outputFloatFile.length() == 0L) {
            outputFloatFile.delete()
            return null
        }

        val bytesPerFrame = targetChannels * 4L
        val frameCount = outputFloatFile.length() / bytesPerFrame
        onProgress(1f)
        return AudioDecoder.DecodedInfo(
            pcmFile = outputFloatFile,
            frameCount = frameCount,
            sampleRate = targetSampleRate,
            channels = targetChannels,
            sourceBitDepth = sourceBitDepth,
        )
    }

    /**
     * Encodes an interleaved 32-bit IEEE float LE PCM file directly using native FFmpeg codecs:
     * - FLAC: true compressed lossless `-c:a flac -compression_level 8` (16-bit & 24-bit)
     * - MP3: native C `libmp3lame` `-q:a 0`
     * - OPUS/OGG/WEBM: native `libopus` `-compression_level 10 -application audio`
     * - AAC/M4A/MP4/3GP: native FFmpeg `aac` encoder
     * - WAV/AIFF: true 16-bit or 24-bit uncompressed PCM
     * - AMR-WB / AMR-NB / AU: native encoders when present
     *
     * Returns `true` if encoding succeeded with a non-empty file, `false` to trigger fallback.
     */
    suspend fun encodeFromFloat(
        floatPcmFile: File,
        outputFile: File,
        format: OutputFormat,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        pcmBitDepth: Int,
        applyDitherFor16Bit: Boolean,
        channelLayout: String? = null,
        onProgress: (Float) -> Unit = {},
    ): Boolean {
        if (!isAvailable()) return false
        if (!floatPcmFile.exists() || floatPcmFile.length() == 0L) return false

        val totalFrames = floatPcmFile.length() / (channels.coerceAtLeast(1) * 4L)
        val durationMs = ((totalFrames * 1000L) / sampleRate.coerceAtLeast(1)).coerceAtLeast(1L)
        val safeBitDepth = if (pcmBitDepth == 24) 24 else 16

        val args = buildEncodeArgs(
            inputFloatPath = floatPcmFile.absolutePath,
            outputPath = outputFile.absolutePath,
            format = format,
            sampleRate = sampleRate,
            channels = channels,
            bitrateKbps = bitrateKbps,
            pcmBitDepth = safeBitDepth,
            applyDitherFor16Bit = applyDitherFor16Bit,
            encoderCheck = ::hasEncoder,
            channelLayout = channelLayout,
        ) ?: return false

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        // For 24-bit FLAC from 32-bit float PCM, stage through a genuine pcm_s24le WAV so FFmpeg's
        // FLAC encoder always writes exact 24-bit STREAMINFO (never an unplayable 32-bit FLAC).
        if (format == OutputFormat.FLAC && safeBitDepth == 24) {
            if (!hasEncoder("flac")) return false
            val tempWav = File(outputFile.parentFile, ".tmp_flac24_${System.nanoTime()}.wav")
            try {
                val wavArgs = mutableListOf(
                    "-y", "-hide_banner", "-nostdin", "-loglevel", "error",
                    "-f", "f32le",
                    "-ar", sampleRate.toString(),
                    "-ac", channels.toString(),
                    "-i", floatPcmFile.absolutePath,
                )
                val resolvedLayout = channelLayout ?: FormatSupport.channelLayoutNameFor(channels, format = format)
                if (channels > 2 && resolvedLayout != null) {
                    wavArgs += listOf("-af", "aformat=channel_layouts=$resolvedLayout")
                }
                wavArgs += listOf("-c:a", "pcm_s24le", "-f", "wav", tempWav.absolutePath)
                val wavOk = executeAsync(wavArgs.toTypedArray(), durationMs) { p -> onProgress(p * 0.45f) }
                if (!wavOk || !tempWav.exists() || tempWav.length() < 44L) {
                    return false
                }
                val flacArgs = arrayOf(
                    "-y", "-hide_banner", "-nostdin", "-loglevel", "error",
                    "-i", tempWav.absolutePath,
                    "-vn", "-sn", "-dn",
                    "-c:a", "flac",
                    "-compression_level", "8",
                    "-f", "flac",
                    outputFile.absolutePath,
                )
                val flacOk = executeAsync(flacArgs, durationMs) { p -> onProgress(0.45f + p * 0.55f) }
                if (!flacOk || !verifyFlacOutput(outputFile, expectedBitDepth = 24)) {
                    outputFile.delete()
                    return false
                }
                onProgress(1f)
                return true
            } finally {
                tempWav.delete()
            }
        }

        val ok = executeAsync(args, durationMs, onProgress)
        if (!ok || !outputFile.exists() || outputFile.length() < 16L) {
            outputFile.delete()
            return false
        }
        if (format == OutputFormat.FLAC && !verifyFlacOutput(outputFile, expectedBitDepth = safeBitDepth)) {
            outputFile.delete()
            return false
        }
        onProgress(1f)
        return true
    }

    /**
     * Direct single-track lossless-to-lossless FFmpeg conversion (FLAC / WAV / AIFF) bypassing
     * any intermediate float PCM file or mixer buffer so output remains bit-exact when sample
     * rate, channels, and bit depth match (or cleanly up/down-converts with true lossless coding).
     */
    suspend fun encodeDirectLosslessFromSource(
        track: AudioTrackItem,
        outputFile: File,
        format: OutputFormat,
        targetSampleRate: Int,
        targetChannels: Int,
        targetBitDepth: Int,
        channelLayout: String? = null,
        onProgress: (Float) -> Unit = {},
    ): Boolean {
        if (!isAvailable() || !format.isLossless) return false
        val srcFile = File(track.sourcePath)
        if (!srcFile.exists() || srcFile.length() == 0L) return false
        val mapArg = resolveAudioMapArg(track) ?: return false

        val srcBitDepth = if (track.bitDepth > 0) track.bitDepth else probeSourceBitDepth(track.sourcePath)
        val safeBitDepth = if (targetBitDepth == 24) 24 else 16
        val needsResample = track.sampleRate > 0 && track.sampleRate != targetSampleRate
        val needsChannelChange = track.channelCount > 0 && track.channelCount != targetChannels
        val applyDither = safeBitDepth == 16 && (srcBitDepth > 16 || needsResample)

        val args = buildDirectLosslessArgs(
            inputPath = track.sourcePath,
            mapArg = mapArg,
            outputPath = outputFile.absolutePath,
            format = format,
            targetSampleRate = targetSampleRate,
            targetChannels = targetChannels,
            targetBitDepth = safeBitDepth,
            needsResample = needsResample,
            needsChannelChange = needsChannelChange,
            applyDitherFor16Bit = applyDither,
            useSoxr = hasSoxr(),
            channelLayout = channelLayout,
        )

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()
        val durationMs = track.durationMs.coerceAtLeast(1L)

        // For 24-bit FLAC from non-24-bit sources (e.g. 32-bit int/float or lossy fltp), stage via
        // pcm_s24le WAV so FFmpeg cannot emit an unplayable 32-bit FLAC stream.
        if (format == OutputFormat.FLAC && safeBitDepth == 24 && srcBitDepth != 24) {
            return encodeDirectFlacViaWav(
                inputPath = track.sourcePath,
                mapArg = mapArg,
                outputFile = outputFile,
                targetSampleRate = targetSampleRate,
                targetChannels = targetChannels,
                targetBitDepth = 24,
                needsResample = needsResample,
                needsChannelChange = needsChannelChange,
                applyDitherFor16Bit = false,
                useSoxr = hasSoxr(),
                durationMs = durationMs,
                channelLayout = channelLayout,
                onProgress = onProgress,
            )
        }

        val ok = executeAsync(args, durationMs, onProgress)
        if (!ok || !outputFile.exists() || outputFile.length() < 44L) {
            outputFile.delete()
            return false
        }
        if (format == OutputFormat.FLAC && !verifyFlacOutput(outputFile, expectedBitDepth = safeBitDepth)) {
            outputFile.delete()
            // Retry via guaranteed integer PCM WAV -> FLAC before falling back to Kotlin encoder
            return encodeDirectFlacViaWav(
                inputPath = track.sourcePath,
                mapArg = mapArg,
                outputFile = outputFile,
                targetSampleRate = targetSampleRate,
                targetChannels = targetChannels,
                targetBitDepth = safeBitDepth,
                needsResample = needsResample,
                needsChannelChange = needsChannelChange,
                applyDitherFor16Bit = applyDither,
                useSoxr = hasSoxr(),
                durationMs = durationMs,
                channelLayout = channelLayout,
                onProgress = onProgress,
            )
        }
        onProgress(1f)
        return true
    }

    private suspend fun encodeDirectFlacViaWav(
        inputPath: String,
        mapArg: String,
        outputFile: File,
        targetSampleRate: Int,
        targetChannels: Int,
        targetBitDepth: Int,
        needsResample: Boolean,
        needsChannelChange: Boolean,
        applyDitherFor16Bit: Boolean,
        useSoxr: Boolean,
        durationMs: Long,
        channelLayout: String? = null,
        onProgress: (Float) -> Unit,
    ): Boolean {
        if (!hasEncoder("flac")) return false
        val safeBitDepth = if (targetBitDepth == 24) 24 else 16
        val tempWav = File(outputFile.parentFile, ".tmp_flac_direct_${System.nanoTime()}.wav")
        try {
            val wavArgs = buildDirectLosslessArgs(
                inputPath = inputPath,
                mapArg = mapArg,
                outputPath = tempWav.absolutePath,
                format = OutputFormat.WAV,
                targetSampleRate = targetSampleRate,
                targetChannels = targetChannels,
                targetBitDepth = safeBitDepth,
                needsResample = needsResample,
                needsChannelChange = needsChannelChange,
                applyDitherFor16Bit = applyDitherFor16Bit,
                useSoxr = useSoxr,
                channelLayout = channelLayout,
            )
            val wavOk = executeAsync(wavArgs, durationMs) { p -> onProgress(p * 0.45f) }
            if (!wavOk || !tempWav.exists() || tempWav.length() < 44L) {
                return false
            }
            val flacArgs = arrayOf(
                "-y", "-hide_banner", "-nostdin", "-loglevel", "error",
                "-i", tempWav.absolutePath,
                "-vn", "-sn", "-dn",
                "-c:a", "flac",
                "-compression_level", "8",
                "-f", "flac",
                outputFile.absolutePath,
            )
            val flacOk = executeAsync(flacArgs, durationMs) { p -> onProgress(0.45f + p * 0.55f) }
            if (!flacOk || !verifyFlacOutput(outputFile, expectedBitDepth = safeBitDepth)) {
                outputFile.delete()
                return false
            }
            onProgress(1f)
            return true
        } finally {
            tempWav.delete()
        }
    }

    private fun verifyFlacOutput(outputFile: File, expectedBitDepth: Int): Boolean {
        val info = FlacHeaderInspector.inspect(outputFile)
        val valid = info?.isStandardPlayable(expectedBitDepth = expectedBitDepth) == true
        if (!valid) {
            runCatching {
                android.util.Log.e(
                    "FfmpegEngine",
                    "Invalid FLAC output rejected: expectedBps=$expectedBitDepth info=$info size=${outputFile.length()}",
                )
            }
        }
        return valid
    }

    /**
     * Decodes an audio file (e.g., 24-bit or high-res FLAC rejected by legacy MediaPlayer) into a
     * universally playable 16-bit PCM WAV (<= 48 kHz, <= 2ch) for in-app preview with full seek support.
     */
    suspend fun decodeToPlayableWav16(
        inputFile: File,
        outputWavFile: File,
        durationMs: Long,
    ): Boolean {
        if (!isAvailable() || !inputFile.exists() || inputFile.length() == 0L) return false
        outputWavFile.parentFile?.mkdirs()
        if (outputWavFile.exists()) outputWavFile.delete()

        val flacInfo = FlacHeaderInspector.inspect(inputFile)
        val srcRate = flacInfo?.sampleRate ?: 48000
        val outRate = if (srcRate > 48000) 48000 else srcRate.coerceAtLeast(8000)
        val args = mutableListOf(
            "-y", "-hide_banner", "-nostdin", "-loglevel", "error",
            "-i", inputFile.absolutePath,
            "-vn", "-sn", "-dn",
            "-ar", outRate.toString(),
            "-ac", "2",
            "-c:a", "pcm_s16le",
            "-f", "wav",
            outputWavFile.absolutePath,
        )
        val ok = executeAsync(args.toTypedArray(), durationMs.coerceAtLeast(1L)) {}
        if (!ok || !outputWavFile.exists() || outputWavFile.length() <= 44L) {
            outputWavFile.delete()
            return false
        }
        return true
    }

    internal fun buildDirectLosslessArgs(
        inputPath: String,
        mapArg: String,
        outputPath: String,
        format: OutputFormat,
        targetSampleRate: Int,
        targetChannels: Int,
        targetBitDepth: Int,
        needsResample: Boolean,
        needsChannelChange: Boolean,
        applyDitherFor16Bit: Boolean,
        useSoxr: Boolean,
        channelLayout: String? = null,
    ): Array<String> {
        val safeBitDepth = if (targetBitDepth == 24) 24 else 16
        val args = mutableListOf(
            "-y",
            "-hide_banner",
            "-nostdin",
            "-loglevel", "error",
            "-i", inputPath,
            "-map", mapArg,
            "-vn", "-sn", "-dn",
        )
        val filterParts = mutableListOf<String>()
        if (needsResample) {
            filterParts += buildResampleFilter(targetSampleRate, useSoxr)
        }
        if (needsChannelChange && targetChannels > 2) {
            val resolvedLayout = channelLayout ?: FormatSupport.channelLayoutNameFor(targetChannels, format = format)
            resolvedLayout?.let { layout ->
                filterParts += "aformat=channel_layouts=$layout"
            }
        }
        if (safeBitDepth == 16 && applyDitherFor16Bit) {
            filterParts += "aresample=osf=s16:dither_method=triangular"
        }
        if (filterParts.isNotEmpty()) {
            args += listOf("-af", filterParts.joinToString(","))
        }
        if (needsResample) {
            args += listOf("-ar", targetSampleRate.toString())
        }
        if (needsChannelChange) {
            args += listOf("-ac", targetChannels.toString())
        }
        when (format) {
            OutputFormat.WAV -> {
                args += listOf("-c:a", if (safeBitDepth == 24) "pcm_s24le" else "pcm_s16le", "-f", "wav")
            }
            OutputFormat.AIFF -> {
                args += listOf("-c:a", if (safeBitDepth == 24) "pcm_s24be" else "pcm_s16be", "-f", "aiff")
            }
            OutputFormat.FLAC -> {
                args += listOf("-c:a", "flac", "-compression_level", "8")
                if (safeBitDepth == 24) {
                    args += listOf("-sample_fmt", "s32", "-bits_per_raw_sample", "24")
                } else {
                    args += listOf("-sample_fmt", "s16")
                }
                args += listOf("-f", "flac")
            }
            else -> throw IllegalArgumentException("Unsupported lossless format: $format")
        }
        args += outputPath
        return args.toTypedArray()
    }

    internal fun buildResampleFilter(targetSampleRate: Int, useSoxr: Boolean): String {
        return if (useSoxr) {
            "aresample=$targetSampleRate:resampler=soxr:precision=28:cheby=1"
        } else {
            "aresample=$targetSampleRate:resampler=swr:filter_size=64:phase_shift=10:cutoff=0.95"
        }
    }

    internal fun buildEncodeArgs(
        inputFloatPath: String,
        outputPath: String,
        format: OutputFormat,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        pcmBitDepth: Int,
        applyDitherFor16Bit: Boolean,
        encoderCheck: (String) -> Boolean,
        channelLayout: String? = null,
    ): Array<String>? {
        val safeChannels = channels.coerceIn(1, format.maxChannels.coerceIn(1, 8))
        val safeBitDepth = if (pcmBitDepth == 24) 24 else 16
        val base = mutableListOf(
            "-y",
            "-hide_banner",
            "-nostdin",
            "-loglevel", "error",
            "-f", "f32le",
            "-ar", sampleRate.toString(),
            "-ac", channels.toString(),
            "-i", inputFloatPath,
        )

        val ditherFilter = if (applyDitherFor16Bit) {
            "aresample=osf=s16:dither_method=triangular"
        } else {
            null
        }
        val surroundLayout = if (safeChannels > 2) {
            val resolvedLayout = channelLayout ?: FormatSupport.channelLayoutNameFor(safeChannels, format = format)
            resolvedLayout?.let { "aformat=channel_layouts=$it" }
        } else {
            null
        }

        fun appendAf(vararg parts: String?) {
            val joined = parts.filterNotNull().filter { it.isNotBlank() }.joinToString(",")
            if (joined.isNotEmpty()) base += listOf("-af", joined)
        }

        when (format) {
            OutputFormat.WAV -> {
                if (safeBitDepth == 24) {
                    appendAf(surroundLayout)
                    base += listOf("-c:a", "pcm_s24le")
                } else {
                    appendAf(surroundLayout, ditherFilter)
                    base += listOf("-c:a", "pcm_s16le")
                }
                base += listOf("-f", "wav")
            }

            OutputFormat.AIFF -> {
                if (safeBitDepth == 24) {
                    appendAf(surroundLayout)
                    base += listOf("-c:a", "pcm_s24be")
                } else {
                    appendAf(surroundLayout, ditherFilter)
                    base += listOf("-c:a", "pcm_s16be")
                }
                base += listOf("-f", "aiff")
            }

            OutputFormat.FLAC -> {
                if (!encoderCheck("flac")) return null
                appendAf(surroundLayout, if (safeBitDepth == 16) ditherFilter else null)
                base += listOf("-c:a", "flac", "-compression_level", "8")
                if (safeBitDepth == 24) {
                    base += listOf("-sample_fmt", "s32", "-bits_per_raw_sample", "24")
                } else {
                    base += listOf("-sample_fmt", "s16")
                }
                base += listOf("-f", "flac")
            }

            OutputFormat.MP3 -> {
                if (!encoderCheck("libmp3lame")) return null
                val mp3Sr = coerceMp3Rate(sampleRate)
                val maxBr = if (mp3Sr < 32000) 160 else 320
                val br = bitrateKbps.coerceIn(32, maxBr)
                base += listOf(
                    "-c:a", "libmp3lame",
                    "-ar", mp3Sr.toString(),
                    "-ac", safeChannels.toString(),
                    "-b:a", "${br}k",
                    "-q:a", "0",
                    "-f", "mp3",
                )
            }

            OutputFormat.M4A -> {
                if (!encoderCheck("aac")) return null
                val br = bitrateKbps.coerceIn(64, 512)
                appendAf(surroundLayout)
                base += listOf(
                    "-c:a", "aac",
                    "-profile:a", "aac_low",
                    "-b:a", "${br}k",
                    "-ac", safeChannels.toString(),
                    "-movflags", "+faststart",
                    "-f", "ipod",
                )
            }

            OutputFormat.MP4 -> {
                if (!encoderCheck("aac")) return null
                val br = bitrateKbps.coerceIn(64, 512)
                appendAf(surroundLayout)
                base += listOf(
                    "-c:a", "aac",
                    "-profile:a", "aac_low",
                    "-b:a", "${br}k",
                    "-ac", safeChannels.toString(),
                    "-movflags", "+faststart",
                    "-f", "mp4",
                )
            }

            OutputFormat.AAC -> {
                if (!encoderCheck("aac")) return null
                val br = bitrateKbps.coerceIn(64, 512)
                appendAf(surroundLayout)
                base += listOf(
                    "-c:a", "aac",
                    "-profile:a", "aac_low",
                    "-b:a", "${br}k",
                    "-ac", safeChannels.toString(),
                    "-f", "adts",
                )
            }

            OutputFormat.THREE_GP -> {
                if (!encoderCheck("aac")) return null
                val br = bitrateKbps.coerceIn(64, 192)
                base += listOf(
                    "-c:a", "aac",
                    "-profile:a", "aac_low",
                    "-b:a", "${br}k",
                    "-ac", safeChannels.toString(),
                    "-f", "3gp",
                )
            }

            OutputFormat.OPUS -> {
                if (!encoderCheck("libopus")) return null
                val br = bitrateKbps.coerceIn(16, 510)
                appendAf(surroundLayout)
                base += listOf(
                    "-c:a", "libopus",
                    "-ar", coerceOpusRate(sampleRate).toString(),
                    "-ac", safeChannels.toString(),
                    "-b:a", "${br}k",
                    "-vbr", "on",
                    "-compression_level", "10",
                    "-application", "audio",
                )
                if (safeChannels > 2) base += listOf("-mapping_family", "1")
                base += listOf("-f", "opus")
            }

            OutputFormat.OGG -> {
                if (!encoderCheck("libopus")) return null
                val br = bitrateKbps.coerceIn(16, 510)
                appendAf(surroundLayout)
                base += listOf(
                    "-c:a", "libopus",
                    "-ar", coerceOpusRate(sampleRate).toString(),
                    "-ac", safeChannels.toString(),
                    "-b:a", "${br}k",
                    "-vbr", "on",
                    "-compression_level", "10",
                    "-application", "audio",
                )
                if (safeChannels > 2) base += listOf("-mapping_family", "1")
                base += listOf("-f", "ogg")
            }

            OutputFormat.WEBM -> {
                if (!encoderCheck("libopus")) return null
                val br = bitrateKbps.coerceIn(16, 510)
                appendAf(surroundLayout)
                base += listOf(
                    "-c:a", "libopus",
                    "-ar", coerceOpusRate(sampleRate).toString(),
                    "-ac", safeChannels.toString(),
                    "-b:a", "${br}k",
                    "-vbr", "on",
                    "-compression_level", "10",
                    "-application", "audio",
                )
                if (safeChannels > 2) base += listOf("-mapping_family", "1")
                base += listOf("-f", "webm")
            }

            OutputFormat.AMR_WB -> {
                if (!encoderCheck("libvo_amrwbenc")) return null
                val br = snapAmrWbBitrate(bitrateKbps)
                base += listOf(
                    "-c:a", "libvo_amrwbenc",
                    "-ar", "16000",
                    "-ac", "1",
                    "-b:a", br.toString(),
                    "-f", "amr",
                )
            }

            OutputFormat.AMR_NB -> {
                if (!encoderCheck("libopencore_amrnb")) return null
                val br = snapAmrNbBitrate(bitrateKbps)
                base += listOf(
                    "-c:a", "libopencore_amrnb",
                    "-ar", "8000",
                    "-ac", "1",
                    "-b:a", br.toString(),
                    "-f", "amr",
                )
            }

            OutputFormat.AU -> {
                base += listOf("-c:a", "pcm_mulaw", "-f", "au")
            }
        }

        base += outputPath
        return base.toTypedArray()
    }

    private fun coerceMp3Rate(sampleRate: Int): Int {
        val valid = intArrayOf(16000, 22050, 24000, 32000, 44100, 48000)
        return if (sampleRate in valid) sampleRate else valid.minByOrNull { kotlin.math.abs(it - sampleRate) } ?: 48000
    }

    private fun coerceOpusRate(sampleRate: Int): Int = when (sampleRate) {
        8000, 12000, 16000, 24000, 48000 -> sampleRate
        else -> 48000
    }

    private fun snapAmrWbBitrate(kbps: Int): Int = when {
        kbps <= 13 -> 12650
        kbps <= 17 -> 15850
        kbps <= 21 -> 19850
        else -> 23850
    }

    private fun snapAmrNbBitrate(kbps: Int): Int = when {
        kbps <= 5 -> 5150
        kbps <= 7 -> 6700
        kbps <= 9 -> 7950
        kbps <= 11 -> 10200
        else -> 12200
    }

    private suspend fun executeAsync(
        args: Array<String>,
        durationMs: Long,
        onProgress: (Float) -> Unit,
    ): Boolean = suspendCancellableCoroutine { cont ->
        var sessionRef: FFmpegSession? = null
        try {
            sessionRef = FFmpegKit.executeWithArgumentsAsync(
                args,
                { session ->
                    if (!cont.isActive) return@executeWithArgumentsAsync
                    val rc = session.returnCode
                    when {
                        ReturnCode.isCancel(rc) -> cont.resumeWithException(CancellationException("FFmpeg cancelled"))
                        ReturnCode.isSuccess(rc) -> cont.resume(true)
                        else -> {
                            runCatching {
                                android.util.Log.e(
                                    "FfmpegEngine",
                                    "FFmpeg failed rc=$rc args=${args.joinToString(" ")} log=${readSessionText(session)}",
                                )
                            }
                            cont.resume(false)
                        }
                    }
                },
                null,
                { stats ->
                    val timeMs = stats.time
                    if (durationMs > 0L && timeMs > 0.0) {
                        onProgress((timeMs / durationMs.toDouble()).toFloat().coerceIn(0f, 0.99f))
                    }
                },
            )
        } catch (t: Throwable) {
            runCatching { android.util.Log.e("FfmpegEngine", "FFmpeg invocation error", t) }
            if (cont.isActive) cont.resume(false)
            return@suspendCancellableCoroutine
        }

        cont.invokeOnCancellation {
            runCatching {
                val id = sessionRef?.sessionId
                if (id != null) FFmpegKit.cancel(id)
            }
        }
    }
}
