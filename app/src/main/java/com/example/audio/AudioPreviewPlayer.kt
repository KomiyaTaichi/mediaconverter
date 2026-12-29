package com.example.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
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
import java.io.File

/**
 * Unified playback controller:
 * - Auditions individual source tracks (including multi-track container streams) via AudioDecoder + AudioTrack
 * - Plays converted output files in History with seek support via MediaPlayer
 */
class AudioPreviewPlayer(private val scope: CoroutineScope) {

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var trackJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null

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
            } catch (_: Exception) {
                // Playback cancelled or failed quietly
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
        if (!file.exists()) return

        runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setDataSource(file.absolutePath)
                prepare()
                setOnCompletionListener {
                    stop()
                }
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
        }.onFailure {
            stop()
        }
    }

    fun seekTo(positionMs: Long) {
        runCatching {
            mediaPlayer?.seekTo(positionMs.toInt().coerceAtLeast(0))
            _state.value = _state.value.copy(positionMs = positionMs)
        }
    }

    fun stop() {
        trackJob?.cancel()
        trackJob = null
        progressJob?.cancel()
        progressJob = null
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        _state.value = PlaybackState()
    }
}
