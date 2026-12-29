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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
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
import androidx.compose.ui.platform.LocalContext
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
import com.example.ui.components.RenameTrackDialog
import com.example.ui.screens.ExportScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.MixerScreen
import com.example.ui.theme.OpusMixTheme
import java.io.File

private enum class StudioTab(
    val routeId: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    MIXER("mixer", R.string.nav_mixer, Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq),
    EXPORT("export", R.string.nav_export, Icons.Rounded.Tune, Icons.Outlined.Tune),
    HISTORY("history", R.string.nav_history, Icons.Rounded.History, Icons.Outlined.History),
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
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(StudioTab.MIXER) }
    var renameTarget by remember { mutableStateOf<AudioTrackItem?>(null) }
    var deleteTarget by remember { mutableStateOf<ConvertedRecordEntity?>(null) }
    var pendingSaveRecord by remember { mutableStateOf<ConvertedRecordEntity?>(null) }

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
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = record.mimeType
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, record.fileName))
            }
        }
    }

    val importMimeTypes = remember {
        arrayOf("audio/*", "application/ogg", "video/webm", "video/x-matroska", "application/octet-stream")
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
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
                                        historyCount = history.size,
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
                    .padding(innerPadding),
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
                                        historyCount = history.size,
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

                Box(modifier = Modifier.weight(1f)) {
                    when (currentTab) {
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
                            onSampleRateChange = viewModel::updateSampleRate,
                            onChannelsChange = viewModel::updateChannels,
                            onBitrateChange = viewModel::updateBitrate,
                            onSoftLimiterChange = viewModel::updateSoftLimiter,
                            onNormalizeChange = viewModel::updateNormalize,
                            onFileNameChange = viewModel::updateOutputFileName,
                            onStartConversion = viewModel::startConversion,
                        )

                        StudioTab.HISTORY -> HistoryScreen(
                            records = history,
                            playbackState = playbackState,
                            onTogglePlay = viewModel::toggleHistoryPlayback,
                            onSeek = viewModel::seekPlayback,
                            onStopPlayback = viewModel::stopPlayback,
                            onSaveToDevice = launchSaveToDevice,
                            onShare = shareRecord,
                            onDeleteRequest = { deleteTarget = it },
                        )
                    }
                }
            }
        }
    }

    // Dialogs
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
                currentTab = StudioTab.HISTORY
            },
            onDismiss = viewModel::dismissConversionResult,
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
        StudioTab.HISTORY -> historyCount
        StudioTab.EXPORT -> 0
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
