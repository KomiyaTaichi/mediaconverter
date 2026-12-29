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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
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
import com.example.data.UserPreferences
import com.example.util.LocaleHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

private enum class NoticeTone { INFO, SUCCESS, ERROR }

private data class FloatingNotice(
    val id: Long,
    val message: String,
    val tone: NoticeTone,
    val targetTab: ConversionStatus? = null,
)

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

    var floatingNotice by remember { mutableStateOf<FloatingNotice?>(null) }
    var noticeCounter by remember { mutableLongStateOf(0L) }
    val showNotice: (String, NoticeTone, ConversionStatus?) -> Unit = { message, tone, targetTab ->
        noticeCounter += 1L
        floatingNotice = FloatingNotice(
            id = noticeCounter,
            message = message,
            tone = tone,
            targetTab = targetTab,
        )
    }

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

    LaunchedEffect(floatingNotice?.id) {
        val current = floatingNotice ?: return@LaunchedEffect
        val timeoutMs = when (current.tone) {
            NoticeTone.INFO -> 2200L
            NoticeTone.SUCCESS, NoticeTone.ERROR -> 3000L
        }
        delay(timeoutMs)
        if (floatingNotice?.id == current.id) {
            floatingNotice = null
        }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (msg != null) {
            showNotice(msg, NoticeTone.INFO, null)
            viewModel.consumeSnackbar()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.conversionEvents.collect { event ->
            when (event) {
                is ConversionEvent.Queued -> {
                    showNotice(event.message, NoticeTone.INFO, null)
                }
                is ConversionEvent.Completed -> {
                    val tone = if (event.folderSaveFailed) NoticeTone.INFO else NoticeTone.SUCCESS
                    showNotice(event.message, tone, ConversionStatus.COMPLETED)
                }
                is ConversionEvent.Failed -> {
                    showNotice(event.message, NoticeTone.ERROR, ConversionStatus.FAILED)
                }
                is ConversionEvent.Cancelled -> {
                    showNotice(event.message, NoticeTone.INFO, null)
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

    val baseDensity = LocalDensity.current
    val scaledDensity = remember(baseDensity, userPreferences.displayScale) {
        val factor = UserPreferences.clampDisplayScale(userPreferences.displayScale)
        Density(
            density = baseDensity.density * factor,
            fontScale = baseDensity.fontScale,
        )
    }

    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides localizedContext.resources.configuration,
        LocalDensity provides scaledDensity,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useRail = maxWidth >= 600.dp
                val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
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
                                onBitDepthFollowSource = viewModel::updateBitDepthFollowSource,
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
                                onCancelActiveJobs = viewModel::cancelJobs,
                                onTogglePlay = viewModel::toggleHistoryPlayback,
                                onSeek = viewModel::seekPlayback,
                                onStopPlayback = viewModel::stopPlayback,
                                onSaveToDevice = launchSaveToDevice,
                                onShare = shareRecord,
                                onDeleteRequest = { deleteTarget = it },
                                onDeleteRecords = viewModel::deleteRecords,
                                onClearTabTasks = viewModel::clearTabTasks,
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
                                onDisplayScaleChange = viewModel::setDisplayScale,
                                onOpenProjectLink = openProjectLink,
                            )
                        }
                    }
                }
            }
            }

            // Non-blocking translucent floating notification pill at top center;
            // touches outside the pill pass straight through to underlying controls.
            AnimatedVisibility(
                visible = floatingNotice != null,
                enter = slideInVertically(
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                    initialOffsetY = { -it },
                ) + fadeIn(tween(180)),
                exit = slideOutVertically(
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    targetOffsetY = { -it },
                ) + fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp, start = 16.dp, end = 16.dp),
            ) {
                floatingNotice?.let { notice ->
                    FloatingNoticePill(
                        notice = notice,
                        onClick = {
                            notice.targetTab?.let { targetTab ->
                                currentTab = StudioTab.TASKS
                                requestedTasksTab = targetTab
                            }
                            floatingNotice = null
                        },
                    )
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
            val hasOutputFile = target.status != ConversionStatus.FAILED.name && target.filePath.isNotBlank()
            DeleteRecordDialog(
                fileName = target.fileName,
                showDeleteFileOption = hasOutputFile,
                onConfirm = { deleteFile ->
                    viewModel.deleteRecord(target, deleteFile = deleteFile)
                    deleteTarget = null
                },
                onDismiss = { deleteTarget = null },
            )
        }
    }
}

@Composable
private fun FloatingNoticePill(
    notice: FloatingNotice,
    onClick: () -> Unit,
) {
    val accent = when (notice.tone) {
        NoticeTone.INFO -> MaterialTheme.colorScheme.primary
        NoticeTone.SUCCESS -> MaterialTheme.colorScheme.secondary
        NoticeTone.ERROR -> MaterialTheme.colorScheme.error
    }
    val icon = when (notice.tone) {
        NoticeTone.INFO -> Icons.Rounded.Info
        NoticeTone.SUCCESS -> Icons.Rounded.CheckCircle
        NoticeTone.ERROR -> Icons.Rounded.ErrorOutline
    }
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
        shadowElevation = 4.dp,
        modifier = Modifier
            .widthIn(max = 460.dp)
            .clickable(onClick = onClick)
            .testTag("floating_notice_pill"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = notice.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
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
