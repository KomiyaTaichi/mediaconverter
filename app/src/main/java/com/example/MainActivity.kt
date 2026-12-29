package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.ConvertedRecordEntity
import com.example.model.AudioTrackItem
import com.example.ui.OpusMixViewModel
import com.example.ui.components.ConversionCompleteDialog
import com.example.ui.components.ConversionProgressDialog
import com.example.ui.components.DeleteRecordDialog
import com.example.ui.components.LanguagePickerDialog
import com.example.ui.components.RenameTrackDialog
import com.example.ui.screens.ExportScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.MixerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.OpusMixTheme
import com.example.util.LocaleHelper
import java.io.File

private enum class StudioTab(
    val routeId: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    MIXER("mixer", R.string.nav_mixer, Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq),
    EXPORT("export", R.string.nav_export, Icons.Rounded.Tune, Icons.Outlined.Tune),
    TASKS("tasks", R.string.nav_history, Icons.Rounded.TaskAlt, Icons.Outlined.TaskAlt),
    SETTINGS("settings", R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        )
        setContent {
            OpusMixTheme {
                OpusMixApp()
            }
        }
    }
}

@Composable
fun OpusMixApp(
    viewModel: OpusMixViewModel = viewModel(),
) {
    val baseContext = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val activeJobs by viewModel.activeJobs.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val userPreferences by viewModel.userPreferences.collectAsStateWithLifecycle()

    val localizedContext = remember(baseContext, userPreferences.language) {
        LocaleHelper.wrapContext(baseContext, userPreferences.language)
    }

    var currentTab by rememberSaveable { mutableStateOf(StudioTab.MIXER) }
    var renameTarget by remember { mutableStateOf<AudioTrackItem?>(null) }
    var deleteTarget by remember { mutableStateOf<ConvertedRecordEntity?>(null) }
    var pendingSaveRecord by remember { mutableStateOf<ConvertedRecordEntity?>(null) }
    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    // Back handler on secondary tabs returns to Mixer
    BackHandler(enabled = currentTab != StudioTab.MIXER) {
        currentTab = StudioTab.MIXER
    }

    val openContainerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importUris(listOf(uri))
        }
    }

    val openMultipleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importUris(uris)
        }
    }

    val openOutputFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.setOutputFolder(treeUri)
        }
    }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val rec = pendingSaveRecord
        pendingSaveRecord = null
        if (uri != null && rec != null) {
            viewModel.saveRecordToUri(rec, uri)
        }
    }

    val launchSaveToDevice: (ConvertedRecordEntity) -> Unit = { record ->
        pendingSaveRecord = record
        saveDocumentLauncher.launch(record.fileName)
    }

    val shareRecord: (ConvertedRecordEntity) -> Unit = { record ->
        runCatching {
            val file = File(record.filePath)
            if (file.exists()) {
                val uri = FileProvider.getUriForFile(
                    baseContext,
                    "${baseContext.packageName}.fileprovider",
                    file,
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = record.mimeType
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                baseContext.startActivity(Intent.createChooser(intent, record.fileName))
            }
        }
    }

    val importMimeTypes = remember {
        arrayOf(
            "audio/*",
            "application/ogg",
            "application/x-ogg",
            "application/x-matroska",
            "video/webm",
            "video/x-matroska",
            "video/mp4",
            "video/3gpp",
            "application/octet-stream",
        )
    }

    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides localizedContext.resources.configuration,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp
            val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!useRail && !isImeVisible) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp,
                        ) {
                            StudioTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        TabIconWithBadge(
                                            tab = tab,
                                            selected = selected,
                                            trackCount = uiState.tracks.size,
                                            historyCount = activeJobs.size + history.size,
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes)) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    modifier = Modifier.testTag("nav_${tab.routeId}"),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .imePadding(),
                ) {
                    if (useRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.windowInsetsPadding(WindowInsets(0, 0, 0, 0)),
                        ) {
                            StudioTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        TabIconWithBadge(
                                            tab = tab,
                                            selected = selected,
                                            trackCount = uiState.tracks.size,
                                            historyCount = activeJobs.size + history.size,
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes)) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    modifier = Modifier.testTag("rail_${tab.routeId}"),
                                )
                            }
                        }
                    }

                    AnimatedContent(
                        targetState = currentTab,
                        modifier = Modifier.weight(1f),
                        transitionSpec = {
                            val forward = targetState.ordinal >= initialState.ordinal
                            val enter = slideInHorizontally(
                                animationSpec = tween(220, easing = FastOutSlowInEasing),
                                initialOffsetX = { width -> if (forward) width / 8 else -width / 8 },
                            ) + fadeIn(tween(180))
                            val exit = slideOutHorizontally(
                                animationSpec = tween(180, easing = FastOutSlowInEasing),
                                targetOffsetX = { width -> if (forward) -width / 10 else width / 10 },
                            ) + fadeOut(tween(140))
                            enter togetherWith exit
                        },
                        label = "studio_tab_transition",
                    ) { tab ->
                        when (tab) {
                            StudioTab.MIXER -> MixerScreen(
                                uiState = uiState,
                                playbackState = playbackState,
                                onImportContainer = { openContainerLauncher.launch(importMimeTypes) },
                                onImportMultiple = { openMultipleLauncher.launch(importMimeTypes) },
                                onToggleSelect = viewModel::toggleTrackSelection,
                                onSelectAll = viewModel::selectAllTracks,
                                onClearSelection = viewModel::clearTrackSelection,
                                onMergeModeChange = viewModel::updateMergeMode,
                                onToggleMute = viewModel::toggleMute,
                                onToggleSolo = viewModel::toggleSolo,
                                onGainChange = viewModel::updateGain,
                                onPanChange = viewModel::updatePan,
                                onOffsetChange = viewModel::updateOffsetMs,
                                onResetTrack = viewModel::resetTrackParams,
                                onRenameRequest = { renameTarget = it },
                                onMoveTrack = viewModel::moveTrack,
                                onRemoveTrack = viewModel::removeTrack,
                                onClearAllTracks = viewModel::clearAllTracks,
                                onTogglePreview = viewModel::toggleTrackPreview,
                                onStopPlayback = viewModel::stopPlayback,
                                onOpenExportSettings = { currentTab = StudioTab.EXPORT },
                                onStartConversion = viewModel::startConversion,
                            )

                            StudioTab.EXPORT -> ExportScreen(
                                uiState = uiState,
                                onFormatChange = viewModel::updateOutputFormat,
                                onSampleRateFollowSource = viewModel::updateSampleRateFollowSource,
                                onSampleRateChange = viewModel::updateSampleRate,
                                onChannelModeChange = viewModel::updateChannelMode,
                                onBitrateChange = viewModel::updateBitrate,
                                onBitDepthChange = viewModel::updatePcmBitDepth,
                                onSoftLimiterChange = viewModel::updateSoftLimiter,
                                onNormalizeChange = viewModel::updateNormalize,
                                onFileNameChange = viewModel::updateOutputFileName,
                                onImportContainer = { openContainerLauncher.launch(importMimeTypes) },
                                onImportMultiple = { openMultipleLauncher.launch(importMimeTypes) },
                                onStartConversion = viewModel::startConversion,
                            )

                            StudioTab.TASKS -> HistoryScreen(
                                activeJobs = activeJobs,
                                records = history,
                                playbackState = playbackState,
                                onCancelActiveJob = viewModel::cancelConversion,
                                onTogglePlay = viewModel::toggleHistoryPlayback,
                                onSeek = viewModel::seekPlayback,
                                onStopPlayback = viewModel::stopPlayback,
                                onSaveToDevice = launchSaveToDevice,
                                onShare = shareRecord,
                                onDeleteRequest = { deleteTarget = it },
                            )

                            StudioTab.SETTINGS -> SettingsScreen(
                                userPreferences = userPreferences,
                                onChooseOutputFolder = { openOutputFolderLauncher.launch(null) },
                                onClearOutputFolder = viewModel::clearOutputFolder,
                                onOpenLanguagePicker = { showLanguagePicker = true },
                            )
                        }
                    }
                }
            }
        }

        // Dialogs (inside CompositionLocalProvider so all strings switch instantly)
        uiState.conversionProgress?.let { progress ->
            ConversionProgressDialog(
                progress = progress,
                onCancel = viewModel::cancelConversion,
            )
        }

        uiState.conversionResult?.let { result ->
            val isResultPlaying = playbackState.activeId == "history_${result.id}" && playbackState.isPlaying
            ConversionCompleteDialog(
                record = result,
                isPlaying = isResultPlaying,
                onTogglePlay = { viewModel.toggleHistoryPlayback(result) },
                onSaveToDevice = { launchSaveToDevice(result) },
                onShare = { shareRecord(result) },
                onOpenHistory = {
                    viewModel.dismissConversionResult()
                    currentTab = StudioTab.TASKS
                },
                onDismiss = viewModel::dismissConversionResult,
            )
        }

        if (showLanguagePicker) {
            LanguagePickerDialog(
                selectedLanguage = userPreferences.language,
                onSelect = { lang ->
                    viewModel.setLanguage(lang)
                    showLanguagePicker = false
                },
                onDismiss = { showLanguagePicker = false },
            )
        }

        renameTarget?.let { target ->
            RenameTrackDialog(
                initialName = target.displayName,
                onConfirm = { newName ->
                    viewModel.renameTrack(target.id, newName)
                    renameTarget = null
                },
                onDismiss = { renameTarget = null },
            )
        }

        deleteTarget?.let { target ->
            DeleteRecordDialog(
                fileName = target.fileName,
                onConfirm = {
                    viewModel.deleteRecord(target)
                    deleteTarget = null
                },
                onDismiss = { deleteTarget = null },
            )
        }
    }
}

@Composable
private fun TabIconWithBadge(
    tab: StudioTab,
    selected: Boolean,
    trackCount: Int,
    historyCount: Int,
) {
    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
    val count = when (tab) {
        StudioTab.MIXER -> trackCount
        StudioTab.TASKS -> historyCount
        StudioTab.EXPORT, StudioTab.SETTINGS -> 0
    }
    if (count > 0) {
        BadgedBox(
            badge = {
                Badge(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Text(if (count > 99) "99+" else count.toString())
                }
            },
        ) {
            Icon(icon, contentDescription = null)
        }
    } else {
        Icon(icon, contentDescription = null)
    }
}
