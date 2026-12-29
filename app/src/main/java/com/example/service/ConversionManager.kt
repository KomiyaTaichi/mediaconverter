package com.example.service

import android.content.Context
import android.net.Uri
import com.example.R
import com.example.audio.AudioDecoder
import com.example.audio.AudioEncoder
import com.example.audio.FfmpegEngine
import com.example.audio.FormatSupport
import com.example.audio.MultiTrackMixer
import com.example.audio.OutputFolderWriter
import com.example.data.AppLanguage
import com.example.data.ConvertedRecordEntity
import com.example.data.ConvertedRecordRepository
import com.example.data.OpusMixDatabase
import com.example.model.AudioTrackItem
import com.example.model.ConversionStage
import com.example.model.ConversionStatus
import com.example.model.ExportSettings
import com.example.model.MergeMode
import com.example.model.OutputFormat
import com.example.ui.ActiveConversionJob
import com.example.util.LocaleHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

sealed class ConversionEvent {
    data class Queued(val jobId: String, val fileName: String, val message: String) : ConversionEvent()
    data class Completed(val record: ConvertedRecordEntity, val message: String, val folderSaveFailed: Boolean) : ConversionEvent()
    data class Failed(val fileName: String, val message: String) : ConversionEvent()
    data class Cancelled(val jobId: String, val message: String) : ConversionEvent()
}

/**
 * Application-scoped conversion queue manager running jobs on a dedicated [SupervisorJob]
 * scope backed by the full 32-bit float audio pipeline and [ConversionService].
 */
