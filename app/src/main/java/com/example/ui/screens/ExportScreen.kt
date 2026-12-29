package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.example.R
import com.example.audio.FormatSupport
import com.example.model.BitDepthMode
import com.example.model.ChannelMode
import com.example.model.MergeMode
import com.example.model.OutputFormat
import com.example.model.SampleRateMode
import com.example.ui.OpusMixUiState
import com.example.ui.components.FormatBadge

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ExportScreen(
    uiState: OpusMixUiState,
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
    onImportContainer: () -> Unit,
    onImportMultiple: () -> Unit,
    onStartConversion: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasInputFiles = uiState.tracks.isNotEmpty()
    val settings = uiState.exportSettings
    val selectedFormat = if (hasInputFiles) settings.format else null
    val supportedSampleRates = selectedFormat?.let { FormatSupport.supportedSampleRatesFor(it) }.orEmpty()
    val channelResolution = uiState.channelResolution
    val sampleRateResolution = uiState.sampleRateResolution
    val bitDepthResolution = uiState.bitDepthResolution
    val estimatedMs = uiState.estimatedDurationMs
    val estimatedBytes = FormatSupport.estimateOutputBytes(
        settings = settings,
        durationMs = estimatedMs,
        resolvedChannels = channelResolution.resolvedChannels,
        resolvedSampleRate = sampleRateResolution.resolvedSampleRate,
        resolvedBitDepth = bitDepthResolution.resolvedBitDepth,
    )
    val defaultFallbackName = stringResource(R.string.default_output_filename)
    val previewName = selectedFormat?.let {
        "${FormatSupport.sanitizeFileName(settings.outputFileName, fallback = defaultFallbackName)}.${it.extension}"
    }.orEmpty()
    val filenameBringIntoView = remember { BringIntoViewRequester() }
    val coroutineScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var isFileNameFocused by remember { mutableStateOf(false) }
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    LaunchedEffect(isImeVisible, isFileNameFocused) {
        if (isImeVisible && isFileNameFocused) {
            delay(80)
            filenameBringIntoView.bringIntoView()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .animateContentSize(animationSpec = tween(220, easing = FastOutSlowInEasing)),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.export_format_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = stringResource(
                        R.string.track_selected_summary,
                        uiState.selectedCount,
                        uiState.tracks.size,
                    ) + " · " + if (settings.mergeMode == MergeMode.OVERLAY) {
                        stringResource(R.string.merge_mode_overlay)
                    } else {
                        stringResource(R.string.merge_mode_concat)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // Import-first prompt when no input files have been selected yet
            if (!hasInputFiles) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("export_import_first_card"),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AudioFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.export_import_first_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.export_import_first_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onImportContainer,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("export_import_container_button"),
                            ) {
                                Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.label_container_file),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            OutlinedButton(
                                onClick = onImportMultiple,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("export_import_multiple_button"),
                            ) {
                                Icon(Icons.Rounded.LibraryMusic, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.label_multi_tracks),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // Format selection cards (only revealed after importing input files)
            AnimatedVisibility(
                visible = hasInputFiles,
                enter = fadeIn(tween(200)) + expandVertically(tween(240, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(200, easing = FastOutSlowInEasing)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutputFormat.entries.forEach { format ->
                        val supported = FormatSupport.isFormatSupported(format)
                        val selected = settings.format == format
                        val hintText = when (format) {
                            OutputFormat.MP3 -> stringResource(R.string.format_hint_mp3)
                            OutputFormat.M4A -> stringResource(R.string.format_hint_m4a)
                            OutputFormat.MP4 -> stringResource(R.string.format_hint_mp4)
                            OutputFormat.AAC -> stringResource(R.string.format_hint_aac)
                            OutputFormat.WAV -> stringResource(R.string.format_hint_wav)
                            OutputFormat.FLAC -> stringResource(R.string.format_hint_flac)
                            OutputFormat.AIFF -> stringResource(R.string.format_hint_aiff)
                            OutputFormat.OPUS -> stringResource(R.string.format_hint_opus)
                            OutputFormat.OGG -> stringResource(R.string.format_hint_ogg)
                            OutputFormat.WEBM -> stringResource(R.string.format_hint_webm)
                            OutputFormat.THREE_GP -> stringResource(R.string.format_hint_3gp)
                            OutputFormat.AMR_WB -> stringResource(R.string.format_hint_amr_wb)
                            OutputFormat.AMR_NB -> stringResource(R.string.format_hint_amr_nb)
                            OutputFormat.AU -> stringResource(R.string.format_hint_au)
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = supported) { onFormatChange(format) }
                                .testTag("format_card_${format.name.lowercase()}"),
                            shape = RoundedCornerShape(14.dp),
                            color = when {
                                selected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                else -> MaterialTheme.colorScheme.surface
                            },
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { if (supported) onFormatChange(format) },
                                    enabled = supported,
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = MaterialTheme.colorScheme.primary,
                                        unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                )
                                Spacer(Modifier.width(4.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = format.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (supported) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                            },
                                        )
                                        FormatBadge(
                                            text = if (format.isLossless) {
                                                stringResource(R.string.export_lossless_badge)
                                            } else {
                                                stringResource(R.string.export_lossy_badge)
                                            },
                                            accentColor = if (format.isLossless) {
                                                MaterialTheme.colorScheme.secondary
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        )
                                    }
                                    Text(
                                        text = if (supported) {
                                            hintText
                                        } else {
                                            stringResource(R.string.export_device_unsupported)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (supported) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Prompt when input files exist but no format selected yet
                    if (selectedFormat == null) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .testTag("select_format_prompt_card"),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Text(
                                    text = stringResource(R.string.export_select_format_prompt),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // Format-specific audio parameters (revealed only after selecting input files & a format; unsupported options hidden)
            AnimatedVisibility(
                visible = selectedFormat != null,
                enter = fadeIn(tween(200)) + expandVertically(tween(240, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(200, easing = FastOutSlowInEasing)),
            ) {
                selectedFormat?.let { fmt ->
                    val showSampleRate = supportedSampleRates.size > 1
                    val showChannels = fmt.maxChannels > 1
                    val showBitrate = !fmt.isLossless && fmt.supportedBitrates.isNotEmpty()
                    val showBitDepth = fmt.supportedBitDepths.isNotEmpty()
                    if (showSampleRate || showChannels || showBitrate || showBitDepth) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("format_audio_params_card"),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                // Sample rate (hidden when format only supports a single fixed rate like AMR-NB/WB)
                                if (showSampleRate) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = stringResource(R.string.export_sample_rate_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            FilterChip(
                                                selected = settings.sampleRateMode == SampleRateMode.FOLLOW_SOURCE,
                                                onClick = onSampleRateFollowSource,
                                                label = { Text(stringResource(R.string.export_sample_rate_follow_source)) },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                                ),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("sample_rate_follow_source_chip"),
                                            )
                                            supportedSampleRates.forEach { sr ->
                                                FilterChip(
                                                    selected = settings.sampleRateMode == SampleRateMode.FIXED &&
                                                        settings.sampleRate == sr,
                                                    onClick = { onSampleRateChange(sr) },
                                                    label = { Text(FormatSupport.formatSampleRate(sr)) },
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    ),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("sample_rate_${sr}"),
                                                )
                                            }
                                        }
                                        if (settings.sampleRateMode == SampleRateMode.FOLLOW_SOURCE) {
                                            val srDetail = when {
                                                !sampleRateResolution.isDetected ->
                                                    stringResource(R.string.export_sample_rate_follow_pending)
                                                sampleRateResolution.wasAdjusted ->
                                                    stringResource(
                                                        R.string.export_sample_rate_follow_adjusted,
                                                        FormatSupport.formatSampleRate(sampleRateResolution.sourceMaxSampleRate),
                                                        FormatSupport.formatSampleRate(sampleRateResolution.resolvedSampleRate),
                                                    )
                                                else ->
                                                    stringResource(
                                                        R.string.export_sample_rate_follow_resolved,
                                                        FormatSupport.formatSampleRate(sampleRateResolution.resolvedSampleRate),
                                                    )
                                            }
                                            Text(
                                                text = srDetail,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (sampleRateResolution.wasAdjusted) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            )
                                        }
                                    }
                                }

                                // Channels (hidden when format only supports mono like AMR-NB/WB)
                                if (showChannels) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = stringResource(R.string.export_channels_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            fmt.supportedChannelModes.forEach { mode ->
                                                val (labelRes, tag) = when (mode) {
                                                    ChannelMode.FOLLOW_SOURCE ->
                                                        R.string.export_channel_follow_source to "channel_follow_source_chip"
                                                    ChannelMode.STEREO ->
                                                        R.string.export_channel_stereo to "channel_stereo_chip"
                                                    ChannelMode.MONO ->
                                                        R.string.export_channel_mono to "channel_mono_chip"
                                                    ChannelMode.CH_2_1 ->
                                                        R.string.export_channel_2_1 to "channel_2_1_chip"
                                                    ChannelMode.CH_3_0 ->
                                                        R.string.export_channel_3_0 to "channel_3_0_chip"
                                                    ChannelMode.CH_4_0 ->
                                                        R.string.export_channel_4_0 to "channel_4_0_chip"
                                                    ChannelMode.CH_5_0 ->
                                                        R.string.export_channel_5_0 to "channel_5_0_chip"
                                                    ChannelMode.CH_5_1 ->
                                                        R.string.export_channel_5_1 to "channel_5_1_chip"
                                                    ChannelMode.CH_7_0 ->
                                                        R.string.export_channel_7_0 to "channel_7_0_chip"
                                                    ChannelMode.CH_7_1 ->
                                                        R.string.export_channel_7_1 to "channel_7_1_chip"
                                                }
                                                val isPrimary = mode == ChannelMode.FOLLOW_SOURCE
                                                FilterChip(
                                                    selected = settings.channelMode == mode,
                                                    onClick = { onChannelModeChange(mode) },
                                                    label = { Text(stringResource(labelRes)) },
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        selectedContainerColor = if (isPrimary) {
                                                            MaterialTheme.colorScheme.primaryContainer
                                                        } else {
                                                            MaterialTheme.colorScheme.secondaryContainer
                                                        },
                                                        selectedLabelColor = if (isPrimary) {
                                                            MaterialTheme.colorScheme.onPrimaryContainer
                                                        } else {
                                                            MaterialTheme.colorScheme.onSecondaryContainer
                                                        },
                                                    ),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag(tag),
                                                )
                                            }
                                        }
                                        if (settings.channelMode == ChannelMode.FOLLOW_SOURCE) {
                                            val detailText = when {
                                                !channelResolution.isDetected ->
                                                    stringResource(R.string.export_channel_follow_pending)
                                                channelResolution.wasClamped ->
                                                    stringResource(
                                                        R.string.export_channel_follow_clamped,
                                                        channelResolution.sourceMaxChannels,
                                                        channelResolution.resolvedChannels,
                                                    )
                                                else -> {
                                                    val chName = when (channelResolution.resolvedChannels) {
                                                        1 -> stringResource(R.string.label_mono_short)
                                                        2 -> stringResource(R.string.label_stereo_short)
                                                        3 -> stringResource(R.string.label_surround_2_1)
                                                        4 -> stringResource(R.string.label_surround_4_0)
                                                        5 -> stringResource(R.string.label_surround_5_0)
                                                        6 -> stringResource(R.string.label_surround_5_1)
                                                        7 -> stringResource(R.string.label_surround_7_0)
                                                        8 -> stringResource(R.string.label_surround_7_1)
                                                        else -> "${channelResolution.resolvedChannels}ch"
                                                    }
                                                    stringResource(
                                                        R.string.export_channel_follow_resolved,
                                                        chName,
                                                        channelResolution.resolvedChannels,
                                                    )
                                                }
                                            }
                                            Text(
                                                text = detailText,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (channelResolution.wasClamped) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            )
                                        }
                                    }
                                }

                                // Bitrate (lossy formats only)
                                if (showBitrate) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = stringResource(R.string.export_bitrate_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            fmt.supportedBitrates.forEach { kbps ->
                                                FilterChip(
                                                    selected = settings.bitrateKbps == kbps,
                                                    onClick = { onBitrateChange(kbps) },
                                                    label = { Text("$kbps kbps") },
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    ),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("bitrate_${kbps}"),
                                                )
                                            }
                                        }
                                    }
                                }

                                // Bit Depth & lossless equivalent bitrate (WAV / FLAC / AIFF)
                                if (showBitDepth) {
                                    val activeBitDepth = bitDepthResolution.resolvedBitDepth
                                    val eqBitrate = FormatSupport.losslessBitrateKbps(
                                        sampleRate = sampleRateResolution.resolvedSampleRate,
                                        channels = channelResolution.resolvedChannels,
                                        bitDepth = activeBitDepth,
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = stringResource(R.string.export_bit_depth_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            FilterChip(
                                                selected = settings.bitDepthMode == BitDepthMode.FOLLOW_SOURCE,
                                                onClick = onBitDepthFollowSource,
                                                label = { Text(stringResource(R.string.export_bit_depth_follow_source)) },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                ),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("bit_depth_follow_source_chip"),
                                            )
                                            fmt.supportedBitDepths.forEach { depth ->
                                                FilterChip(
                                                    selected = settings.bitDepthMode == BitDepthMode.FIXED &&
                                                        settings.pcmBitDepth == depth,
                                                    onClick = { onBitDepthChange(depth) },
                                                    label = { Text("${depth}-bit") },
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                        selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    ),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("bit_depth_${depth}"),
                                                )
                                            }
                                        }
                                        if (settings.bitDepthMode == BitDepthMode.FOLLOW_SOURCE) {
                                            val bdDetail = when {
                                                !bitDepthResolution.isDetected ->
                                                    stringResource(R.string.export_bit_depth_follow_pending)
                                                bitDepthResolution.wasAdjusted ->
                                                    stringResource(
                                                        R.string.export_bit_depth_follow_adjusted,
                                                        bitDepthResolution.sourceMaxBitDepth,
                                                        bitDepthResolution.resolvedBitDepth,
                                                    )
                                                else ->
                                                    stringResource(
                                                        R.string.export_bit_depth_follow_resolved,
                                                        bitDepthResolution.resolvedBitDepth,
                                                    )
                                            }
                                            Text(
                                                text = bdDetail,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (bitDepthResolution.wasAdjusted) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            )
                                        }
                                        Text(
                                            text = stringResource(
                                                R.string.export_lossless_bitrate_hint,
                                                eqBitrate,
                                                FormatSupport.formatSampleRate(sampleRateResolution.resolvedSampleRate),
                                                activeBitDepth,
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Mastering & Output Filename cards (shown after choosing a format)
            AnimatedVisibility(
                visible = selectedFormat != null,
                enter = fadeIn(tween(200)) + expandVertically(tween(240, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(200, easing = FastOutSlowInEasing)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SwitchSettingRow(
                                title = stringResource(R.string.export_limiter_title),
                                description = stringResource(R.string.export_limiter_desc),
                                checked = settings.enableSoftLimiter,
                                onCheckedChange = onSoftLimiterChange,
                                testTag = "limiter_switch",
                            )
                            SwitchSettingRow(
                                title = stringResource(R.string.export_normalize_title),
                                description = stringResource(R.string.export_normalize_desc),
                                checked = settings.enableNormalize,
                                onCheckedChange = onNormalizeChange,
                                testTag = "normalize_switch",
                            )
                        }
                    }

                    // Output filename card
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bringIntoViewRequester(filenameBringIntoView),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.export_filename_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            OutlinedTextField(
                                value = settings.outputFileName,
                                onValueChange = onFileNameChange,
                                label = { Text(stringResource(R.string.export_filename_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = { focusManager.clearFocus() },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { focusState ->
                                        isFileNameFocused = focusState.isFocused
                                        if (focusState.isFocused) {
                                            coroutineScope.launch {
                                                delay(120)
                                                filenameBringIntoView.bringIntoView()
                                            }
                                        }
                                    }
                                    .testTag("output_filename_input"),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.width(16.dp),
                                )
                                Text(
                                    text = "${stringResource(R.string.export_output_preview)}: $previewName",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    // Summary & CTA card
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.export_estimated_size),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = if (estimatedMs > 0L) {
                                        "${FormatSupport.formatFileSize(estimatedBytes)} · ${FormatSupport.formatDuration(estimatedMs)}"
                                    } else {
                                        stringResource(R.string.label_no_tracks_yet)
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Button(
                                onClick = onStartConversion,
                                enabled = uiState.selectedCount > 0 && uiState.conversionProgress == null,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("export_convert_button"),
                            ) {
                                Icon(Icons.Rounded.GraphicEq, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.action_convert_merge),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
            ),
            modifier = Modifier.testTag(testTag),
        )
    }
}
