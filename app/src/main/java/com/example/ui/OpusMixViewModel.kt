package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.audio.AudioDecoder
import com.example.audio.AudioEncoder
import com.example.audio.AudioPreviewPlayer
import com.example.audio.FormatSupport
import com.example.audio.MultiTrackMixer
import com.example.audio.OutputFolderWriter
import com.example.audio.TrackInspector
import com.example.data.AppLanguage
import com.example.data.AppPreferences
import com.example.data.ConvertedRecordEntity
import com.example.data.ConvertedRecordRepository
import com.example.data.OpusMixDatabase
import com.example.data.ThemeMode
import com.example.data.UserPreferences
import com.example.model.AudioTrackItem
import com.example.model.BitDepthMode
import com.example.model.ChannelMode
import com.example.model.ConversionProgress
import com.example.model.ConversionStage
import com.example.model.ConversionStatus
import com.example.model.ExportSettings
import com.example.model.MergeMode
import com.example.model.OutputFormat
import com.example.model.PlaybackState
import com.example.model.SampleRateMode
import com.example.service.ConversionEvent
import com.example.service.ConversionManager
import com.example.util.LocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class ActiveConversionJob(
    val id: String,
    val fileName: String,
    val formatName: String,
    val sampleRate: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val mergeMode: String,
    val trackCount: Int,
    val sourceSummary: String,
    val stage: ConversionStage,
    val progress: Float,
    val statusDetail: String,
    val startedAtMillis: Long = System.currentTimeMillis(),
)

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

    val channelResolution: FormatSupport.ChannelResolution
        get() = FormatSupport.resolveOutputChannels(
            exportSettings.channelMode,
            activeMixTracks(),
            exportSettings.format ?: OutputFormat.M4A,
        )

    val sampleRateResolution: FormatSupport.SampleRateResolution
        get() = FormatSupport.resolveOutputSampleRate(
            exportSettings.sampleRateMode,
            exportSettings.sampleRate,
            activeMixTracks(),
            exportSettings.format ?: OutputFormat.M4A,
        )

    val bitDepthResolution: FormatSupport.BitDepthResolution
        get() = FormatSupport.resolveOutputBitDepth(
            exportSettings.bitDepthMode,
            exportSettings.pcmBitDepth,
            activeMixTracks(),
            exportSettings.format ?: OutputFormat.M4A,
        )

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
    private val appPreferences = AppPreferences(appContext)
    private val previewPlayer = AudioPreviewPlayer(viewModelScope)
    private val conversionManager = ConversionManager.getInstance(appContext)

    private val _uiState = MutableStateFlow(OpusMixUiState())
    val uiState: StateFlow<OpusMixUiState> = _uiState.asStateFlow()

    val history: StateFlow<List<ConvertedRecordEntity>> = repository.allRecords
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    val userPreferences: StateFlow<UserPreferences> = appPreferences.preferences
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = UserPreferences(),
        )

    val playbackState: StateFlow<PlaybackState> = previewPlayer.state

    val activeJobs: StateFlow<List<ActiveConversionJob>> = conversionManager.activeJobs
    val conversionEvents: SharedFlow<ConversionEvent> = conversionManager.events

    private var nextAccentIndex = 0

    private fun localizedCtx() = LocaleHelper.wrapContext(appContext, userPreferences.value.language)

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            appPreferences.setLanguage(language)
            LocaleHelper.syncPlatformLocale(appContext, language)
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            appPreferences.setThemeMode(mode)
        }
    }

    fun setPureBlackDark(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setPureBlackDark(enabled)
        }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            appPreferences.setDynamicColor(enabled)
        }
    }

    fun setDisplayScale(scale: Float) {
        viewModelScope.launch {
            appPreferences.setDisplayScale(scale)
        }
    }

    fun showSnackbar(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun setOutputFolder(treeUri: Uri) {
        viewModelScope.launch {
            val lctx = localizedCtx()
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                appContext.contentResolver.takePersistableUriPermission(treeUri, flags)
            }
            val displayName = withContext(Dispatchers.IO) {
                OutputFolderWriter.extractFolderDisplayName(appContext, treeUri)
            }
            appPreferences.setOutputFolder(treeUri.toString(), displayName)
            _uiState.update {
                it.copy(snackbarMessage = lctx.getString(R.string.toast_folder_set, displayName))
            }
        }
    }

    fun clearOutputFolder() {
        viewModelScope.launch {
            val oldUri = userPreferences.value.outputFolderUri
            if (!oldUri.isNullOrBlank()) {
                runCatching {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    appContext.contentResolver.releasePersistableUriPermission(Uri.parse(oldUri), flags)
                }
            }
            appPreferences.clearOutputFolder()
            _uiState.update {
                it.copy(snackbarMessage = localizedCtx().getString(R.string.toast_folder_cleared))
            }
        }
    }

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
                val lctx = localizedCtx()
                _uiState.update { state ->
                    val combined = state.tracks + newlyImported
                    val updatedSettings = if (state.tracks.isEmpty() && newlyImported.isNotEmpty()) {
                        val baseName = newlyImported.first().sourceFileName.substringBeforeLast('.')
                        val suffix = lctx.getString(R.string.default_merge_suffix)
                        state.exportSettings.copy(
                            outputFileName = FormatSupport.sanitizeFileName("${baseName}_$suffix"),
                        )
                    } else {
                        state.exportSettings
                    }
                    val message = if (newlyImported.isEmpty()) {
                        lctx.getString(R.string.error_no_audio_track)
                    } else {
                        lctx.getString(R.string.toast_imported_tracks, newlyImported.size)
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
        _uiState.update { state ->
            state.copy(
                tracks = remaining,
                exportSettings = if (remaining.isEmpty()) {
                    state.exportSettings.copy(format = null)
                } else {
                    state.exportSettings
                },
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            inspector.cleanupUnusedFile(current.sourcePath, remaining)
        }
    }

    fun clearAllTracks() {
        previewPlayer.stop()
        _uiState.update { state ->
            state.copy(
                tracks = emptyList(),
                exportSettings = state.exportSettings.copy(format = null),
            )
        }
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
                it.copy(snackbarMessage = localizedCtx().getString(R.string.export_device_unsupported))
            }
            return
        }
        _uiState.update { state ->
            val old = state.exportSettings
            val coercedRate = if (old.sampleRateMode == SampleRateMode.FIXED) {
                FormatSupport.coerceSampleRate(format, old.sampleRate)
            } else {
                old.sampleRate
            }
            val newBitrate = if (format.isLossless) 0 else format.defaultBitrateKbps
            val newBitDepth = if (old.bitDepthMode == BitDepthMode.FIXED && old.pcmBitDepth in format.supportedBitDepths) {
                old.pcmBitDepth
            } else {
                format.supportedBitDepths.minOrNull() ?: old.pcmBitDepth
            }
            val newChannelMode = if (old.channelMode in format.supportedChannelModes) {
                old.channelMode
            } else if (ChannelMode.FOLLOW_SOURCE in format.supportedChannelModes) {
                ChannelMode.FOLLOW_SOURCE
            } else {
                format.supportedChannelModes.firstOrNull() ?: ChannelMode.MONO
            }
            state.copy(
                exportSettings = old.copy(
                    format = format,
                    sampleRate = coercedRate,
                    channelMode = newChannelMode,
                    bitrateKbps = newBitrate,
                    pcmBitDepth = newBitDepth,
                ),
            )
        }
    }

    fun updateSampleRate(sampleRate: Int) {
        _uiState.update { state ->
            val fmt = state.exportSettings.format
            val coerced = if (fmt != null) FormatSupport.coerceSampleRate(fmt, sampleRate) else sampleRate
            state.copy(
                exportSettings = state.exportSettings.copy(
                    sampleRateMode = SampleRateMode.FIXED,
                    sampleRate = coerced,
                ),
            )
        }
    }

    fun updateSampleRateFollowSource() {
        _uiState.update { state ->
            state.copy(
                exportSettings = state.exportSettings.copy(
                    sampleRateMode = SampleRateMode.FOLLOW_SOURCE,
                ),
            )
        }
    }

    fun updateChannelMode(channelMode: ChannelMode) {
        _uiState.update { state ->
            state.copy(exportSettings = state.exportSettings.copy(channelMode = channelMode))
        }
    }

    fun updateBitrate(bitrateKbps: Int) {
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(bitrateKbps = bitrateKbps)) }
    }

    fun updateBitDepthFollowSource() {
        _uiState.update { state ->
            state.copy(
                exportSettings = state.exportSettings.copy(
                    bitDepthMode = BitDepthMode.FOLLOW_SOURCE,
                ),
            )
        }
    }

    fun updatePcmBitDepth(bitDepth: Int) {
        val safe = if (bitDepth == 24) 24 else 16
        _uiState.update {
            it.copy(
                exportSettings = it.exportSettings.copy(
                    bitDepthMode = BitDepthMode.FIXED,
                    pcmBitDepth = safe,
                ),
            )
        }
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
        val lctx = localizedCtx()
        val snapshot = _uiState.value
        val activeTracks = snapshot.activeMixTracks()
        if (snapshot.selectedCount == 0) {
            _uiState.update {
                it.copy(snackbarMessage = lctx.getString(R.string.error_no_tracks_selected))
            }
            return
        }
        if (activeTracks.isEmpty()) {
            _uiState.update {
                it.copy(snackbarMessage = lctx.getString(R.string.error_all_muted))
            }
            return
        }
        val settings = snapshot.exportSettings
        val selectedFormat = settings.format
        if (selectedFormat == null) {
            _uiState.update {
                it.copy(snackbarMessage = lctx.getString(R.string.error_no_format_selected))
            }
            return
        }
        if (!FormatSupport.isFormatSupported(selectedFormat)) {
            _uiState.update {
                it.copy(snackbarMessage = lctx.getString(R.string.export_device_unsupported))
            }
            return
        }

        val prefsSnapshot = userPreferences.value
        previewPlayer.stop()
        conversionManager.enqueue(
            activeTracks = activeTracks,
            settings = settings,
            selectedFormat = selectedFormat,
            outputFolderUri = prefsSnapshot.outputFolderUri,
            outputFolderName = prefsSnapshot.outputFolderName,
            language = prefsSnapshot.language,
        )
    }

    fun cancelJob(jobId: String) {
        conversionManager.cancelJob(jobId)
    }

    fun cancelJobs(jobIds: Collection<String>) {
        if (jobIds.isEmpty()) return
        jobIds.forEach { conversionManager.cancelJob(it) }
        val lctx = localizedCtx()
        _uiState.update {
            it.copy(snackbarMessage = lctx.getString(R.string.toast_cancelled_count, jobIds.size))
        }
    }

    fun cancelConversion() {
        conversionManager.cancelAll()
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
            val lctx = localizedCtx()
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
                        lctx.getString(R.string.toast_saved_success)
                    } else {
                        lctx.getString(R.string.toast_save_failed)
                    },
                )
            }
        }
    }

    fun deleteRecord(record: ConvertedRecordEntity, deleteFile: Boolean = false) {
        if (playbackState.value.activeId == "history_${record.id}") {
            previewPlayer.stop()
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (deleteFile && record.filePath.isNotBlank()) {
                    runCatching { File(record.filePath).delete() }
                }
                repository.deleteById(record.id)
            }
            _uiState.update {
                it.copy(snackbarMessage = localizedCtx().getString(R.string.toast_deleted))
            }
        }
    }

    fun deleteRecords(records: List<ConvertedRecordEntity>, deleteFiles: Boolean) {
        if (records.isEmpty()) return
        val idsToStop = records.mapTo(hashSetOf()) { "history_${it.id}" }
        if (playbackState.value.activeId in idsToStop) {
            previewPlayer.stop()
        }
        val count = records.size
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (deleteFiles) {
                    records.forEach { rec ->
                        if (rec.filePath.isNotBlank()) {
                            runCatching { File(rec.filePath).delete() }
                        }
                    }
                }
                repository.deleteByIds(records.map { it.id })
            }
            val lctx = localizedCtx()
            _uiState.update {
                it.copy(snackbarMessage = lctx.getString(R.string.toast_deleted_count, count))
            }
        }
    }

    fun clearTabTasks(
        tab: ConversionStatus,
        recordsInTab: List<ConvertedRecordEntity>,
        deleteFiles: Boolean,
    ) {
        val lctx = localizedCtx()
        when (tab) {
            ConversionStatus.IN_PROGRESS -> {
                conversionManager.cancelAll()
                _uiState.update {
                    it.copy(snackbarMessage = lctx.getString(R.string.toast_cleared_tasks))
                }
            }
            ConversionStatus.COMPLETED -> {
                val activeId = playbackState.value.activeId
                if (activeId != null && recordsInTab.any { "history_${it.id}" == activeId }) {
                    previewPlayer.stop()
                }
                viewModelScope.launch {
                    withContext(Dispatchers.IO) {
                        if (deleteFiles) {
                            recordsInTab.forEach { rec ->
                                if (rec.filePath.isNotBlank()) {
                                    runCatching { File(rec.filePath).delete() }
                                }
                            }
                        }
                        repository.deleteNonFailed()
                    }
                    _uiState.update {
                        it.copy(snackbarMessage = lctx.getString(R.string.toast_cleared_tasks))
                    }
                }
            }
            ConversionStatus.FAILED -> {
                viewModelScope.launch {
                    withContext(Dispatchers.IO) {
                        repository.deleteByStatus(ConversionStatus.FAILED.name)
                    }
                    _uiState.update {
                        it.copy(snackbarMessage = lctx.getString(R.string.toast_cleared_tasks))
                    }
                }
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

    override fun onCleared() {
        previewPlayer.stop()
        super.onCleared()
    }
}