class ConversionManager private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repository = ConvertedRecordRepository(
        OpusMixDatabase.getInstance(appContext).convertedRecordDao(),
    )
    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val fileNameMutex = Mutex()
    private val notifCounter = AtomicInteger(3000)

    private val _activeJobs = MutableStateFlow<List<ActiveConversionJob>>(emptyList())
    val activeJobs: StateFlow<List<ActiveConversionJob>> = _activeJobs.asStateFlow()

    private val _events = MutableSharedFlow<ConversionEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<ConversionEvent> = _events.asSharedFlow()

    @Volatile
    private var lastNotifTimeMs = 0L

    private val convertedDir: File
        get() = File(appContext.filesDir, "converted").apply { mkdirs() }

    private val workDir: File
        get() = File(appContext.cacheDir, "audio_work").apply { mkdirs() }

    fun enqueue(
        activeTracks: List<AudioTrackItem>,
        settings: ExportSettings,
        selectedFormat: OutputFormat,
        outputFolderUri: String?,
        outputFolderName: String?,
        language: AppLanguage,
    ): String {
        val lctx = LocaleHelper.wrapContext(appContext, language)
        val jobId = UUID.randomUUID().toString()
        val safeRate = FormatSupport.resolveOutputSampleRate(
            settings.sampleRateMode,
            settings.sampleRate,
            activeTracks,
            selectedFormat,
        ).resolvedSampleRate
        val safeChannels = FormatSupport.resolveOutputChannels(
            settings.channelMode,
            activeTracks,
            selectedFormat,
        ).resolvedChannels
        val channelLayout = FormatSupport.channelLayoutNameFor(
            channels = safeChannels,
            mode = settings.channelMode,
            format = selectedFormat,
        )
        val safeBitDepth = FormatSupport.resolveOutputBitDepth(
            settings.bitDepthMode,
            settings.pcmBitDepth,
            activeTracks,
            selectedFormat,
        ).resolvedBitDepth
        val fallbackName = lctx.getString(R.string.default_output_filename)
        val safeBaseName = FormatSupport.sanitizeFileName(settings.outputFileName, fallback = fallbackName)
        val mergeModeLabel = if (settings.mergeMode == MergeMode.OVERLAY) {
            lctx.getString(R.string.merge_mode_overlay)
        } else {
            lctx.getString(R.string.merge_mode_concat)
        }
        val previewTracks = activeTracks.take(3).joinToString("、") { it.displayName }
        val sourceSummary = if (activeTracks.size > 3) {
            lctx.getString(R.string.label_more_tracks, previewTracks, activeTracks.size)
        } else {
            previewTracks
        }
        val effectiveBitrate = if (selectedFormat.isLossless) {
            FormatSupport.losslessBitrateKbps(safeRate, safeChannels, safeBitDepth)
        } else {
            settings.bitrateKbps
        }
        val initialFileName = "$safeBaseName.${selectedFormat.extension}"

        val initialJob = ActiveConversionJob(
            id = jobId,
            fileName = initialFileName,
            formatName = selectedFormat.shortLabel,
            sampleRate = safeRate,
            channels = safeChannels,
            bitrateKbps = effectiveBitrate,
            mergeMode = mergeModeLabel,
            trackCount = activeTracks.size,
            sourceSummary = sourceSummary,
            stage = ConversionStage.DECODING,
            progress = 0f,
            statusDetail = "1/${activeTracks.size}",
        )
        _activeJobs.update { listOf(initialJob) + it }
        pushServiceProgress(lctx, force = true, detail = initialFileName)
        _events.tryEmit(
            ConversionEvent.Queued(
                jobId = jobId,
                fileName = initialFileName,
                message = lctx.getString(R.string.toast_task_queued, initialFileName),
            ),
        )

        val job = scope.launch {
            val tempFiles = mutableListOf<File>()
            var outputFile: File? = null
            var folderSaveFailed = false
            var resolvedFileName = initialFileName
            try {
                val targetFile = fileNameMutex.withLock {
                    uniqueOutputFile(safeBaseName, selectedFormat.extension).also {
                        it.parentFile?.mkdirs()
                        it.createNewFile() // Reserve filename atomically across concurrent jobs
                    }
                }
                outputFile = targetFile
                resolvedFileName = targetFile.name
                _activeJobs.update { list ->
                    list.map { j -> if (j.id == jobId) j.copy(fileName = resolvedFileName) else j }
                }

                val totalTracks = activeTracks.size
                val canDirectLossless = selectedFormat.isLossless &&
                    totalTracks == 1 &&
                    !settings.enableSoftLimiter &&
                    !settings.enableNormalize &&
                    activeTracks[0].gain == 1f &&
                    activeTracks[0].pan == 0f &&
                    activeTracks[0].offsetMs == 0L &&
                    FfmpegEngine.isAvailable()

                val encodeDetail = if (selectedFormat.supportedBitDepths.isNotEmpty()) {
                    "${selectedFormat.displayName} · ${FormatSupport.formatSampleRate(safeRate)} · ${safeBitDepth}-bit"
                } else {
                    "${selectedFormat.displayName} · ${FormatSupport.formatSampleRate(safeRate)}"
                }

                var outputDurationMs = 0L
                var usedDirectLossless = false
                if (canDirectLossless) {
                    updateJobProgress(
                        jobId = jobId,
                        lctx = lctx,
                        stage = ConversionStage.ENCODING,
                        progress = 0f,
                        detail = encodeDetail,
                    )
                    val track = activeTracks[0]
                    usedDirectLossless = FfmpegEngine.encodeDirectLosslessFromSource(
                        track = track,
                        outputFile = targetFile,
                        format = selectedFormat,
                        targetSampleRate = safeRate,
                        targetChannels = safeChannels,
                        targetBitDepth = safeBitDepth,
                        channelLayout = channelLayout,
                        onProgress = { p ->
                            updateJobProgress(
                                jobId = jobId,
                                lctx = lctx,
                                stage = ConversionStage.ENCODING,
                                progress = p,
                                detail = encodeDetail,
                            )
                        },
                    )
                    if (usedDirectLossless) {
                        outputDurationMs = track.durationMs
                    }
                }

                if (!usedDirectLossless) {
                    val decodedSources = mutableListOf<MultiTrackMixer.TrackPcmSource>()
                    var anyHighBitSource = false
                    var anyResampled = false

                    // Stage 1: Decode each active track to full 32-bit IEEE float LE PCM
                    activeTracks.forEachIndexed { idx, track ->
                        val pcmFile = File(workDir, "dec_${UUID.randomUUID()}.f32")
                        tempFiles.add(pcmFile)
                        updateJobProgress(
                            jobId = jobId,
                            lctx = lctx,
                            stage = ConversionStage.DECODING,
                            progress = idx.toFloat() / totalTracks,
                            detail = "${idx + 1}/$totalTracks · ${track.displayName}",
                        )
                        val info = AudioDecoder.decodeTrackToFloatPcm(
                            track = track,
                            outputFloatFile = pcmFile,
                            targetSampleRate = safeRate,
                            targetChannels = safeChannels,
                            onProgress = { p ->
                                updateJobProgress(
                                    jobId = jobId,
                                    lctx = lctx,
                                    stage = ConversionStage.DECODING,
                                    progress = (idx + p) / totalTracks,
                                    detail = "${idx + 1}/$totalTracks · ${track.displayName}",
                                )
                            },
                        )
                        if (info.sourceBitDepth > 16) anyHighBitSource = true
                        if (track.sampleRate != safeRate || track.channelCount != safeChannels) {
                            anyResampled = true
                        }
                        if (info.frameCount > 0L) {
                            decodedSources.add(
                                MultiTrackMixer.TrackPcmSource(
                                    track = track,
                                    pcmFile = info.pcmFile,
                                    frameCount = info.frameCount,
                                    isFloatPcm = true,
                                ),
                            )
                        }
                    }

                    if (decodedSources.isEmpty()) {
                        throw IllegalStateException(lctx.getString(R.string.error_decode_empty))
                    }

                    // Stage 2: Mix & master in 32-bit IEEE float with C¹ smooth soft limiter
                    val mixedFloatFile = File(workDir, "mix_${UUID.randomUUID()}.f32")
                    tempFiles.add(mixedFloatFile)
                    updateJobProgress(
                        jobId = jobId,
                        lctx = lctx,
                        stage = ConversionStage.MIXING,
                        progress = 0f,
                        detail = if (settings.mergeMode == MergeMode.OVERLAY) {
                            lctx.getString(R.string.status_mixing_overlay, decodedSources.size)
                        } else {
                            lctx.getString(R.string.status_mixing_concat, decodedSources.size)
                        },
                    )
                    val mixResult = MultiTrackMixer.mixFloat(
                        sources = decodedSources,
                        outputFloatFile = mixedFloatFile,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        mergeMode = settings.mergeMode,
                        enableSoftLimiter = settings.enableSoftLimiter,
                        enableNormalize = settings.enableNormalize,
                        onProgress = { p ->
                            updateJobProgress(
                                jobId = jobId,
                                lctx = lctx,
                                stage = ConversionStage.MIXING,
                                progress = p,
                                detail = lctx.getString(R.string.status_mixing_float, decodedSources.size),
                            )
                        },
                    )

                    if (mixResult.totalFrames <= 0L) {
                        throw IllegalStateException(lctx.getString(R.string.error_mix_empty))
                    }
                    outputDurationMs = mixResult.durationMs

                    // Stage 3: Encode from 32-bit float (true 24-bit lossless, float->LAME MP3, TPDF-dithered 16-bit)
                    updateJobProgress(
                        jobId = jobId,
                        lctx = lctx,
                        stage = ConversionStage.ENCODING,
                        progress = 0f,
                        detail = encodeDetail,
                    )
                    val applyDither = mixResult.dspModified || anyHighBitSource || anyResampled
                    AudioEncoder.encodeFromFloat(
                        floatPcmFile = mixResult.mixedPcmFile,
                        outputFile = targetFile,
                        format = selectedFormat,
                        sampleRate = safeRate,
                        channels = safeChannels,
                        bitrateKbps = if (selectedFormat.isLossless) 0 else settings.bitrateKbps,
                        pcmBitDepth = safeBitDepth,
                        applyDitherFor16Bit = applyDither,
                        channelLayout = channelLayout,
                        onProgress = { p ->
                            updateJobProgress(
                                jobId = jobId,
                                lctx = lctx,
                                stage = ConversionStage.ENCODING,
                                progress = p,
                                detail = encodeDetail,
                            )
                        },
                    )
                }

                // Stage 4: Auto-copy to unified output folder if configured
                var savedFolderName: String? = null
                var savedDocUri: String? = null
                if (!outputFolderUri.isNullOrBlank()) {
                    val copyRes = OutputFolderWriter.copyFileIntoFolder(
                        context = appContext,
                        treeUri = Uri.parse(outputFolderUri),
                        sourceFile = targetFile,
                        desiredFileName = targetFile.name,
                        mimeType = selectedFormat.mimeType,
                    )
                    if (copyRes != null) {
                        savedFolderName = outputFolderName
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
                    durationMs = outputDurationMs,
                    sampleRate = safeRate,
                    channels = safeChannels,
                    bitrateKbps = if (selectedFormat.isLossless) 0 else settings.bitrateKbps,
                    mergeMode = mergeModeLabel,
                    trackCount = activeTracks.size,
                    sourceSummary = sourceSummary,
                    createdAtMillis = System.currentTimeMillis(),
                    savedFolderName = savedFolderName,
                    savedDocumentUri = savedDocUri,
                    status = ConversionStatus.COMPLETED.name,
                )
                val insertedRecord = repository.insert(entity)

                finishJob(jobId, lctx)
                ConversionService.notifyCompleted(lctx, targetFile.name, notifCounter.incrementAndGet())
                val msg = if (folderSaveFailed) {
                    lctx.getString(R.string.toast_folder_save_failed)
                } else {
                    lctx.getString(R.string.toast_task_completed, targetFile.name)
                }
                _events.tryEmit(
                    ConversionEvent.Completed(
                        record = insertedRecord,
                        message = msg,
                        folderSaveFailed = folderSaveFailed,
                    ),
                )
            } catch (_: CancellationException) {
                outputFile?.delete()
                finishJob(jobId, lctx)
                _events.tryEmit(
                    ConversionEvent.Cancelled(
                        jobId = jobId,
                        message = lctx.getString(R.string.toast_conversion_cancelled),
                    ),
                )
            } catch (e: Exception) {
                outputFile?.delete()
                val errMsg = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Unknown error"
                runCatching {
                    repository.insert(
                        ConvertedRecordEntity(
                            fileName = resolvedFileName,
                            formatName = selectedFormat.shortLabel,
                            extension = selectedFormat.extension,
                            mimeType = selectedFormat.mimeType,
                            filePath = "",
                            fileSizeBytes = 0L,
                            durationMs = 0L,
                            sampleRate = safeRate,
                            channels = safeChannels,
                            bitrateKbps = if (selectedFormat.isLossless) 0 else settings.bitrateKbps,
                            mergeMode = mergeModeLabel,
                            trackCount = activeTracks.size,
                            sourceSummary = sourceSummary,
                            createdAtMillis = System.currentTimeMillis(),
                            status = ConversionStatus.FAILED.name,
                            errorMessage = errMsg,
                        ),
                    )
                }
                finishJob(jobId, lctx)
                ConversionService.notifyFailed(lctx, resolvedFileName, errMsg, notifCounter.incrementAndGet())
                _events.tryEmit(
                    ConversionEvent.Failed(
                        fileName = resolvedFileName,
                        message = lctx.getString(R.string.error_conversion_failed, errMsg),
                    ),
                )
            } finally {
                tempFiles.forEach { runCatching { it.delete() } }
                runningJobs.remove(jobId)
            }
        }
        runningJobs[jobId] = job
        return jobId
    }

    fun cancelJob(jobId: String) {
        runningJobs.remove(jobId)?.cancel()
        _activeJobs.update { list -> list.filterNot { it.id == jobId } }
        if (_activeJobs.value.isEmpty()) {
            ConversionService.stop(appContext)
        }
    }

    fun cancelAll() {
        val snapshot = runningJobs.values.toList()
        runningJobs.clear()
        snapshot.forEach { it.cancel() }
        _activeJobs.value = emptyList()
        ConversionService.stop(appContext)
    }

    private fun updateJobProgress(
        jobId: String,
        lctx: Context,
        stage: ConversionStage,
        progress: Float,
        detail: String,
    ) {
        _activeJobs.update { list ->
            list.map { j ->
                if (j.id == jobId) j.copy(stage = stage, progress = progress, statusDetail = detail) else j
            }
        }
        pushServiceProgress(lctx, force = false, detail = detail)
    }

    private fun finishJob(jobId: String, lctx: Context) {
        _activeJobs.update { list -> list.filterNot { it.id == jobId } }
        val remaining = _activeJobs.value
        if (remaining.isEmpty()) {
            ConversionService.stop(appContext)
        } else {
            pushServiceProgress(lctx, force = true, detail = remaining.first().fileName)
        }
    }

    private fun pushServiceProgress(lctx: Context, force: Boolean, detail: String) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifTimeMs < 500L) return
        lastNotifTimeMs = now
        val jobs = _activeJobs.value
        if (jobs.isEmpty()) return
        val avgProgress = jobs.map { it.progress.coerceIn(0f, 1f) }.average().toFloat()
        ConversionService.startOrUpdateProgress(
            context = appContext,
            localizedContext = lctx,
            activeCount = jobs.size,
            overallProgress = avgProgress,
            detail = detail,
        )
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

    companion object {
        @Volatile
        private var instance: ConversionManager? = null

        fun getInstance(context: Context): ConversionManager {
            return instance ?: synchronized(this) {
                instance ?: ConversionManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
