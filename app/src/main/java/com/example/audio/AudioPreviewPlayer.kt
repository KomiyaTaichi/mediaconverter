package com.example.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.util.Log
import com.example.model.AudioTrackItem
import com.example.model.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Unified playback controller:
 * - Auditions individual source tracks (including multi-track container streams) via AudioDecoder + AudioTrack
 * - Plays converted output files in Tasks with seek support via MediaPlayer, automatically falling
 *   back to FFmpeg 16-bit PCM WAV transcoding (<= 48 kHz, stereo) when legacy MediaPlayer rejects
 *   24-bit, high-resolution, or multi-channel FLAC/WAV/Opus files.
 */
class AudioPreviewPlayer(private val scope: CoroutineScope) {

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var trackJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var fallbackTempFile: File? = null

    fun toggleTrackPreview(track: AudioTrackItem) {
        val current = _state.value
        if (current.activeId == track.id && current.isPlaying) {
            stop()
            return
        }
        stop()

        _state.value = PlaybackState(
            activeId = track.id,
            isPlaying = true,
            positionMs = 0L,
            durationMs = track.durationMs,
            label = track.displayName,
            isHistoryFile = false,
        )

        trackJob = scope.launch(Dispatchers.IO) {
            var audioTrack: AudioTrack? = null
            try {
                AudioDecoder.streamTrackPcm(
                    track = track,
                    onFormatReady = { sr, ch ->
                        val chMask = if (ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                        val minBuf = AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT)
                            .coerceAtLeast(8192)
                        audioTrack = AudioTrack.Builder()
                            .setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build(),
                            )
                            .setAudioFormat(
                                AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(sr)
                                    .setChannelMask(chMask)
                                    .build(),
                            )
                            .setBufferSizeInBytes(minBuf * 2)
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build()
                            .also { it.play() }
                    },
                    onChunk = { shorts, posMs ->
                        if (!isActive) return@streamTrackPcm false
                        audioTrack?.write(shorts, 0, shorts.size)
                        _state.value = _state.value.copy(positionMs = posMs)
                        true
                    },
                )
            } catch (e: Exception) {
                Log.w(TAG, "Track preview stopped/failed: ${e.message}")
            } finally {
                runCatching { audioTrack?.stop() }
                runCatching { audioTrack?.release() }
                if (_state.value.activeId == track.id) {
                    _state.value = PlaybackState()
                }
            }
        }
    }

    fun toggleFilePlayback(id: String, filePath: String, label: String, fallbackDurationMs: Long) {
        val current = _state.value
        if (current.activeId == id && mediaPlayer != null) {
            val mp = mediaPlayer!!
            if (mp.isPlaying) {
                mp.pause()
                _state.value = current.copy(isPlaying = false)
            } else {
                mp.start()
                _state.value = current.copy(isPlaying = true)
            }
            return
        }
        stop()

        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) {
            Log.e(TAG, "Cannot play missing or empty file: $filePath")
            return
        }

        val startedDirect = startMediaPlayer(
            id = id,
            sourceFile = file,
            label = label,
            fallbackDurationMs = fallbackDurationMs,
            allowFallbackToFfmpeg = true,
            originalFile = file,
        )
        if (!startedDirect) {
            startFfmpegFallbackPlayback(id, file, label, fallbackDurationMs)
        }
    }

    private fun startMediaPlayer(
        id: String,
        sourceFile: File,
        label: String,
        fallbackDurationMs: Long,
        allowFallbackToFfmpeg: Boolean,
        originalFile: File,
    ): Boolean {
        return try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setDataSource(sourceFile.absolutePath)
                setOnCompletionListener {
                    stop()
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error what=$what extra=$extra file=${sourceFile.name}")
                    if (allowFallbackToFfmpeg) {
                        releaseMediaPlayerOnly()
                        startFfmpegFallbackPlayback(id, originalFile, label, fallbackDurationMs)
                    } else {
                        stop()
                    }
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = mp
            val dur = mp.duration.toLong().takeIf { it > 0 } ?: fallbackDurationMs
            _state.value = PlaybackState(
                activeId = id,
                isPlaying = true,
                positionMs = 0L,
                durationMs = dur,
                label = label,
                isHistoryFile = true,
            )
            progressJob?.cancel()
            progressJob = scope.launch(Dispatchers.Main) {
                while (isActive && mediaPlayer != null) {
                    runCatching {
                        val player = mediaPlayer
                        if (player != null && player.isPlaying) {
                            _state.value = _state.value.copy(
                                positionMs = player.currentPosition.toLong(),
                            )
                        }
                    }
                    delay(120L)
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Direct MediaPlayer prepare failed for ${sourceFile.name}: ${e.message}")
            releaseMediaPlayerOnly()
            false
        }
    }

    private fun startFfmpegFallbackPlayback(
        id: String,
        originalFile: File,
        label: String,
        fallbackDurationMs: Long,
    ) {
        if (!FfmpegEngine.isAvailable()) {
            Log.e(TAG, "FFmpeg unavailable for playback fallback: ${originalFile.name}")
            stop()
            return
        }
        _state.value = PlaybackState(
            activeId = id,
            isPlaying = true,
            positionMs = 0L,
            durationMs = fallbackDurationMs,
            label = label,
            isHistoryFile = true,
        )
        trackJob?.cancel()
        trackJob = scope.launch(Dispatchers.IO) {
            val cacheDir = originalFile.parentFile?.parentFile?.let { File(it, "preview_cache") }
                ?: originalFile.parentFile
            val tmpWav = File(cacheDir, ".preview_${System.nanoTime()}.wav")
            val ok = FfmpegEngine.decodeToPlayableWav16(
                inputFile = originalFile,
                outputWavFile = tmpWav,
                durationMs = fallbackDurationMs,
            )
            withContext(Dispatchers.Main) {
                if (!isActive || _state.value.activeId != id) {
                    tmpWav.delete()
                    return@withContext
                }
                if (!ok) {
                    Log.e(TAG, "FFmpeg fallback decode failed for ${originalFile.name}")
                    tmpWav.delete()
                    stop()
                    return@withContext
                }
                fallbackTempFile?.delete()
                fallbackTempFile = tmpWav
                val started = startMediaPlayer(
                    id = id,
                    sourceFile = tmpWav,
                    label = label,
                    fallbackDurationMs = fallbackDurationMs,
                    allowFallbackToFfmpeg = false,
                    originalFile = originalFile,
                )
                if (!started) {
                    stop()
                }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        runCatching {
            mediaPlayer?.seekTo(positionMs.toInt().coerceAtLeast(0))
            _state.value = _state.value.copy(positionMs = positionMs)
        }
    }

    private fun releaseMediaPlayerOnly() {
        progressJob?.cancel()
        progressJob = null
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
    }

    fun stop() {
        trackJob?.cancel()
        trackJob = null
        releaseMediaPlayerOnly()
        fallbackTempFile?.let { runCatching { it.delete() } }
        fallbackTempFile = null
        _state.value = PlaybackState()
    }

    companion object {
        private const val TAG = "AudioPreviewPlayer"
    }
}
