package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audio.FormatSupport
import com.example.data.ConvertedRecordEntity
import com.example.model.ConversionStage
import com.example.model.ConversionStatus
import com.example.model.PlaybackState
import com.example.ui.ActiveConversionJob
import com.example.ui.components.FormatBadge
import com.example.ui.components.TasksConfirmDeleteDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(
    activeJobs: List<ActiveConversionJob>,
    records: List<ConvertedRecordEntity>,
    playbackState: PlaybackState,
    onCancelActiveJob: (String) -> Unit,
    onCancelActiveJobs: (Set<String>) -> Unit,
    onTogglePlay: (ConvertedRecordEntity) -> Unit,
    onSeek: (Long) -> Unit,
    onStopPlayback: () -> Unit,
    onSaveToDevice: (ConvertedRecordEntity) -> Unit,
    onShare: (ConvertedRecordEntity) -> Unit,
    onDeleteRequest: (ConvertedRecordEntity) -> Unit,
    onDeleteRecords: (List<ConvertedRecordEntity>, Boolean) -> Unit,
    onClearTabTasks: (ConversionStatus, List<ConvertedRecordEntity>, Boolean) -> Unit,
    requestedTab: ConversionStatus? = null,
    onRequestedTabConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()) }
    val completedRecords = remember(records) {
        records.filter { it.status != ConversionStatus.FAILED.name }
    }
    val failedRecords = remember(records) {
        records.filter { it.status == ConversionStatus.FAILED.name }
    }

    val tabs = remember { ConversionStatus.entries }
    val initialPage = remember {
        if (activeJobs.isNotEmpty()) ConversionStatus.IN_PROGRESS.ordinal else ConversionStatus.COMPLETED.ordinal
    }
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { tabs.size })
    val coroutineScope = rememberCoroutineScope()
    val selectedTab by remember { derivedStateOf { tabs[pagerState.currentPage] } }

    val tabSpring = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        )
    }

    val selectTab: (ConversionStatus) -> Unit = { tab ->
        coroutineScope.launch {
            pagerState.animateScrollToPage(tab.ordinal, animationSpec = tabSpring)
        }
    }

    LaunchedEffect(requestedTab) {
        if (requestedTab != null) {
            pagerState.animateScrollToPage(requestedTab.ordinal, animationSpec = tabSpring)
            onRequestedTabConsumed()
        }
    }

    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedActiveIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedRecordIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showBatchConfirmDialog by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    val exitSelectionMode: () -> Unit = {
        isSelectionMode = false
        selectedActiveIds = emptySet()
        selectedRecordIds = emptySet()
    }

    LaunchedEffect(selectedTab) {
        exitSelectionMode()
    }

    LaunchedEffect(activeJobs, completedRecords, failedRecords) {
        val validActive = activeJobs.mapTo(hashSetOf()) { it.id }
        val filteredActive = selectedActiveIds.intersect(validActive)
        if (filteredActive.size != selectedActiveIds.size) {
            selectedActiveIds = filteredActive
        }
        val validRecords = (if (selectedTab == ConversionStatus.FAILED) failedRecords else completedRecords)
            .mapTo(hashSetOf()) { it.id }
        val filteredRecords = selectedRecordIds.intersect(validRecords)
        if (filteredRecords.size != selectedRecordIds.size) {
            selectedRecordIds = filteredRecords
        }
        val currentTabEmpty = when (selectedTab) {
            ConversionStatus.IN_PROGRESS -> activeJobs.isEmpty()
            ConversionStatus.COMPLETED -> completedRecords.isEmpty()
            ConversionStatus.FAILED -> failedRecords.isEmpty()
        }
        if (isSelectionMode && currentTabEmpty) {
            exitSelectionMode()
        }
    }

    val currentTabCount = when (selectedTab) {
        ConversionStatus.IN_PROGRESS -> activeJobs.size
        ConversionStatus.COMPLETED -> completedRecords.size
        ConversionStatus.FAILED -> failedRecords.size
    }
    val selectedCountInTab = when (selectedTab) {
        ConversionStatus.IN_PROGRESS -> selectedActiveIds.size
        ConversionStatus.COMPLETED, ConversionStatus.FAILED -> selectedRecordIds.size
    }
    val allSelectedInTab = currentTabCount > 0 && selectedCountInTab == currentTabCount
    val totalCount = activeJobs.size + records.size

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.nav_history),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (totalCount > 0) {
                        Text(
                            text = stringResource(R.string.label_count_suffix, totalCount),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (currentTabCount > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                if (isSelectionMode) {
                                    exitSelectionMode()
                                } else {
                                    isSelectionMode = true
                                }
                            },
                            modifier = Modifier.testTag("tasks_multi_select_toggle"),
                        ) {
                            Icon(
                                imageVector = if (isSelectionMode) Icons.Rounded.Close else Icons.Rounded.Checklist,
                                contentDescription = stringResource(
                                    if (isSelectionMode) R.string.action_done else R.string.action_multi_select,
                                ),
                                tint = if (isSelectionMode) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        IconButton(
                            onClick = { showClearConfirmDialog = true },
                            modifier = Modifier.testTag("tasks_clear_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = stringResource(R.string.action_clear_tasks),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            // Status filter tabs with continuous sliding indicator synced to HorizontalPager
            SlidingTasksTabBar(
                tabs = tabs,
                counts = listOf(activeJobs.size, completedRecords.size, failedRecords.size),
                pagerState = pagerState,
                onSelectTab = selectTab,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
            )

            // Selection action bar shown while multi-selecting
            if (isSelectionMode && currentTabCount > 0) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .testTag("tasks_selection_bar"),
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.tasks_selected_count, selectedCountInTab),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    when (selectedTab) {
                                        ConversionStatus.IN_PROGRESS -> {
                                            selectedActiveIds = if (allSelectedInTab) {
                                                emptySet()
                                            } else {
                                                activeJobs.mapTo(hashSetOf()) { it.id }
                                            }
                                        }
                                        ConversionStatus.COMPLETED -> {
                                            selectedRecordIds = if (allSelectedInTab) {
                                                emptySet()
                                            } else {
                                                completedRecords.mapTo(hashSetOf()) { it.id }
                                            }
                                        }
                                        ConversionStatus.FAILED -> {
                                            selectedRecordIds = if (allSelectedInTab) {
                                                emptySet()
                                            } else {
                                                failedRecords.mapTo(hashSetOf()) { it.id }
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("tasks_select_all_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SelectAll,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    stringResource(
                                        if (allSelectedInTab) R.string.action_clear_selection else R.string.action_select_all,
                                    ),
                                )
                            }
                            Button(
                                onClick = { showBatchConfirmDialog = true },
                                enabled = selectedCountInTab > 0,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("tasks_batch_action_button"),
                            ) {
                                Icon(
                                    imageVector = if (selectedTab == ConversionStatus.IN_PROGRESS) {
                                        Icons.Rounded.Cancel
                                    } else {
                                        Icons.Rounded.DeleteOutline
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    stringResource(
                                        if (selectedTab == ConversionStatus.IN_PROGRESS) {
                                            R.string.action_cancel_selected
                                        } else {
                                            R.string.action_delete_selected
                                        },
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("history_status_pager"),
            ) { page ->
                when (tabs[page]) {
                    ConversionStatus.IN_PROGRESS -> {
                        if (activeJobs.isEmpty()) {
                            HistoryEmptyState(
                                icon = Icons.Rounded.HourglassTop,
                                title = stringResource(R.string.history_empty_in_progress_title),
                                description = stringResource(R.string.history_empty_in_progress_desc),
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(items = activeJobs, key = { it.id }) { job ->
                                    ActiveJobCard(
                                        job = job,
                                        dateFormat = dateFormat,
                                        isSelectionMode = isSelectionMode,
                                        isSelected = job.id in selectedActiveIds,
                                        onToggleSelect = {
                                            selectedActiveIds = if (job.id in selectedActiveIds) {
                                                selectedActiveIds - job.id
                                            } else {
                                                selectedActiveIds + job.id
                                            }
                                        },
                                        onEnterSelection = {
                                            isSelectionMode = true
                                            selectedActiveIds = selectedActiveIds + job.id
                                        },
                                        onCancel = { onCancelActiveJob(job.id) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }

                    ConversionStatus.COMPLETED -> {
                        if (completedRecords.isEmpty()) {
                            HistoryEmptyState(
                                icon = Icons.Rounded.TaskAlt,
                                title = stringResource(R.string.empty_history_title),
                                description = stringResource(R.string.empty_history_desc),
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(items = completedRecords, key = { it.id }) { record ->
                                    val isActivePreview = playbackState.isHistoryFile &&
                                        playbackState.activeId == "history_${record.id}"
                                    CompletedRecordCard(
                                        record = record,
                                        activePlayback = if (isActivePreview) playbackState else null,
                                        dateFormat = dateFormat,
                                        isSelectionMode = isSelectionMode,
                                        isSelected = record.id in selectedRecordIds,
                                        onToggleSelect = {
                                            selectedRecordIds = if (record.id in selectedRecordIds) {
                                                selectedRecordIds - record.id
                                            } else {
                                                selectedRecordIds + record.id
                                            }
                                        },
                                        onEnterSelection = {
                                            isSelectionMode = true
                                            selectedRecordIds = selectedRecordIds + record.id
                                        },
                                        onTogglePlay = { onTogglePlay(record) },
                                        onSeek = onSeek,
                                        onStopPlayback = onStopPlayback,
                                        onSaveToDevice = { onSaveToDevice(record) },
                                        onShare = { onShare(record) },
                                        onDeleteRequest = { onDeleteRequest(record) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }

                    ConversionStatus.FAILED -> {
                        if (failedRecords.isEmpty()) {
                            HistoryEmptyState(
                                icon = Icons.Rounded.CheckCircleOutline,
                                title = stringResource(R.string.history_empty_failed_title),
                                description = stringResource(R.string.history_empty_failed_desc),
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(items = failedRecords, key = { it.id }) { record ->
                                    FailedRecordCard(
                                        record = record,
                                        dateFormat = dateFormat,
                                        isSelectionMode = isSelectionMode,
                                        isSelected = record.id in selectedRecordIds,
                                        onToggleSelect = {
                                            selectedRecordIds = if (record.id in selectedRecordIds) {
                                                selectedRecordIds - record.id
                                            } else {
                                                selectedRecordIds + record.id
                                            }
                                        },
                                        onEnterSelection = {
                                            isSelectionMode = true
                                            selectedRecordIds = selectedRecordIds + record.id
                                        },
                                        onDeleteRequest = { onDeleteRequest(record) },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBatchConfirmDialog) {
        when (selectedTab) {
            ConversionStatus.IN_PROGRESS -> {
                TasksConfirmDeleteDialog(
                    title = stringResource(R.string.tasks_cancel_selected_title, selectedActiveIds.size),
                    description = stringResource(R.string.tasks_cancel_selected_desc),
                    confirmLabel = stringResource(R.string.action_cancel_selected),
                    showDeleteFilesOption = false,
                    onConfirm = {
                        onCancelActiveJobs(selectedActiveIds)
                        showBatchConfirmDialog = false
                        exitSelectionMode()
                    },
                    onDismiss = { showBatchConfirmDialog = false },
                    confirmTestTag = "tasks_batch_confirm_button",
                )
            }
            ConversionStatus.COMPLETED -> {
                val chosen = completedRecords.filter { it.id in selectedRecordIds }
                TasksConfirmDeleteDialog(
                    title = stringResource(R.string.tasks_delete_selected_title, chosen.size),
                    description = stringResource(R.string.tasks_delete_selected_desc),
                    confirmLabel = stringResource(R.string.action_delete),
                    showDeleteFilesOption = true,
                    onConfirm = { deleteFiles ->
                        onDeleteRecords(chosen, deleteFiles)
                        showBatchConfirmDialog = false
                        exitSelectionMode()
                    },
                    onDismiss = { showBatchConfirmDialog = false },
                    confirmTestTag = "tasks_batch_confirm_button",
                )
            }
            ConversionStatus.FAILED -> {
                val chosen = failedRecords.filter { it.id in selectedRecordIds }
                TasksConfirmDeleteDialog(
                    title = stringResource(R.string.tasks_delete_selected_title, chosen.size),
                    description = stringResource(R.string.tasks_delete_selected_desc),
                    confirmLabel = stringResource(R.string.action_delete),
                    showDeleteFilesOption = false,
                    onConfirm = {
                        onDeleteRecords(chosen, false)
                        showBatchConfirmDialog = false
                        exitSelectionMode()
                    },
                    onDismiss = { showBatchConfirmDialog = false },
                    confirmTestTag = "tasks_batch_confirm_button",
                )
            }
        }
    }

    if (showClearConfirmDialog) {
        when (selectedTab) {
            ConversionStatus.IN_PROGRESS -> {
                TasksConfirmDeleteDialog(
                    title = stringResource(R.string.tasks_clear_in_progress_title),
                    description = stringResource(R.string.tasks_clear_in_progress_desc, activeJobs.size),
                    confirmLabel = stringResource(R.string.action_clear_tasks),
                    showDeleteFilesOption = false,
                    onConfirm = {
                        onClearTabTasks(ConversionStatus.IN_PROGRESS, emptyList(), false)
                        showClearConfirmDialog = false
                        exitSelectionMode()
                    },
                    onDismiss = { showClearConfirmDialog = false },
                    confirmTestTag = "tasks_clear_confirm_button",
                )
            }
            ConversionStatus.COMPLETED -> {
                TasksConfirmDeleteDialog(
                    title = stringResource(R.string.tasks_clear_completed_title),
                    description = stringResource(R.string.tasks_clear_completed_desc, completedRecords.size),
                    confirmLabel = stringResource(R.string.action_clear_tasks),
                    showDeleteFilesOption = true,
                    onConfirm = { deleteFiles ->
                        onClearTabTasks(ConversionStatus.COMPLETED, completedRecords, deleteFiles)
                        showClearConfirmDialog = false
                        exitSelectionMode()
                    },
                    onDismiss = { showClearConfirmDialog = false },
                    confirmTestTag = "tasks_clear_confirm_button",
                )
            }
            ConversionStatus.FAILED -> {
                TasksConfirmDeleteDialog(
                    title = stringResource(R.string.tasks_clear_failed_title),
                    description = stringResource(R.string.tasks_clear_failed_desc, failedRecords.size),
                    confirmLabel = stringResource(R.string.action_clear_tasks),
                    showDeleteFilesOption = false,
                    onConfirm = {
                        onClearTabTasks(ConversionStatus.FAILED, failedRecords, false)
                        showClearConfirmDialog = false
                        exitSelectionMode()
                    },
                    onDismiss = { showClearConfirmDialog = false },
                    confirmTestTag = "tasks_clear_confirm_button",
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ActiveJobCard(
    job: ActiveConversionJob,
    dateFormat: SimpleDateFormat,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onEnterSelection: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stageLabel = when (job.stage) {
        ConversionStage.DECODING -> stringResource(R.string.converting_stage_decode)
        ConversionStage.MIXING -> stringResource(R.string.converting_stage_mix)
        ConversionStage.ENCODING -> stringResource(R.string.converting_stage_encode)
    }
    val pct = (job.progress * 100).roundToInt().coerceIn(0, 100)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = { if (isSelectionMode) onToggleSelect() },
                onLongClick = { if (!isSelectionMode) onEnterSelection() },
            )
            .testTag("history_active_card_${job.id}"),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.5.dp,
            color = MaterialTheme.colorScheme.primary,
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                if (isSelectionMode) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelect() },
                        colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary),
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = job.fileName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FormatBadge(stringResource(R.string.history_status_in_progress), MaterialTheme.colorScheme.primary)
                        FormatBadge(job.formatName, MaterialTheme.colorScheme.secondary)
                        Text(
                            text = dateFormat.format(Date(job.startedAtMillis)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = "$pct%",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            LinearProgressIndicator(
                progress = { job.progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outline,
            )

            Text(
                text = "$stageLabel · ${job.statusDetail}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.label_tracks_merged, job.trackCount, job.sourceSummary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (!isSelectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("history_cancel_job_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cancel,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_cancel),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompletedRecordCard(
    record: ConvertedRecordEntity,
    activePlayback: PlaybackState?,
    dateFormat: SimpleDateFormat,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onEnterSelection: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onStopPlayback: () -> Unit,
    onSaveToDevice: () -> Unit,
    onShare: () -> Unit,
    onDeleteRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActivePreview = activePlayback != null
    val isPlaying = activePlayback?.isPlaying == true
    val accent = when (record.formatName) {
        "WAV", "FLAC", "AIFF" -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.primary
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = { if (isSelectionMode) onToggleSelect() },
                onLongClick = { if (!isSelectionMode) onEnterSelection() },
            )
            .testTag("history_completed_card_${record.id}"),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (isSelected || isActivePreview) 1.5.dp else 1.dp,
            color = when {
                isSelected -> MaterialTheme.colorScheme.primary
                isActivePreview -> accent
                else -> MaterialTheme.colorScheme.outline
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isSelectionMode) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelect() },
                        colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = record.fileName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FormatBadge(record.formatName, accent)
                        FormatBadge(record.mergeMode, MaterialTheme.colorScheme.tertiary)
                        Text(
                            text = dateFormat.format(Date(record.createdAtMillis)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }

            Text(
                text = buildString {
                    append(FormatSupport.formatDuration(record.durationMs))
                    append(" · ")
                    append(FormatSupport.formatFileSize(record.fileSizeBytes))
                    append(" · ")
                    append(FormatSupport.formatSampleRate(record.sampleRate))
                    append(" · ")
                    append("${record.channels}ch")
                    if (record.bitrateKbps > 0) {
                        append(" · ${record.bitrateKbps}k")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.label_tracks_merged, record.trackCount, record.sourceSummary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!record.savedFolderName.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.history_saved_folder_prefix, record.savedFolderName),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!isSelectionMode) {
                var lastPlayback by remember { mutableStateOf<PlaybackState?>(null) }
                if (activePlayback != null) {
                    lastPlayback = activePlayback
                }
                AnimatedVisibility(
                    visible = activePlayback != null,
                    enter = expandVertically(animationSpec = tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                    exit = shrinkVertically(animationSpec = tween(160, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                ) {
                    val shown = activePlayback ?: lastPlayback
                    if (shown != null) {
                        val safeDuration = shown.durationMs.coerceAtLeast(1L)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("history_inline_player_${record.id}"),
                        ) {
                            Column(
                                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${FormatSupport.formatDuration(shown.positionMs)} / ${FormatSupport.formatDuration(shown.durationMs)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    IconButton(
                                        onClick = onStopPlayback,
                                        modifier = Modifier.testTag("history_stop_${record.id}"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Stop,
                                            contentDescription = stringResource(R.string.action_stop),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (shown.durationMs > 0L) {
                                    Slider(
                                        value = shown.positionMs.toFloat().coerceIn(0f, safeDuration.toFloat()),
                                        onValueChange = { onSeek(it.toLong()) },
                                        valueRange = 0f..safeDuration.toFloat(),
                                        colors = SliderDefaults.colors(
                                            thumbColor = accent,
                                            activeTrackColor = accent,
                                            inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(end = 8.dp)
                                            .testTag("history_seek_${record.id}"),
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onTogglePlay,
                        modifier = Modifier.testTag("history_play_${record.id}"),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) {
                                stringResource(R.string.action_pause)
                            } else {
                                stringResource(R.string.action_play)
                            },
                            tint = if (isActivePreview) accent else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(
                        onClick = onSaveToDevice,
                        modifier = Modifier.testTag("history_save_${record.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = stringResource(R.string.action_save_to_device),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(
                        onClick = onShare,
                        modifier = Modifier.testTag("history_share_${record.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = stringResource(R.string.action_share),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    IconButton(
                        onClick = onDeleteRequest,
                        modifier = Modifier.testTag("history_delete_${record.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.action_delete),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FailedRecordCard(
    record: ConvertedRecordEntity,
    dateFormat: SimpleDateFormat,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onEnterSelection: () -> Unit,
    onDeleteRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = { if (isSelectionMode) onToggleSelect() },
                onLongClick = { if (!isSelectionMode) onEnterSelection() },
            )
            .testTag("history_failed_card_${record.id}"),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.error.copy(alpha = 0.55f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isSelectionMode) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelect() },
                        colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.error),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = record.fileName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FormatBadge(stringResource(R.string.history_status_failed), MaterialTheme.colorScheme.error)
                        FormatBadge(record.formatName, MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = dateFormat.format(Date(record.createdAtMillis)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (!record.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.history_failed_reason, record.errorMessage),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.label_tracks_merged, record.trackCount, record.sourceSummary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (!isSelectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    IconButton(
                        onClick = onDeleteRequest,
                        modifier = Modifier.testTag("history_delete_${record.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.action_delete),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SlidingTasksTabBar(
    tabs: List<ConversionStatus>,
    counts: List<Int>,
    pagerState: PagerState,
    onSelectTab: (ConversionStatus) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val bgPalette = listOf(
        MaterialTheme.colorScheme.primaryContainer,
        MaterialTheme.colorScheme.secondaryContainer,
        MaterialTheme.colorScheme.errorContainer,
    )
    val borderPalette = listOf(
        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f),
        MaterialTheme.colorScheme.error.copy(alpha = 0.5f),
    )
    val activeContentPalette = listOf(
        MaterialTheme.colorScheme.onPrimaryContainer,
        MaterialTheme.colorScheme.onSecondaryContainer,
        MaterialTheme.colorScheme.onErrorContainer,
    )
    val badgeAccentPalette = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.secondary,
        MaterialTheme.colorScheme.error,
    )
    val unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
    val unselectedBadgeBg = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)

    val maxPageIndex = (tabs.size - 1).coerceAtLeast(0)
    val pagePosition = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
        .coerceIn(0f, maxPageIndex.toFloat())
    val segIndex = if (tabs.size >= 2) floor(pagePosition).toInt().coerceIn(0, tabs.size - 2) else 0
    val segFraction = (pagePosition - segIndex).coerceIn(0f, 1f)
    val indicatorBg = lerp(bgPalette[segIndex], bgPalette[(segIndex + 1).coerceAtMost(bgPalette.lastIndex)], segFraction)
    val indicatorBorder = lerp(borderPalette[segIndex], borderPalette[(segIndex + 1).coerceAtMost(borderPalette.lastIndex)], segFraction)

    Surface(
        modifier = modifier.testTag("history_sliding_tab_bar"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp)
                .height(48.dp),
        ) {
            val tabWidthDp = maxWidth / tabs.size
            val tabWidthPx = with(density) { tabWidthDp.toPx() }

            // Continuously gliding indicator pill synced 1:1 with HorizontalPager drag offset
            Box(
                modifier = Modifier
                    .width(tabWidthDp)
                    .fillMaxHeight()
                    .graphicsLayer {
                        translationX = pagePosition * tabWidthPx
                    }
                    .clip(RoundedCornerShape(12.dp))
                    .background(indicatorBg)
                    .border(
                        width = 1.dp,
                        color = indicatorBorder,
                        shape = RoundedCornerShape(12.dp),
                    ),
            )

            // Tab labels and count badges with smooth focus interpolation
            Row(modifier = Modifier.fillMaxSize()) {
                tabs.forEachIndexed { index, status ->
                    val (labelRes, tag) = when (status) {
                        ConversionStatus.IN_PROGRESS -> R.string.history_tab_in_progress to "history_tab_in_progress"
                        ConversionStatus.COMPLETED -> R.string.history_tab_completed to "history_tab_completed"
                        ConversionStatus.FAILED -> R.string.history_tab_failed to "history_tab_failed"
                    }
                    val activeAmount = (1f - abs(pagePosition - index)).coerceIn(0f, 1f)
                    val labelColor = lerp(unselectedContentColor, activeContentPalette[index], activeAmount)
                    val badgeBg = lerp(unselectedBadgeBg, badgeAccentPalette[index].copy(alpha = 0.2f), activeAmount)
                    val badgeTextColor = lerp(unselectedContentColor, badgeAccentPalette[index], activeAmount)
                    val isCurrent = pagerState.currentPage == index
                    val count = counts.getOrElse(index) { 0 }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(
                                role = Role.Tab,
                                onClick = { onSelectTab(status) },
                            )
                            .semantics { selected = isCurrent }
                            .testTag(tag),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 6.dp),
                        ) {
                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (activeAmount > 0.5f) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = labelColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(badgeBg)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (count > 99) "99+" else count.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = badgeTextColor,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

