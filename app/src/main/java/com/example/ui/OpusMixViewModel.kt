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
import com.example.data.UserPreferences
import com.example.model.AudioTrackItem
import com.example.model.ChannelMode
import com.example.model.ConversionProgress
import com.example.model.ConversionStage
import com.example.model.ConversionStatus
import com.example.model.ExportSettings
import com.example.model.MergeMode
import com.example.model.OutputFormat
import com.example.model.PlaybackState
import com.example.model.SampleRateMode
import com.example.util.LocaleHelper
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

    private val _activeJobs = MutableStateFlow<List<ActiveConversionJob>>(emptyList())
    val activeJobs: StateFlow<List<ActiveConversionJob>> = _activeJobs.asStateFlow()

    private var conversionJob: Job? = null
    private var nextAccentIndex = 0

    private val convertedDir: File
        get() = File(appContext.filesDir, "converted").apply { mkdirs() }

    private val workDir: File
        get() = File(appContext.cacheDir, "audio_work").apply { mkdirs() }

    private fun localizedCtx() = LocaleHelper.wrapContext(appContext, userPreferences.value.language)

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            appPreferences.setLanguage(language)
            LocaleHelper.syncPlatformLocale(appContext, language)
        }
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

    fun updatePcmBitDepth(bitDepth: Int) {
        val safe = if (bitDepth == 24) 24 else 16
        _uiState.update { it.copy(exportSettings = it.exportSettings.copy(pcmBitDepth = safe)) }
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
        val jobId = UUID.randomUUID().toString()
        val safeRatePre = FormatSupport.resolveOutputSampleRate(
            settings.sampleRateMode,
            settings.sampleRate,
            activeTracks,
            selectedFormat,
        ).resolvedSampleRate
        val safeChannelsPre = FormatSupport.resolveOutputChannels(
            settings.channelMode,
            activeTracks,
            selectedFormat,
        ).resolvedChannels
        val safeBitDepth = if (selectedFormat.supportedBitDepths.contains(settings.pcmBitDepth)) {
            settings.pcmBitDepth
        } else {
            16
        }
        val fallbackNamePre = lctx.getString(R.string.default_output_filename)
        val safeBaseNamePre = FormatSupport.sanitizeFileName(settings.outputFileName, fallback = fallbackNamePre)
        val mergeModeLabel = if (settings.mergeMode == MergeMode.OVERLAY) {
            lctx.getString(R.string.merge_mode_overlay)
        } else {
            lctx.getString(R.string.merge_mode_concat)
        }
        val previewTracksPre = activeTracks.take(3).joinToString("、") { it.displayName }
        val sourceSummaryPre = if (activeTracks.size > 3) {
            lctx.getString(R.string.label_more_tracks, previewTracksPre, activeTracks.size)
        } else {
            previewTracksPre
        }
        val effectiveBitrate = if (selectedFormat.isLossless) {
            FormatSupport.losslessBitrateKbps(safeRatePre, safeChannelsPre, safeBitDepth)
        } else {
            settings.bitrateKbps
        }

        fun updateActiveJobProgress(stage: ConversionStage, progress: Float, detail: String) {
            val cp = ConversionProgress(stage = stage, progress = progress, statusDetail = detail)
            _uiState.update { it.copy(conversionProgress = cp) }
            _activeJobs.update { list ->
                list.map { j ->
                    if (j.id == jobId) j.copy(stage = stage, progress = progress, statusDetail = detail) else j
                }
            }
        }

        previewPlayer.stop()
        conversionJob?.cancel()
        _activeJobs.update {
            listOf(
                ActiveConversionJob(
                    id = jobId,
                    fileName = "$safeBaseNamePre.${selectedFormat.extension}",
                    formatName = selectedFormat.shortLabel,
                    sampleRate = safeRatePre,
                    channels = safeChannelsPre,
                    bitrateKbps = effectiveBitrate,
                    mergeMode = mergeModeLabel,
                    trackCount = activeTracks.size,
                    sourceSummary = sourceSummaryPre,
                    stage = ConversionStage.DECODING,
                    progress = 0f,
                    statusDetail = "1/${activeTracks.size}",
                ),
            ) + it
        }
        conversionJob = viewModelScope.launch {
            val tempFiles = mutableListOf<File>()
            var outputFile: File? = null
            var folderSaveFailed = false
            try {
                val safeRate = safeRatePre
                val safeChannels = safeChannelsPre
                val targetFile = uniqueOutputFile(safeBaseNamePre, selectedFormat.extension)
                outputFile = targetFile
                _activeJobs.update { list ->
                    list.map { j -> if (j.id == jobId) j.copy(fileName = targetFile.name) else j }
                }

                val resultRecord = withContext(Dispatchers.IO) {
                    val decodedSources = mutableListOf<MultiTrackMixer.TrackPcmSource>()
                    val totalTracks = activeTracks.size

                    // Stage 1: Decode each active track to normalized PCM
                    activeTracks.forEachIndexed { idx, track ->
                        val pcmFile = File(workDir, "dec_${UUID.randomUUID()}.pcm")
                        tempFiles.add(pcmFile)
                        updateActiveJobProgress(
                            stage = ConversionStage.DECODING,
                            progress = idx.toFloat() / totalTracks,
                            detail = "${idx + 1}/$totalTracks · ${track.displayName}",
                        )
                        val info = AudioDecoder.decodeTrackToPcm(
                            track = track,
                            outputPcmFile = pcmFile,
                            targetSampleRate = safeRate,
                            targetChannels = safeChannels,
                            onProgress = { p ->
                                updateActiveJobProgress(
                                    stage = ConversionStage.DECODING,
                                    progress = (idx + p) / totalTracks,
                                    detail = "${idx + 1}/$totalTracks · ${track.displayName}",
                                )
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
                        throw IllegalStateException(lctx.getString(R.string.error_decode_empty))
                    }

                    // Stage 2: Mix & master
                    val mixedPcm = File(workDir, "mix_${UUID.randomUUID()}.pcm")
                    tempFiles.add(mixedPcm)
                    updateActiveJobProgress(
                        stage = ConversionStage.MIXING,
                        progress = 0f,
                        detail = if (settings.mergeMode == MergeMode.OVERLAY) {
                            lctx.getString(R.string.status_mixing_overlay, decodedSources.size)
                        } else {
                            lctx.getString(R.string.status_mixing_concat, decodedSources.size)
                        },
                    )
                    val mixResult = MultiTrackMixer.mix(
                        sources = decodedSources,
                        outputPcmFile = mixedPcm,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        mergeMode = settings.mergeMode,
                        enableSoftLimiter = settings.enableSoftLimiter,
                        enableNormalize = settings.enableNormalize,
                        onProgress = { p ->
                            updateActiveJobProgress(
                                stage = ConversionStage.MIXING,
                                progress = p,
                                detail = lctx.getString(R.string.status_mixing_float, decodedSources.size),
                            )
                        },
                    )

                    if (mixResult.totalFrames <= 0L) {
                        throw IllegalStateException(lctx.getString(R.string.error_mix_empty))
                    }

                    // Stage 3: Encode to selected format
                    val encodeDetail = if (selectedFormat.supportedBitDepths.isNotEmpty()) {
                        "${selectedFormat.displayName} · ${FormatSupport.formatSampleRate(safeRate)} · ${safeBitDepth}-bit"
                    } else {
                        "${selectedFormat.displayName} · ${FormatSupport.formatSampleRate(safeRate)}"
                    }
                    updateActiveJobProgress(
                        stage = ConversionStage.ENCODING,
                        progress = 0f,
                        detail = encodeDetail,
                    )
                    AudioEncoder.encode(
                        pcmFile = mixResult.mixedPcmFile,
                        outputFile = targetFile,
                        format = selectedFormat,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        bitrateKbps = if (selectedFormat.isLossless) 0 else settings.bitrateKbps,
                        pcmBitDepth = safeBitDepth,
                        onProgress = { p ->
                            updateActiveJobProgress(
                                stage = ConversionStage.ENCODING,
                                progress = p,
                                detail = encodeDetail,
                            )
                        },
                    )

                    // Stage 4: Auto-copy to unified output folder if configured
                    var savedFolderName: String? = null
                    var savedDocUri: String? = null
                    val folderUriStr = prefsSnapshot.outputFolderUri
                    if (!folderUriStr.isNullOrBlank()) {
                        val copyRes = OutputFolderWriter.copyFileIntoFolder(
                            context = appContext,
                            treeUri = Uri.parse(folderUriStr),
                            sourceFile = targetFile,
                            desiredFileName = targetFile.name,
                            mimeType = selectedFormat.mimeType,
                        )
                        if (copyRes != null) {
                            savedFolderName = prefsSnapshot.outputFolderName
                            savedDocUri = copyRes.documentUri.toString()
                        } else {
                            folderSaveFailed = true
                        }
                    }

                    val entity = ConvertedRecordEntity(
                        fileName = targetFile.name,
                        formatName = selectedFormat.shortLabel,
                        extension = selectedFormat.extension,
                        mimeType = selectedFormat.mimeType,
                        filePath = targetFile.absolutePath,
                        fileSizeBytes = targetFile.length(),
                        durationMs = mixResult.durationMs,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        bitrateKbps = if (selectedFormat.isLossless) 0 else settings.bitrateKbps,
                        mergeMode = mergeModeLabel,
                        trackCount = activeTracks.size,
                        sourceSummary = sourceSummaryPre,
                        createdAtMillis = System.currentTimeMillis(),
                        savedFolderName = savedFolderName,
                        savedDocumentUri = savedDocUri,
                        status = ConversionStatus.COMPLETED.name,
                    )
                    repository.insert(entity)
                }

                _activeJobs.update { list -> list.filterNot { it.id == jobId } }
                _uiState.update {
                    it.copy(
                        conversionProgress = null,
                        conversionResult = resultRecord,
                        snackbarMessage = if (folderSaveFailed) {
                            lctx.getString(R.string.toast_folder_save_failed)
                        } else {
                            it.snackbarMessage
                        },
                    )
                }
            } catch (_: CancellationException) {
                outputFile?.delete()
                _activeJobs.update { list -> list.filterNot { it.id == jobId } }
                _uiState.update {
                    it.copy(
                        conversionProgress = null,
                        snackbarMessage = lctx.getString(R.string.toast_conversion_cancelled),
                    )
                }
            } catch (e: Exception) {
                outputFile?.delete()
                val errMsg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Unknown error"
                withContext(Dispatchers.IO) {
                    runCatching {
                        repository.insert(
                            ConvertedRecordEntity(
                                fileName = outputFile?.name ?: "$safeBaseNamePre.${selectedFormat.extension}",
                                formatName = selectedFormat.shortLabel,
                                extension = selectedFormat.extension,
                                mimeType = selectedFormat.mimeType,
                                filePath = "",
                                fileSizeBytes = 0L,
                                durationMs = 0L,
                                sampleRate = safeRatePre,
                                channels = safeChannelsPre,
                                bitrateKbps = if (selectedFormat.isLossless) 0 else settings.bitrateKbps,
                                mergeMode = mergeModeLabel,
                                trackCount = activeTracks.size,
                                sourceSummary = sourceSummaryPre,
                                createdAtMillis = System.currentTimeMillis(),
                                status = ConversionStatus.FAILED.name,
                                errorMessage = errMsg,
                            ),
                        )
                    }
                }
                _activeJobs.update { list -> list.filterNot { it.id == jobId } }
                _uiState.update {
                    it.copy(
                        conversionProgress = null,
                        snackbarMessage = lctx.getString(R.string.error_conversion_failed, errMsg),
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
        _activeJobs.value = emptyList()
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
                it.copy(snackbarMessage = localizedCtx().getString(R.string.toast_deleted))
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
