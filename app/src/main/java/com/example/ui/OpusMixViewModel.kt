package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.audio.AudioDecoder
import com.example.audio.AudioEncoder
import com.example.audio.AudioPreviewPlayer
import com.example.audio.FormatSupport
import com.example.audio.MultiTrackMixer
import com.example.audio.TrackInspector
import com.example.data.ConvertedRecordEntity
import com.example.data.ConvertedRecordRepository
import com.example.data.OpusMixDatabase
import com.example.model.AudioTrackItem
import com.example.model.ConversionProgress
import com.example.model.ConversionStage
import com.example.model.ExportSettings
import com.example.model.MergeMode
import com.example.model.OutputFormat
import com.example.model.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.UUID

data class OpusMixUiState(
    val tracks: List<AudioTrackItem> = emptyList(),
    val exportSettings: ExportSettings = ExportSettings(),
    val isImporting: Boolean = false,
    val conversionProgress: ConversionProgress? = null,
    val conversionResult: ConvertedRecordEntity? = null,
    val snackbarMessage: String? = null,
) {
    val selectedTracks: List<AudioTrackItem>
        get() = tracks.filter { it.isSelected }

    val selectedCount: Int
        get() = tracks.count { it.isSelected }

    val estimatedDurationMs: Long
        get() {
            val active = activeMixTracks()
            if (active.isEmpty()) return 0L
            return when (exportSettings.mergeMode) {
                MergeMode.OVERLAY -> active.maxOf { it.offsetMs.coerceAtLeast(0L) + it.durationMs.coerceAtLeast(0L) }
                MergeMode.CONCATENATE -> active.sumOf { it.durationMs.coerceAtLeast(0L) }
            }
        }

    fun activeMixTracks(): List<AudioTrackItem> {
        val selected = selectedTracks
        if (selected.isEmpty()) return emptyList()
        val anySolo = selected.any { it.isSolo }
        return if (anySolo) selected.filter { it.isSolo } else selected.filter { !it.isMuted }
    }
}

class OpusMixViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val inspector = TrackInspector(appContext)
    private val repository = ConvertedRecordRepository(
        OpusMixDatabase.getInstance(appContext).convertedRecordDao(),
    )
    private val previewPlayer = AudioPreviewPlayer(viewModelScope)

    private val _uiState = MutableStateFlow(OpusMixUiState())
    val uiState: StateFlow<OpusMixUiState> = _uiState.asStateFlow()

    val history: StateFlow<List<ConvertedRecordEntity>> = repository.allRecords
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    val playbackState: StateFlow<PlaybackState> = previewPlayer.state

    private var conversionJob: Job? = null
    private var nextAccentIndex = 0

    private val convertedDir: File
        get() = File(appContext.filesDir, "converted").apply { mkdirs() }

    private val workDir: File
        get() = File(appContext.cacheDir, "audio_work").apply { mkdirs() }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true) }
            val newlyImported = mutableListOf<AudioTrackItem>()
            try {
                for (uri in uris) {
                    val items = inspector.importUri(uri, nextAccentIndex)
                    if (items.isNotEmpty()) {
                        nextAccentIndex += items.size
                        newlyImported.addAll(items)
                    }
                }
            } finally {
                _uiState.update { state ->
                    val combined = state.tracks + newlyImported
                    val updatedSettings = if (state.tracks.isEmpty() && newlyImported.isNotEmpty()) {
                        val baseName = newlyImported.first().sourceFileName.substringBeforeLast('.')
                        state.exportSettings.copy(
                            outputFileName = FormatSupport.sanitizeFileName("${baseName}_合併"),
                        )
                    } else {
                        state.exportSettings
                    }
                    val message = if (newlyImported.isEmpty()) {
                        appContext.getString(R.string.error_no_audio_track)
                    } else {
                        appContext.getString(R.string.toast_imported_tracks, newlyImported.size)
                    }
                    state.copy(
                        tracks = combined,
                        exportSettings = updatedSettings,
                        isImporting = false,
                        snackbarMessage = message,
                    )
                }
            }

            // Extract waveforms asynchronously so UI renders immediately
            newlyImported.forEach { track ->
                launch(Dispatchers.IO) {
                    val peaks = runCatching {
                        AudioDecoder.extractWaveformPeaks(track, barCount = 48)
                    }.getOrElse { emptyList() }
                    _uiState.update { state ->
                        state.copy(
                            tracks = state.tracks.map { existing ->
                                if (existing.id == track.id) {
                                    existing.copy(waveformPeaks = peaks, isLoadingWaveform = false)
                                } else {
                                    existing
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    fun toggleTrackSelection(id: String) {
        updateTrack(id) { it.copy(isSelected = !it.isSelected) }
    }

    fun selectAllTracks() {
        _uiState.update { state ->
            state.copy(tracks = state.tracks.map { it.copy(isSelected = true) })
        }
    }

    fun clearTrackSelection() {
        _uiState.update { state ->
            state.copy(tracks = state.tracks.map { it.copy(isSelected = false) })
        }
    }

    fun toggleMute(id: String) {
        updateTrack(id) { it.copy(isMuted = !it.isMuted) }
    }

    fun toggleSolo(id: String) {
        updateTrack(id) { it.copy(isSolo = !it.isSolo) }
    }

    fun updateGain(id: String, gain: Float) {
        updateTrack(id) { it.copy(gain = gain.coerceIn(0f, 2f)) }
    }

    fun updatePan(id: String, pan: Float) {
        updateTrack(id) { it.copy(pan = pan.coerceIn(-1f, 1f)) }
    }

    fun updateOffsetMs(id: String, offsetMs: Long) {
        updateTrack(id) { it.copy(offsetMs = offsetMs.coerceIn(0L, 15_000L)) }
    }

    fun resetTrackParams(id: String) {
        updateTrack(id) {
            it.copy(gain = 1f, pan = 0f, offsetMs = 0L, isMuted = false, isSolo = false)
        }
    }

    fun renameTrack(id: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        updateTrack(id) { it.copy(displayName = trimmed.take(60)) }
    }

    fun moveTrack(id: String, direction: Int) {
        _uiState.update { state ->
            val list = state.tracks.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) return@update state
            val target = idx + direction
            if (target !in list.indices) return@update state
            val item = list.removeAt(idx)
            list.add(target, item)
            state.copy(tracks = list)
        }
    }

    fun removeTrack(id: String) {
        val current = _uiState.value.tracks.find { it.id == id } ?: return
        if (playbackState.value.activeId == id) {
            previewPlayer.stop()
        }
        val remaining = _uiState.value.tracks.filterNot { it.id == id }
        _uiState.update { it.copy(tracks = remaining) }
        viewModelScope.launch(Dispatchers.IO) {
            inspector.cleanupUnusedFile(current.sourcePath, remaining)
        }
    }

    fun clearAllTracks() {
        previewPlayer.stop()
        _uiState.update { it.copy(tracks = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) {
            inspector.clearAllWorkFiles()
        }
    }

    fun updateMergeMode(mode: MergeMode) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(mergeMode = mode)) }
    }

    fun updateOutputFormat(format: OutputFormat) {
        if (!FormatSupport.isFormatSupported(format)) {
            _uiState.update {
                it.copy(snackbarMessage = appContext.getString(R.string.export_device_unsupported))
            }
            return
        }
        _uiState.update { state ->
            val old = state.exportSettings
            val coercedRate = FormatSupport.coerceSampleRate(format, old.sampleRate)
            val newBitrate = when {
                format.isLossless -> 0
                old.bitrateKbps in format.supportedBitrates -> old.bitrateKbps
                else -> format.defaultBitrateKbps
            }
            state.copy(
                exportSettings = old.copy(
                    format = format,
                    sampleRate = coercedRate,
                    bitrateKbps = newBitrate,
                ),
            )
        }
    }

    fun updateSampleRate(sampleRate: Int) {
        _uiState.update { state ->
            val coerced = FormatSupport.coerceSampleRate(state.exportSettings.format, sampleRate)
            state.copy(exportSettings = state.exportSettings.copy(sampleRate = coerced))
        }
    }

    fun updateChannels(channels: Int) {
        val safe = if (channels == 1) 1 else 2
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(channels = safe)) }
    }

    fun updateBitrate(bitrateKbps: Int) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(bitrateKbps = bitrateKbps)) }
    }

    fun updateSoftLimiter(enabled: Boolean) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(enableSoftLimiter = enabled)) }
    }

    fun updateNormalize(enabled: Boolean) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(enableNormalize = enabled)) }
    }

    fun updateOutputFileName(name: String) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(outputFileName = name)) }
    }

    fun startConversion() {
        val snapshot = _uiState.value
        val activeTracks = snapshot.activeMixTracks()
        if (snapshot.selectedCount == 0) {
            _uiState.update {
                it.copy(snackbarMessage = appContext.getString(R.string.error_no_tracks_selected))
            }
            return
        }
        if (activeTracks.isEmpty()) {
            _uiState.update {
                it.copy(snackbarMessage = "所有已勾選的音軌都處於靜音狀態")
            }
            return
        }
        val settings = snapshot.exportSettings
        if (!FormatSupport.isFormatSupported(settings.format)) {
            _uiState.update {
                it.copy(snackbarMessage = appContext.getString(R.string.export_device_unsupported))
            }
            return
        }

        previewPlayer.stop()
        conversionJob?.cancel()
        conversionJob = viewModelScope.launch {
            val tempFiles = mutableListOf<File>()
            var outputFile: File? = null
            try {
                val safeRate = FormatSupport.coerceSampleRate(settings.format, settings.sampleRate)
                val safeChannels = if (settings.channels == 1) 1 else 2
                val safeBaseName = FormatSupport.sanitizeFileName(settings.outputFileName)
                val targetFile = uniqueOutputFile(safeBaseName, settings.format.extension)
                outputFile = targetFile

                val resultRecord = withContext(Dispatchers.IO) {
                    val decodedSources = mutableListOf<MultiTrackMixer.TrackPcmSource>()
                    val totalTracks = activeTracks.size

                    // Stage 1: Decode each active track to normalized PCM
                    activeTracks.forEachIndexed { idx, track ->
                        val pcmFile = File(workDir, "dec_${UUID.randomUUID()}.pcm")
                        tempFiles.add(pcmFile)
                        _uiState.update {
                            it.copy(
                                conversionProgress = ConversionProgress(
                                    stage = ConversionStage.DECODING,
                                    progress = idx.toFloat() / totalTracks,
                                    statusDetail = "${idx + 1}/$totalTracks · ${track.displayName}",
                                ),
                            )
                        }
                        val info = AudioDecoder.decodeTrackToPcm(
                            track = track,
                            outputPcmFile = pcmFile,
                            targetSampleRate = safeRate,
                            targetChannels = safeChannels,
                            onProgress = { p ->
                                _uiState.update {
                                    it.copy(
                                        conversionProgress = ConversionProgress(
                                            stage = ConversionStage.DECODING,
                                            progress = (idx + p) / totalTracks,
                                            statusDetail = "${idx + 1}/$totalTracks · ${track.displayName}",
                                        ),
                                    )
                                }
                            },
                        )
                        if (info.frameCount > 0L) {
                            decodedSources.add(
                                MultiTrackMixer.TrackPcmSource(
                                    track = track,
                                    pcmFile = info.pcmFile,
                                    frameCount = info.frameCount,
                                ),
                            )
                        }
                    }

                    if (decodedSources.isEmpty()) {
                        throw IllegalStateException("解碼結果為空，請檢查來源音訊是否損壞")
                    }

                    // Stage 2: Mix & master
                    val mixedPcm = File(workDir, "mix_${UUID.randomUUID()}.pcm")
                    tempFiles.add(mixedPcm)
                    _uiState.update {
                        it.copy(
                            conversionProgress = ConversionProgress(
                                stage = ConversionStage.MIXING,
                                progress = 0f,
                                statusDetail = if (settings.mergeMode == MergeMode.OVERLAY) {
                                    "混音疊加 ${decodedSources.size} 條軌道"
                                } else {
                                    "依序串接 ${decodedSources.size} 條軌道"
                                },
                            ),
                        )
                    }
                    val mixResult = MultiTrackMixer.mix(
                        sources = decodedSources,
                        outputPcmFile = mixedPcm,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        mergeMode = settings.mergeMode,
                        enableSoftLimiter = settings.enableSoftLimiter,
                        enableNormalize = settings.enableNormalize,
                        onProgress = { p ->
                            _uiState.update {
                                it.copy(
                                    conversionProgress = ConversionProgress(
                                        stage = ConversionStage.MIXING,
                                        progress = p,
                                        statusDetail = "${decodedSources.size} 軌浮點混音處理中",
                                    ),
                                )
                            }
                        },
                    )

                    if (mixResult.totalFrames <= 0L) {
                        throw IllegalStateException("混音輸出沒有任何有效取樣資料")
                    }

                    // Stage 3: Encode to selected format
                    _uiState.update {
                        it.copy(
                            conversionProgress = ConversionProgress(
                                stage = ConversionStage.ENCODING,
                                progress = 0f,
                                statusDetail = "${settings.format.displayName} · ${FormatSupport.formatSampleRate(safeRate)}",
                            ),
                        )
                    }
                    AudioEncoder.encode(
                        pcmFile = mixResult.mixedPcmFile,
                        outputFile = targetFile,
                        format = settings.format,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        bitrateKbps = if (settings.format.isLossless) 0 else settings.bitrateKbps,
                        onProgress = { p ->
                            _uiState.update {
                                it.copy(
                                    conversionProgress = ConversionProgress(
                                        stage = ConversionStage.ENCODING,
                                        progress = p,
                                        statusDetail = "${settings.format.displayName} · ${FormatSupport.formatSampleRate(safeRate)}",
                                    ),
                                )
                            }
                        },
                    )

                    val sourceSummary = activeTracks.take(3).joinToString("、") { it.displayName } +
                        if (activeTracks.size > 3) " 等 ${activeTracks.size} 軌" else ""
                    val entity = ConvertedRecordEntity(
                        fileName = targetFile.name,
                        formatName = settings.format.shortLabel,
                        extension = settings.format.extension,
                        mimeType = settings.format.mimeType,
                        filePath = targetFile.absolutePath,
                        fileSizeBytes = targetFile.length(),
                        durationMs = mixResult.durationMs,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        bitrateKbps = if (settings.format.isLossless) 0 else settings.bitrateKbps,
                        mergeMode = if (settings.mergeMode == MergeMode.OVERLAY) {
                            appContext.getString(R.string.merge_mode_overlay)
                        } else {
                            appContext.getString(R.string.merge_mode_concat)
                        },
                        trackCount = activeTracks.size,
                        sourceSummary = sourceSummary,
                        createdAtMillis = System.currentTimeMillis(),
                    )
                    repository.insert(entity)
                }

                _uiState.update {
                    it.copy(
                        conversionProgress = null,
                        conversionResult = resultRecord,
                    )
                }
            } catch (_: CancellationException) {
                outputFile?.delete()
                _uiState.update {
                    it.copy(
                        conversionProgress = null,
                        snackbarMessage = "已取消合併轉換",
                    )
                }
            } catch (e: Exception) {
                outputFile?.delete()
                _uiState.update {
                    it.copy(
                        conversionProgress = null,
                        snackbarMessage = "轉換失敗：${e.localizedMessage ?: "未知錯誤"}",
                    )
                }
            } finally {
                tempFiles.forEach { runCatching { it.delete() } }
            }
        }
    }

    fun cancelConversion() {
        conversionJob?.cancel()
        conversionJob = null
    }

    fun dismissConversionResult() {
        _uiState.update { it.copy(conversionResult = null) }
    }

    fun toggleTrackPreview(track: AudioTrackItem) {
        previewPlayer.toggleTrackPreview(track)
    }

    fun toggleHistoryPlayback(record: ConvertedRecordEntity) {
        previewPlayer.toggleFilePlayback(
            id = "history_${record.id}",
            filePath = record.filePath,
            label = record.fileName,
            fallbackDurationMs = record.durationMs,
        )
    }

    fun seekPlayback(positionMs: Long) {
        previewPlayer.seekTo(positionMs)
    }

    fun stopPlayback() {
        previewPlayer.stop()
    }

    fun saveRecordToUri(record: ConvertedRecordEntity, destinationUri: Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val src = File(record.filePath)
                    if (!src.exists()) return@runCatching false
                    appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                        FileInputStream(src).use { input ->
                            input.copyTo(out, bufferSize = 64 * 1024)
                        }
                        out.flush()
                    } ?: return@runCatching false
                    true
                }.getOrDefault(false)
            }
            _uiState.update {
                it.copy(
                    snackbarMessage = if (ok) {
                        appContext.getString(R.string.toast_saved_success)
                    } else {
                        appContext.getString(R.string.toast_save_failed)
                    },
                )
            }
        }
    }

    fun deleteRecord(record: ConvertedRecordEntity) {
        if (playbackState.value.activeId == "history_${record.id}") {
            previewPlayer.stop()
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { File(record.filePath).delete() }
                repository.deleteById(record.id)
            }
            _uiState.update {
                it.copy(snackbarMessage = appContext.getString(R.string.toast_deleted))
            }
        }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun updateTrack(id: String, transform: (AudioTrackItem) -> AudioTrackItem) {
        _uiState.update { state ->
            state.copy(tracks = state.tracks.map { if (it.id == id) transform(it) else it })
        }
    }

    private fun uniqueOutputFile(baseName: String, extension: String): File {
        var candidate = File(convertedDir, "$baseName.$extension")
        var counter = 2
        while (candidate.exists()) {
            candidate = File(convertedDir, "${baseName}_$counter.$extension")
            counter++
        }
        return candidate
    }

    override fun onCleared() {
        previewPlayer.stop()
        conversionJob?.cancel()
        super.onCleared()
    }
}
