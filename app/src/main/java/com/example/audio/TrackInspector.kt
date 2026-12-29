package com.example.audio

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import com.example.R
import com.example.model.AudioTrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class TrackInspector(private val context: Context) {

    private val workDir: File
        get() = File(context.cacheDir, "audio_work").apply { mkdirs() }

    suspend fun importUri(uri: Uri, startAccentIndex: Int): List<AudioTrackItem> =
        withContext(Dispatchers.IO) {
            val fileName = queryDisplayName(uri) ?: "audio_${System.currentTimeMillis()}"
            val ext = fileName.substringAfterLast('.', "bin").lowercase()
            val localCopy = File(workDir, "src_${UUID.randomUUID()}.$ext")

            val copied = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(localCopy).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                    true
                } ?: false
            }.getOrDefault(false)
            if (!copied) {
                localCopy.delete()
                return@withContext emptyList()
            }

            if (localCopy.length() == 0L) {
                localCopy.delete()
                return@withContext emptyList()
            }

            // 1. Check for multiplexed Ogg/Opus OR multistream/multi-stem Opus (e.g. 6-stem 12ch mapping family 255)
            if (OggOpusDemuxer.isOggFile(localCopy)) {
                val streams = OggOpusDemuxer.inspectStreams(localCopy)
                if (streams.size >= 2) {
                    val items = mutableListOf<AudioTrackItem>()
                    streams.forEachIndexed { idx, stream ->
                        val demuxed = File(workDir, "ogg_${UUID.randomUUID()}.opus")
                        if (OggOpusDemuxer.demuxStream(localCopy, stream.serialNumber, demuxed)) {
                            val trackName = buildString {
                                append(stream.title ?: fileName.substringBeforeLast('.'))
                                if (stream.title == null) {
                                    append(" · ${context.getString(R.string.label_track_index, idx + 1)}")
                                }
                                if (!stream.language.isNullOrBlank()) {
                                    append(" (${stream.language})")
                                }
                            }
                            val bitrateKbps = if (stream.durationMs > 0L) {
                                ((stream.byteCount * 8L) / stream.durationMs).toInt()
                            } else {
                                0
                            }
                            items.add(
                                AudioTrackItem(
                                    id = UUID.randomUUID().toString(),
                                    sourcePath = demuxed.absolutePath,
                                    sourceFileName = fileName,
                                    containerTrackIndex = 0,
                                    isDemuxedOgg = true,
                                    displayName = trackName,
                                    codecLabel = "OPUS",
                                    mimeType = "audio/opus",
                                    sampleRate = 48000,
                                    channelCount = stream.channelCount,
                                    durationMs = stream.durationMs,
                                    bitrateKbps = bitrateKbps,
                                    bitDepth = 16,
                                    language = stream.language,
                                    accentIndex = startAccentIndex + idx,
                                    isLoadingWaveform = true,
                                ),
                            )
                        }
                    }
                    if (items.isNotEmpty()) {
                        localCopy.delete()
                        return@withContext items
                    }
                } else if (streams.size == 1 && streams[0].streamCount >= 2) {
                    val stems = OggOpusDemuxer.splitMultistreamOpus(localCopy, workDir)
                    if (stems.isNotEmpty()) {
                        localCopy.delete()
                        return@withContext stems.mapIndexed { idx, stem ->
                            val bitrateKbps = if (stem.durationMs > 0L) {
                                ((stem.byteCount * 8L) / stem.durationMs).toInt()
                            } else {
                                0
                            }
                            AudioTrackItem(
                                id = UUID.randomUUID().toString(),
                                sourcePath = stem.file.absolutePath,
                                sourceFileName = fileName,
                                containerTrackIndex = 0,
                                isDemuxedOgg = true,
                                displayName = stem.displayName,
                                codecLabel = "OPUS",
                                mimeType = "audio/opus",
                                sampleRate = 48000,
                                channelCount = stem.channelCount,
                                durationMs = stem.durationMs,
                                bitrateKbps = bitrateKbps,
                                bitDepth = 16,
                                language = stem.language,
                                accentIndex = startAccentIndex + idx,
                                isLoadingWaveform = true,
                            )
                        }
                    }
                }
            }

            // 1b. Convert AIFF / AIFC (uncompressed PCM) to standard WAV preserving full bit depth
            if (AiffConverter.isAiffFile(localCopy)) {
                val aiffInfo = AiffConverter.inspectInfo(localCopy)
                val convertedWav = File(workDir, "aiff_${UUID.randomUUID()}.wav")
                if (AiffConverter.convertToWav(localCopy, convertedWav)) {
                    localCopy.delete()
                    val wavTarget = convertedWav
                    val extractor = MediaExtractor()
                    try {
                        extractor.setDataSource(wavTarget.absolutePath)
                        if (extractor.trackCount > 0) {
                            val fmt = extractor.getTrackFormat(0)
                            val sr = aiffInfo?.sampleRate ?: fmt.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44100)
                            val ch = (aiffInfo?.channels ?: fmt.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)).coerceIn(1, 16)
                            val durMs = aiffInfo?.durationMs ?: (fmt.getLongOrDefault(MediaFormat.KEY_DURATION, 0L) / 1000L)
                            val kbps = if (durMs > 0L) ((wavTarget.length() * 8L) / durMs).toInt() else 0
                            return@withContext listOf(
                                AudioTrackItem(
                                    id = UUID.randomUUID().toString(),
                                    sourcePath = wavTarget.absolutePath,
                                    sourceFileName = fileName,
                                    containerTrackIndex = 0,
                                    isDemuxedOgg = false,
                                    displayName = fileName.substringBeforeLast('.'),
                                    codecLabel = "AIFF",
                                    mimeType = "audio/raw",
                                    sampleRate = sr,
                                    channelCount = ch,
                                    durationMs = durMs,
                                    bitrateKbps = kbps,
                                    bitDepth = aiffInfo?.bitsPerSample ?: 16,
                                    accentIndex = startAccentIndex,
                                    isLoadingWaveform = true,
                                ),
                            )
                        }
                    } catch (_: Exception) {
                        // Fall through to pure-Kotlin AIFF metadata fallback
                    } finally {
                        extractor.release()
                    }
                    if (aiffInfo != null) {
                        val kbps = if (aiffInfo.durationMs > 0L) {
                            ((wavTarget.length() * 8L) / aiffInfo.durationMs).toInt()
                        } else {
                            0
                        }
                        return@withContext listOf(
                            AudioTrackItem(
                                id = UUID.randomUUID().toString(),
                                sourcePath = wavTarget.absolutePath,
                                sourceFileName = fileName,
                                containerTrackIndex = 0,
                                isDemuxedOgg = false,
                                displayName = fileName.substringBeforeLast('.'),
                                codecLabel = "AIFF",
                                mimeType = "audio/raw",
                                sampleRate = aiffInfo.sampleRate,
                                channelCount = aiffInfo.channels.coerceIn(1, 16),
                                durationMs = aiffInfo.durationMs,
                                bitrateKbps = kbps,
                                bitDepth = aiffInfo.bitsPerSample,
                                accentIndex = startAccentIndex,
                                isLoadingWaveform = true,
                            ),
                        )
                    }
                    wavTarget.delete()
                }
            }

            // 1c. Direct WAV header support (guarantees 24-bit, 32-bit int, and IEEE float WAV import on all APIs)
            if (WavPcmReader.isWavFile(localCopy)) {
                val wavInfo = WavPcmReader.inspectInfo(localCopy)
                if (wavInfo != null) {
                    val kbps = if (wavInfo.durationMs > 0L) {
                        ((localCopy.length() * 8L) / wavInfo.durationMs).toInt()
                    } else {
                        0
                    }
                    return@withContext listOf(
                        AudioTrackItem(
                            id = UUID.randomUUID().toString(),
                            sourcePath = localCopy.absolutePath,
                            sourceFileName = fileName,
                            containerTrackIndex = 0,
                            isDemuxedOgg = false,
                            displayName = fileName.substringBeforeLast('.'),
                            codecLabel = "PCM",
                            mimeType = "audio/raw",
                            sampleRate = wavInfo.sampleRate,
                            channelCount = wavInfo.channels.coerceIn(1, 16),
                            durationMs = wavInfo.durationMs,
                            bitrateKbps = kbps,
                            bitDepth = if (wavInfo.isFloat) 32 else wavInfo.bitsPerSample,
                            accentIndex = startAccentIndex,
                            isLoadingWaveform = true,
                        ),
                    )
                }
            }

            // 2. Standard container / single-track inspection via MediaExtractor
            // Works for WebM, MKV, MKA, MP4, M4A, Opus, Ogg, FLAC, WAV, MP3, AAC, 3GP, AMR, etc.
            val extractor = MediaExtractor()
            val tracks = mutableListOf<AudioTrackItem>()
            try {
                extractor.setDataSource(localCopy.absolutePath)
                var audioIdx = 0
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("audio/")) continue

                    val sampleRate = format.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, 48000)
                    val channels = format.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
                        .coerceIn(1, 16)
                    val durationUs = format.getLongOrDefault(MediaFormat.KEY_DURATION, 0L)
                    val bitrateBps = format.getIntOrDefault(MediaFormat.KEY_BIT_RATE, 0)
                    val language = format.getStringOrNull(MediaFormat.KEY_LANGUAGE)
                        ?.takeIf { it.isNotBlank() && it != "und" }
                    val trackTitle = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        format.getStringOrNull("title")
                    } else {
                        null
                    }
                    val baseName = fileName.substringBeforeLast('.')
                    val label = when {
                        !trackTitle.isNullOrBlank() -> trackTitle
                        audioIdx == 0 && countAudioTracks(extractor) == 1 -> baseName
                        else -> "$baseName · ${context.getString(R.string.label_track_index, audioIdx + 1)}"
                    }
                    val finalLabel = if (!language.isNullOrBlank() && !label.contains(language, ignoreCase = true)) {
                        "$label ($language)"
                    } else {
                        label
                    }
                    val durationMs = durationUs / 1000L
                    val bitrateKbps = if (bitrateBps > 0) {
                        bitrateBps / 1000
                    } else if (durationMs > 0L && countAudioTracks(extractor) == 1) {
                        ((localCopy.length() * 8L) / durationMs).toInt()
                    } else {
                        0
                    }

                    val detectedBitDepth = when {
                        mime.equals("audio/flac", ignoreCase = true) -> {
                            FlacHeaderInspector.inspect(localCopy)?.bitsPerSample
                                ?: if (FfmpegEngine.isAvailable()) FfmpegEngine.probeSourceBitDepth(localCopy.absolutePath) else 16
                        }
                        mime.equals("audio/alac", ignoreCase = true) ||
                            mime.equals("audio/raw", ignoreCase = true) -> {
                            if (FfmpegEngine.isAvailable()) FfmpegEngine.probeSourceBitDepth(localCopy.absolutePath) else 16
                        }
                        else -> 16
                    }
                    tracks.add(
                        AudioTrackItem(
                            id = UUID.randomUUID().toString(),
                            sourcePath = localCopy.absolutePath,
                            sourceFileName = fileName,
                            containerTrackIndex = i,
                            isDemuxedOgg = false,
                            displayName = finalLabel,
                            codecLabel = FormatSupport.codecLabelFromMime(mime),
                            mimeType = mime,
                            sampleRate = sampleRate,
                            channelCount = channels,
                            durationMs = durationMs,
                            bitrateKbps = bitrateKbps,
                            bitDepth = detectedBitDepth,
                            language = language,
                            accentIndex = startAccentIndex + audioIdx,
                            isLoadingWaveform = true,
                        ),
                    )
                    audioIdx++
                }
            } catch (_: Exception) {
                // Fall through to FFprobe fallback below
            } finally {
                extractor.release()
            }

            if (tracks.isEmpty() && FfmpegEngine.isAvailable()) {
                val ffTracks = FfmpegEngine.probeAudioTracks(
                    filePath = localCopy.absolutePath,
                    fileName = fileName,
                    startAccentIndex = startAccentIndex,
                )
                if (ffTracks.isNotEmpty()) {
                    return@withContext ffTracks
                }
            }

            if (tracks.isEmpty()) {
                localCopy.delete()
            }
            tracks
        }

    private fun countAudioTracks(extractor: MediaExtractor): Int {
        var count = 0
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) count++
        }
        return count
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
        } catch (_: Exception) {
            null
        }
    }

    fun cleanupUnusedFile(path: String, remainingTracks: List<AudioTrackItem>) {
        if (remainingTracks.any { it.sourcePath == path }) return
        runCatching {
            val file = File(path)
            if (file.exists() && file.absolutePath.startsWith(workDir.absolutePath)) {
                file.delete()
            }
        }
    }

    fun clearAllWorkFiles() {
        runCatching {
            workDir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun MediaFormat.getIntOrDefault(key: String, default: Int): Int {
        return if (containsKey(key)) getInteger(key) else default
    }

    private fun MediaFormat.getLongOrDefault(key: String, default: Long): Long {
        return if (containsKey(key)) getLong(key) else default
    }

    private fun MediaFormat.getStringOrNull(key: String): String? {
        return if (containsKey(key)) getString(key) else null
    }
}
