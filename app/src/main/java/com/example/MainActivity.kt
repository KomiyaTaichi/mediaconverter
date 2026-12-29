package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.ConvertedRecordEntity
import com.example.model.AudioTrackItem
import com.example.model.ConversionStatus
import com.example.service.ConversionEvent
import com.example.service.ConversionService
import com.example.ui.OpusMixViewModel
import com.example.ui.components.DeleteRecordDialog
import com.example.ui.components.LanguagePickerDialog
import com.example.ui.components.RenameTrackDialog
import com.example.ui.screens.ExportScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.MixerScreen
import com.example.ui.screens.PROJECT_GITHUB_URL
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.OpusMixTheme
import com.example.ui.theme.resolveIsDarkTheme
import com.example.util.LocaleHelper
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val pendingTasksSubTab = MutableStateFlow<ConversionStatus?>(null)
    private val pendingIncomingUris = MutableStateFlow<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        )
        setContent {
            val viewModel: OpusMixViewModel = viewModel()
            val userPreferences by viewModel.userPreferences.collectAsStateWithLifecycle()
            val isDark = resolveIsDarkTheme(userPreferences.themeMode)

            SideEffect {
                val transparent = Color.Transparent.toArgb()
                val style = if (isDark) {
                    SystemBarStyle.dark(transparent)
                } else {
                    SystemBarStyle.light(transparent, transparent)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }

            OpusMixTheme(
                themeMode = userPreferences.themeMode,
                usePureBlackDark = userPreferences.usePureBlackDark,
                useDynamicColor = userPreferences.useDynamicColor,
            ) {
                val pendingTab by pendingTasksSubTab.collectAsStateWithLifecycle()
                val incomingUris by pendingIncomingUris.collectAsStateWithLifecycle()
                OpusMixApp(
                    viewModel = viewModel,
                    notificationTasksTab = pendingTab,
                    onNotificationTasksTabConsumed = { pendingTasksSubTab.value = null },
                    incomingUris = incomingUris,
                    onIncomingUrisConsumed = { pendingIncomingUris.value = emptyList() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(ConversionService.EXTRA_OPEN_TASKS_TAB, false)) {
            val sub = intent.getStringExtra(ConversionService.EXTRA_TASKS_SUB_TAB)
            pendingTasksSubTab.value = runCatching {
                ConversionStatus.valueOf(sub ?: ConversionStatus.IN_PROGRESS.name)
            }.getOrDefault(ConversionStatus.IN_PROGRESS)
            intent.removeExtra(ConversionService.EXTRA_OPEN_TASKS_TAB)
        }

        val extractedUris = extractSharedOrViewedUris(intent)
        if (extractedUris.isNotEmpty()) {
            pendingIncomingUris.value = extractedUris
            // Clear action so process recreation/rotation won't re-import the same file
            intent.action = Intent.ACTION_MAIN
            intent.data = null
            intent.removeExtra(Intent.EXTRA_STREAM)
            intent.clipData = null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSharedOrViewedUris(intent: Intent): List<Uri> {
        val uris = linkedSetOf<Uri>()
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                intent.data?.let { uris.add(it) }
                collectClipDataUris(intent, uris)
            }
            Intent.ACTION_SEND -> {
                val single: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                single?.let { uris.add(it) }
                collectClipDataUris(intent, uris)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val multiple: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                multiple?.let { uris.addAll(it) }
                collectClipDataUris(intent, uris)
            }
        }
        return uris.filter { it.scheme == "content" || it.scheme == "file" }
    }

    private fun collectClipDataUris(intent: Intent, target: MutableSet<Uri>) {
        val clip = intent.clipData ?: return
        for (i in 0 until clip.itemCount) {
            clip.getItemAt(i)?.uri?.let { target.add(it) }
        }
    }
}

@Composable
fun OpusMixApp(
    viewModel: OpusMixViewModel = viewModel(),
    notificationTasksTab: ConversionStatus? = null,
    onNotificationTasksTabConsumed: () -> Unit = {},
    incomingUris: List<Uri> = emptyList(),
    onIncomingUrisConsumed: () -> Unit = {},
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
    var requestedTasksTab by remember { mutableStateOf<ConversionStatus?>(null) }
    var renameTarget by remember { mutableStateOf<AudioTrackItem?>(null) }
    var deleteTarget by remember { mutableStateOf<ConvertedRecordEntity?>(null) }
    var pendingSaveRecord by remember { mutableStateOf<ConvertedRecordEntity?>(null) }
    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }
    var hasPromptedNotifications by rememberSaveable { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        // Proceed regardless of whether notification permission was granted or denied
    }

    val startConversionWithNotifPrompt: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasPromptedNotifications) {
            val granted = ContextCompat.checkSelfPermission(
                baseContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                hasPromptedNotifications = true
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        viewModel.startConversion()
    }

    LaunchedEffect(notificationTasksTab) {
        if (notificationTasksTab != null) {
            currentTab = StudioTab.TASKS
            requestedTasksTab = notificationTasksTab
            onNotificationTasksTabConsumed()
        }
    }

    LaunchedEffect(incomingUris) {
        if (incomingUris.isNotEmpty()) {
            currentTab = StudioTab.MIXER
            viewModel.importUris(incomingUris)
            onIncomingUrisConsumed()
        }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    LaunchedEffect(viewModel, localizedContext) {
        viewModel.conversionEvents.collect { event ->
            val actionLabel = localizedContext.getString(R.string.action_view_tasks)
            when (event) {
                is ConversionEvent.Queued -> {
                    val result = snackbarHostState.showSnackbar(
                        message = event.message,
                        actionLabel = actionLabel,
                        duration = SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        currentTab = StudioTab.TASKS
                        requestedTasksTab = ConversionStatus.IN_PROGRESS
                    }
                }
                is ConversionEvent.Completed -> {
                    val result = snackbarHostState.showSnackbar(
                        message = event.message,
                        actionLabel = actionLabel,
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        currentTab = StudioTab.TASKS
                        requestedTasksTab = ConversionStatus.COMPLETED
                    }
                }
                is ConversionEvent.Failed -> {
                    val result = snackbarHostState.showSnackbar(
                        message = event.message,
                        actionLabel = actionLabel,
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        currentTab = StudioTab.TASKS
                        requestedTasksTab = ConversionStatus.FAILED
                    }
                }
                is ConversionEvent.Cancelled -> {
                    snackbarHostState.showSnackbar(event.message)
                }
            }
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

    val openProjectLink: () -> Unit = {
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_GITHUB_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            baseContext.startActivity(intent)
        }.isSuccess
        if (!opened) {
            viewModel.showSnackbar(localizedContext.getString(R.string.settings_project_open_failed))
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
                                            activeJobCount = activeJobs.size,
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
                                            activeJobCount = activeJobs.size,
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
                                onStartConversion = startConversionWithNotifPrompt,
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
                                onStartConversion = startConversionWithNotifPrompt,
                            )

                            StudioTab.TASKS -> HistoryScreen(
                                activeJobs = activeJobs,
                                records = history,
                                playbackState = playbackState,
                                onCancelActiveJob = viewModel::cancelJob,
                                onTogglePlay = viewModel::toggleHistoryPlayback,
                                onSeek = viewModel::seekPlayback,
                                onStopPlayback = viewModel::stopPlayback,
                                onSaveToDevice = launchSaveToDevice,
                                onShare = shareRecord,
                                onDeleteRequest = { deleteTarget = it },
                                requestedTab = requestedTasksTab,
                                onRequestedTabConsumed = { requestedTasksTab = null },
                            )

                            StudioTab.SETTINGS -> SettingsScreen(
                                userPreferences = userPreferences,
                                onChooseOutputFolder = { openOutputFolderLauncher.launch(null) },
                                onClearOutputFolder = viewModel::clearOutputFolder,
                                onOpenLanguagePicker = { showLanguagePicker = true },
                                onThemeModeChange = viewModel::setThemeMode,
                                onPureBlackDarkChange = viewModel::setPureBlackDark,
                                onDynamicColorChange = viewModel::setDynamicColor,
                                onOpenProjectLink = openProjectLink,
                            )
                        }
                    }
                }
            }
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
    activeJobCount: Int,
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
                    containerColor = if (tab == StudioTab.TASKS && activeJobCount > 0) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    contentColor = if (tab == StudioTab.TASKS && activeJobCount > 0) {
                        MaterialTheme.colorScheme.onSecondary
                    } else {
                        MaterialTheme.colorScheme.onPrimary
                    },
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
