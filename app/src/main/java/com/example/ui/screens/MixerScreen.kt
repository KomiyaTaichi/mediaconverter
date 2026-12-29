package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.audio.FormatSupport
import com.example.model.AudioTrackItem
import com.example.model.ChannelMode
import com.example.model.MergeMode
import com.example.model.OutputFormat
import com.example.model.PlaybackState
import com.example.ui.OpusMixUiState
import com.example.ui.components.ActivePlaybackBar
import com.example.ui.components.FormatBadge
import com.example.ui.components.MiniWaveform
import com.example.ui.theme.TrackAccentColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun MixerScreen(
    uiState: OpusMixUiState,
    playbackState: PlaybackState,
    onImportContainer: () -> Unit,
    onImportMultiple: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onMergeModeChange: (MergeMode) -> Unit,
    onToggleMute: (String) -> Unit,
    onToggleSolo: (String) -> Unit,
    onGainChange: (String, Float) -> Unit,
    onPanChange: (String, Float) -> Unit,
    onOffsetChange: (String, Long) -> Unit,
    onResetTrack: (String) -> Unit,
    onRenameRequest: (AudioTrackItem) -> Unit,
    onMoveTrack: (String, Int) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onClearAllTracks: () -> Unit,
    onTogglePreview: (AudioTrackItem) -> Unit,
    onStopPlayback: () -> Unit,
    onFormatChange: (OutputFormat) -> Unit,
    onSampleRateFollowSource: () -> Unit,
    onSampleRateChange: (Int) -> Unit,
    onChannelModeChange: (ChannelMode) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onBitDepthFollowSource: () -> Unit,
    onBitDepthChange: (Int) -> Unit,
    onSoftLimiterChange: (Boolean) -> Unit,
    onNormalizeChange: (Boolean) -> Unit,
    onFileNameChange: (String) -> Unit,
    onStartConversion: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Column(modifier = modifier.fillMaxSize()) {
        // Console Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = stringResource(R.string.app_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (uiState.tracks.isNotEmpty()) {
                    IconButton(
                        onClick = onImportMultiple,
                        modifier = Modifier.testTag("header_add_tracks_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.action_add_tracks),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(
                        onClick = onClearAllTracks,
                        modifier = Modifier.testTag("header_clear_tracks_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.action_clear_tracks),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (uiState.isImporting) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outline,
                )
                Text(
                    text = stringResource(R.string.importing_tracks),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (uiState.tracks.isEmpty()) {
            EmptyMixerState(
                onImportContainer = onImportContainer,
                onImportMultiple = onImportMultiple,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else {
            val exportItemIndex = 1 + uiState.tracks.size
            val scrollToExport: () -> Unit = {
                coroutineScope.launch {
                    listState.animateScrollToItem(exportItemIndex)
                }
            }

            if (playbackState.activeId != null && !playbackState.isHistoryFile) {
                ActivePlaybackBar(
                    playback = playbackState,
                    onTogglePlayPause = {
                        val active = uiState.tracks.find { it.id == playbackState.activeId }
                        if (active != null) onTogglePreview(active)
                    },
                    onSeek = {},
                    onStop = onStopPlayback,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val useTwoPane = maxWidth >= 840.dp

                if (useTwoPane) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item(key = "controls_summary") {
                                ControlsSummaryCard(
                                    uiState = uiState,
                                    onSelectAll = onSelectAll,
                                    onClearSelection = onClearSelection,
                                    onMergeModeChange = onMergeModeChange,
                                    onImportContainer = onImportContainer,
                                    onImportMultiple = onImportMultiple,
                                )
                            }
                            itemsIndexed(
                                items = uiState.tracks,
                                key = { _, item -> item.id },
                            ) { index, track ->
                                val isThisPlaying = playbackState.activeId == track.id && playbackState.isPlaying
                                val progress = if (playbackState.activeId == track.id && playbackState.durationMs > 0L) {
                                    (playbackState.positionMs.toFloat() / playbackState.durationMs).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                TrackRackCard(
                                    track = track,
                                    index = index,
                                    totalCount = uiState.tracks.size,
                                    mergeMode = uiState.exportSettings.mergeMode,
                                    isPlaying = isThisPlaying,
                                    playbackProgress = progress,
                                    onToggleSelect = { onToggleSelect(track.id) },
                                    onToggleMute = { onToggleMute(track.id) },
                                    onToggleSolo = { onToggleSolo(track.id) },
                                    onGainChange = { onGainChange(track.id, it) },
                                    onPanChange = { onPanChange(track.id, it) },
                                    onOffsetChange = { onOffsetChange(track.id, it) },
                                    onResetTrack = { onResetTrack(track.id) },
                                    onRenameRequest = { onRenameRequest(track) },
                                    onMoveUp = { onMoveTrack(track.id, -1) },
                                    onMoveDown = { onMoveTrack(track.id, 1) },
                                    onRemove = { onRemoveTrack(track.id) },
                                    onTogglePlay = { onTogglePreview(track) },
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(top = 4.dp, bottom = 16.dp),
                        ) {
                            ExportSettingsSection(
                                uiState = uiState,
                                onFormatChange = onFormatChange,
                                onSampleRateFollowSource = onSampleRateFollowSource,
                                onSampleRateChange = onSampleRateChange,
                                onChannelModeChange = onChannelModeChange,
                                onBitrateChange = onBitrateChange,
                                onBitDepthFollowSource = onBitDepthFollowSource,
                                onBitDepthChange = onBitDepthChange,
                                onSoftLimiterChange = onSoftLimiterChange,
                                onNormalizeChange = onNormalizeChange,
                                onFileNameChange = onFileNameChange,
                                onStartConversion = onStartConversion,
                                showInlineConvertButton = true,
                            )
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Unified scrollable Tracks + Export section
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item(key = "controls_summary") {
                                ControlsSummaryCard(
                                    uiState = uiState,
                                    onSelectAll = onSelectAll,
                                    onClearSelection = onClearSelection,
                                    onMergeModeChange = onMergeModeChange,
                                    onImportContainer = onImportContainer,
                                    onImportMultiple = onImportMultiple,
                                )
                            }
                            itemsIndexed(
                                items = uiState.tracks,
                                key = { _, item -> item.id },
                            ) { index, track ->
                                val isThisPlaying = playbackState.activeId == track.id && playbackState.isPlaying
                                val progress = if (playbackState.activeId == track.id && playbackState.durationMs > 0L) {
                                    (playbackState.positionMs.toFloat() / playbackState.durationMs).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                TrackRackCard(
                                    track = track,
                                    index = index,
                                    totalCount = uiState.tracks.size,
                                    mergeMode = uiState.exportSettings.mergeMode,
                                    isPlaying = isThisPlaying,
                                    playbackProgress = progress,
                                    onToggleSelect = { onToggleSelect(track.id) },
                                    onToggleMute = { onToggleMute(track.id) },
                                    onToggleSolo = { onToggleSolo(track.id) },
                                    onGainChange = { onGainChange(track.id, it) },
                                    onPanChange = { onPanChange(track.id, it) },
                                    onOffsetChange = { onOffsetChange(track.id, it) },
                                    onResetTrack = { onResetTrack(track.id) },
                                    onRenameRequest = { onRenameRequest(track) },
                                    onMoveUp = { onMoveTrack(track.id, -1) },
                                    onMoveDown = { onMoveTrack(track.id, 1) },
                                    onRemove = { onRemoveTrack(track.id) },
                                    onTogglePlay = { onTogglePreview(track) },
                                )
                            }
                            item(key = "export_settings") {
                                Column(
                                    modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                                    ExportSettingsSection(
                                        uiState = uiState,
                                        onFormatChange = onFormatChange,
                                        onSampleRateFollowSource = onSampleRateFollowSource,
                                        onSampleRateChange = onSampleRateChange,
                                        onChannelModeChange = onChannelModeChange,
                                        onBitrateChange = onBitrateChange,
                                        onBitDepthFollowSource = onBitDepthFollowSource,
                                        onBitDepthChange = onBitDepthChange,
                                        onSoftLimiterChange = onSoftLimiterChange,
                                        onNormalizeChange = onNormalizeChange,
                                        onFileNameChange = onFileNameChange,
                                        onStartConversion = onStartConversion,
                                        showInlineConvertButton = false,
                                    )
                                }
                            }
                        }

                        // Sticky Bottom Export Bar (hidden while typing filename)
                        if (!isImeVisible) {
                            StickyExportBar(
                                uiState = uiState,
                                onOpenExportSettings = scrollToExport,
                                onStartConversion = onStartConversion,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlsSummaryCard(
    uiState: OpusMixUiState,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onMergeModeChange: (MergeMode) -> Unit,
    onImportContainer: () -> Unit,
    onImportMultiple: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(
                        R.string.track_selected_summary,
                        uiState.selectedCount,
                        uiState.tracks.size,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onSelectAll,
                        modifier = Modifier.testTag("select_all_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.action_select_all),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(
                        onClick = onClearSelection,
                        modifier = Modifier.testTag("clear_selection_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.action_clear_selection),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = uiState.exportSettings.mergeMode == MergeMode.OVERLAY,
                    onClick = { onMergeModeChange(MergeMode.OVERLAY) },
                    label = { Text(stringResource(R.string.merge_mode_overlay)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("mode_overlay_chip"),
                )
                FilterChip(
                    selected = uiState.exportSettings.mergeMode == MergeMode.CONCATENATE,
                    onClick = { onMergeModeChange(MergeMode.CONCATENATE) },
                    label = { Text(stringResource(R.string.merge_mode_concat)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.MergeType,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.secondary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("mode_concat_chip"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onImportContainer,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("import_container_inline_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.AudioFile, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.label_container_file),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = onImportMultiple,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("import_multiple_inline_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.LibraryMusic, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.label_multi_tracks),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun StickyExportBar(
    uiState: OpusMixUiState,
    onOpenExportSettings: () -> Unit,
    onStartConversion: () -> Unit,
) {
    val estimatedMs = uiState.estimatedDurationMs
    val selectedFmt = uiState.exportSettings.format
    val resolvedCh = uiState.channelResolution.resolvedChannels
    val resolvedSr = uiState.sampleRateResolution.resolvedSampleRate
    val estimatedBytes = FormatSupport.estimateOutputBytes(
        settings = uiState.exportSettings,
        durationMs = estimatedMs,
        resolvedChannels = resolvedCh,
        resolvedSampleRate = resolvedSr,
        resolvedBitDepth = uiState.bitDepthResolution.resolvedBitDepth,
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenExportSettings)
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (selectedFmt != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FormatBadge(
                            text = selectedFmt.shortLabel,
                            accentColor = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "${FormatSupport.formatSampleRate(resolvedSr)} · ${resolvedCh}ch",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = stringResource(R.string.nav_export),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = "${FormatSupport.formatDuration(estimatedMs)} · ${stringResource(R.string.label_estimated_prefix, FormatSupport.formatFileSize(estimatedBytes))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = stringResource(R.string.nav_export),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.error_no_format_selected),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = FormatSupport.formatDuration(estimatedMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Button(
                onClick = if (selectedFmt != null) onStartConversion else onOpenExportSettings,
                enabled = uiState.selectedCount > 0 && uiState.conversionProgress == null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("mixer_convert_button"),
            ) {
                Text(
                    text = if (selectedFmt != null) {
                        stringResource(R.string.action_convert_merge)
                    } else {
                        stringResource(R.string.action_choose_format)
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun EmptyMixerState(
    onImportContainer: () -> Unit,
    onImportMultiple: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // Studio Hero Banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                val previewPlaceholder = if (LocalInspectionMode.current) {
                    painterResource(R.drawable.img_studio_empty)
                } else {
                    null
                }
                AsyncImage(
                    model = R.drawable.img_studio_empty,
                    contentDescription = stringResource(R.string.cd_studio_hero),
                    contentScale = ContentScale.Crop,
                    placeholder = previewPlaceholder,
                    error = painterResource(R.drawable.img_studio_empty),
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                                ),
                            ),
                        ),
                )
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Text(
                        text = stringResource(R.string.empty_mixer_formats_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.empty_mixer_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.empty_mixer_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onImportContainer,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("empty_import_container_button"),
                ) {
                    Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_import_container),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                OutlinedButton(
                    onClick = onImportMultiple,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("empty_import_multiple_button"),
                ) {
                    Icon(Icons.Rounded.LibraryMusic, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_import_multiple),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackRackCard(
    track: AudioTrackItem,
    index: Int,
    totalCount: Int,
    mergeMode: MergeMode,
    isPlaying: Boolean,
    playbackProgress: Float,
    onToggleSelect: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    onGainChange: (Float) -> Unit,
    onPanChange: (Float) -> Unit,
    onOffsetChange: (Long) -> Unit,
    onResetTrack: () -> Unit,
    onRenameRequest: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    onTogglePlay: () -> Unit,
) {
    var expanded by rememberSaveable(track.id) { mutableStateOf(false) }
    val accentColor = TrackAccentColors[track.accentIndex % TrackAccentColors.size]
    val cardAlpha = if (track.isSelected && !track.isMuted) 1f else 0.72f

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (track.isSolo) 1.5.dp else 1.dp,
            color = when {
                track.isSolo -> MaterialTheme.colorScheme.primary
                track.isSelected -> accentColor.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.outline
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            // Track channel accent strip
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(if (track.isSelected) accentColor else MaterialTheme.colorScheme.outline),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Header row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Checkbox(
                        checked = track.isSelected,
                        onCheckedChange = { onToggleSelect() },
                        colors = CheckboxDefaults.colors(
                            checkedColor = accentColor,
                            checkmarkColor = MaterialTheme.colorScheme.background,
                            uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        modifier = Modifier.testTag("track_checkbox_$index"),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = track.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = cardAlpha),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            IconButton(
                                onClick = onRenameRequest,
                                modifier = Modifier.testTag("track_rename_$index"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = stringResource(R.string.action_rename),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FormatBadge(track.codecLabel, accentColor)
                            val chLabel = if (track.channelCount == 1) "1ch" else "${track.channelCount}ch"
                            val meta = buildString {
                                append(FormatSupport.formatSampleRate(track.sampleRate))
                                append(" · ")
                                append(chLabel)
                                append(" · ")
                                append(FormatSupport.formatDuration(track.durationMs))
                                if (track.bitrateKbps > 0) {
                                    append(" · ${track.bitrateKbps}k")
                                }
                            }
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.testTag("track_remove_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.cd_remove_track),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Waveform strip
                MiniWaveform(
                    peaks = track.waveformPeaks,
                    accentColor = accentColor,
                    isActive = track.isSelected && !track.isMuted,
                    isLoading = track.isLoadingWaveform,
                    progressFraction = playbackProgress,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .padding(horizontal = 10.dp),
                )

                // Control buttons strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        IconButton(
                            onClick = onTogglePlay,
                            modifier = Modifier.testTag("track_play_$index"),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) {
                                    stringResource(R.string.action_pause)
                                } else {
                                    stringResource(R.string.action_play)
                                },
                                tint = if (isPlaying) accentColor else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        ConsoleToggleButton(
                            label = "M",
                            contentDescription = stringResource(R.string.action_mute),
                            isActive = track.isMuted,
                            activeColor = MaterialTheme.colorScheme.error,
                            onClick = onToggleMute,
                            modifier = Modifier.testTag("track_mute_$index"),
                        )
                        ConsoleToggleButton(
                            label = "S",
                            contentDescription = stringResource(R.string.action_solo),
                            isActive = track.isSolo,
                            activeColor = MaterialTheme.colorScheme.primary,
                            onClick = onToggleSolo,
                            modifier = Modifier.testTag("track_solo_$index"),
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val gainPct = (track.gain * 100).roundToInt()
                        Text(
                            text = "${gainPct}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        IconButton(
                            onClick = { expanded = !expanded },
                            modifier = Modifier.testTag("track_expand_$index"),
                        ) {
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = stringResource(R.string.cd_expand_track),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Expandable fine-tune drawer
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(tween(180)) + expandVertically(tween(220, easing = FastOutSlowInEasing)),
                    exit = fadeOut(tween(140)) + shrinkVertically(tween(180, easing = FastOutSlowInEasing)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Gain
                        ParamSliderRow(
                            label = stringResource(R.string.track_gain),
                            valueLabel = "${(track.gain * 100).roundToInt()}%",
                            value = track.gain,
                            valueRange = 0f..2f,
                            accentColor = accentColor,
                            onValueChange = onGainChange,
                        )
                        // Pan
                        val panPct = (kotlin.math.abs(track.pan) * 100).roundToInt()
                        val panLabel = when {
                            track.pan < -0.04f -> stringResource(R.string.track_pan_left, panPct)
                            track.pan > 0.04f -> stringResource(R.string.track_pan_right, panPct)
                            else -> stringResource(R.string.track_pan_center)
                        }
                        ParamSliderRow(
                            label = stringResource(R.string.track_pan),
                            valueLabel = panLabel,
                            value = track.pan,
                            valueRange = -1f..1f,
                            accentColor = accentColor,
                            onValueChange = onPanChange,
                        )
                        // Offset (relevant in OVERLAY mode)
                        if (mergeMode == MergeMode.OVERLAY) {
                            ParamSliderRow(
                                label = stringResource(R.string.track_offset),
                                valueLabel = "${track.offsetMs} ms",
                                value = track.offsetMs.toFloat(),
                                valueRange = 0f..10_000f,
                                accentColor = accentColor,
                                onValueChange = { onOffsetChange((it / 50f).roundToInt() * 50L) },
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = onMoveUp,
                                    enabled = index > 0,
                                    modifier = Modifier.testTag("track_move_up_$index"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowUpward,
                                        contentDescription = stringResource(R.string.action_move_up),
                                    )
                                }
                                IconButton(
                                    onClick = onMoveDown,
                                    enabled = index < totalCount - 1,
                                    modifier = Modifier.testTag("track_move_down_$index"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowDownward,
                                        contentDescription = stringResource(R.string.action_move_down),
                                    )
                                }
                            }
                            TextButton(
                                onClick = onResetTrack,
                                modifier = Modifier.testTag("track_reset_$index"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.RestartAlt,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_reset_track))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsoleToggleButton(
    label: String,
    contentDescription: String,
    isActive: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        shape = RoundedCornerShape(8.dp),
        color = if (isActive) activeColor.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = 1.dp,
            color = if (isActive) activeColor else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = if (isActive) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ParamSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelSmall,
                color = accentColor,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = MaterialTheme.colorScheme.outline,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
