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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import com.example.R
import com.example.audio.FormatSupport
import com.example.model.BitDepthMode
import com.example.model.ChannelMode
import com.example.model.OutputFormat
import com.example.model.SampleRateMode
import com.example.ui.OpusMixUiState
import com.example.ui.components.FormatBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ExportSettingsSection(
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
    onStartConversion: () -> Unit,
    showInlineConvertButton: Boolean,
    modifier: Modifier = Modifier,
) {
    val settings = uiState.exportSettings
    val selectedFormat = settings.format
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
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(220, easing = FastOutSlowInEasing))
            .testTag("export_settings_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Section header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.export_format_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            if (selectedFormat != null) {
                FormatBadge(
                    text = selectedFormat.shortLabel,
                    accentColor = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // Compact 2-column format grid
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutputFormat.entries.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    pair.forEach { format ->
                        FormatGridCard(
                            format = format,
                            selected = selectedFormat == format,
                            supported = FormatSupport.isFormatSupported(format),
                            onClick = { onFormatChange(format) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // Selected format description or prompt
        if (selectedFormat != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = selectedFormat.displayName,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = formatHintText(selectedFormat),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("select_format_prompt_card"),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.export_select_format_prompt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Format-specific audio parameters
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
                            if (showSampleRate) {
                                SampleRateParamsBlock(
                                    sampleRateMode = settings.sampleRateMode,
                                    selectedSampleRate = settings.sampleRate,
                                    supportedSampleRates = supportedSampleRates,
                                    resolution = sampleRateResolution,
                                    onFollowSource = onSampleRateFollowSource,
                                    onSelect = onSampleRateChange,
                                )
                            }
                            if (showChannels) {
                                ChannelParamsBlock(
                                    supportedModes = fmt.supportedChannelModes,
                                    selectedMode = settings.channelMode,
                                    resolution = channelResolution,
                                    onSelect = onChannelModeChange,
                                )
                            }
                            if (showBitrate) {
                                BitrateParamsBlock(
                                    supportedBitrates = fmt.supportedBitrates,
                                    selectedBitrate = settings.bitrateKbps,
                                    onSelect = onBitrateChange,
                                )
                            }
                            if (showBitDepth) {
                                BitDepthParamsBlock(
                                    supportedBitDepths = fmt.supportedBitDepths,
                                    bitDepthMode = settings.bitDepthMode,
                                    selectedBitDepth = settings.pcmBitDepth,
                                    resolvedSampleRate = sampleRateResolution.resolvedSampleRate,
                                    resolvedChannels = channelResolution.resolvedChannels,
                                    resolution = bitDepthResolution,
                                    onFollowSource = onBitDepthFollowSource,
                                    onSelect = onBitDepthChange,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Mastering switches, output filename, and summary
        AnimatedVisibility(
            visible = selectedFormat != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(240, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(200, easing = FastOutSlowInEasing)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "${stringResource(R.string.export_output_preview)}: $previewName",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Summary card (includes CTA on wide two-pane layout)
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
                        if (showInlineConvertButton) {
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
        }
    }
}

@Composable
private fun FormatGridCard(
    format: OutputFormat,
    selected: Boolean,
    supported: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 58.dp)
            .clickable(enabled = supported, onClick = onClick)
            .testTag("format_card_${format.name.lowercase()}"),
        shape = RoundedCornerShape(12.dp),
        color = when {
            selected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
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
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = when {
                    !supported -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    selected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                },
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = format.shortLabel,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (supported) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
                        format.displayName
                    } else {
                        stringResource(R.string.export_device_unsupported)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (supported) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun formatHintText(format: OutputFormat): String = when (format) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SampleRateParamsBlock(
    sampleRateMode: SampleRateMode,
    selectedSampleRate: Int,
    supportedSampleRates: List<Int>,
    resolution: FormatSupport.SampleRateResolution,
    onFollowSource: () -> Unit,
    onSelect: (Int) -> Unit,
) {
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
                selected = sampleRateMode == SampleRateMode.FOLLOW_SOURCE,
                onClick = onFollowSource,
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
                    selected = sampleRateMode == SampleRateMode.FIXED && selectedSampleRate == sr,
                    onClick = { onSelect(sr) },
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
        if (sampleRateMode == SampleRateMode.FOLLOW_SOURCE) {
            val srDetail = when {
                !resolution.isDetected -> stringResource(R.string.export_sample_rate_follow_pending)
                resolution.wasAdjusted -> stringResource(
                    R.string.export_sample_rate_follow_adjusted,
                    FormatSupport.formatSampleRate(resolution.sourceMaxSampleRate),
                    FormatSupport.formatSampleRate(resolution.resolvedSampleRate),
                )
                else -> stringResource(
                    R.string.export_sample_rate_follow_resolved,
                    FormatSupport.formatSampleRate(resolution.resolvedSampleRate),
                )
            }
            Text(
                text = srDetail,
                style = MaterialTheme.typography.labelSmall,
                color = if (resolution.wasAdjusted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelParamsBlock(
    supportedModes: List<ChannelMode>,
    selectedMode: ChannelMode,
    resolution: FormatSupport.ChannelResolution,
    onSelect: (ChannelMode) -> Unit,
) {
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
            supportedModes.forEach { mode ->
                val (labelRes, tag) = when (mode) {
                    ChannelMode.FOLLOW_SOURCE -> R.string.export_channel_follow_source to "channel_follow_source_chip"
                    ChannelMode.STEREO -> R.string.export_channel_stereo to "channel_stereo_chip"
                    ChannelMode.MONO -> R.string.export_channel_mono to "channel_mono_chip"
                    ChannelMode.CH_2_1 -> R.string.export_channel_2_1 to "channel_2_1_chip"
                    ChannelMode.CH_3_0 -> R.string.export_channel_3_0 to "channel_3_0_chip"
                    ChannelMode.CH_4_0 -> R.string.export_channel_4_0 to "channel_4_0_chip"
                    ChannelMode.CH_5_0 -> R.string.export_channel_5_0 to "channel_5_0_chip"
                    ChannelMode.CH_5_1 -> R.string.export_channel_5_1 to "channel_5_1_chip"
                    ChannelMode.CH_7_0 -> R.string.export_channel_7_0 to "channel_7_0_chip"
                    ChannelMode.CH_7_1 -> R.string.export_channel_7_1 to "channel_7_1_chip"
                }
                val isPrimary = mode == ChannelMode.FOLLOW_SOURCE
                FilterChip(
                    selected = selectedMode == mode,
                    onClick = { onSelect(mode) },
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
        if (selectedMode == ChannelMode.FOLLOW_SOURCE) {
            val detailText = when {
                !resolution.isDetected -> stringResource(R.string.export_channel_follow_pending)
                resolution.wasClamped -> stringResource(
                    R.string.export_channel_follow_clamped,
                    resolution.sourceMaxChannels,
                    resolution.resolvedChannels,
                )
                else -> {
                    val chName = when (resolution.resolvedChannels) {
                        1 -> stringResource(R.string.label_mono_short)
                        2 -> stringResource(R.string.label_stereo_short)
                        3 -> stringResource(R.string.label_surround_2_1)
                        4 -> stringResource(R.string.label_surround_4_0)
                        5 -> stringResource(R.string.label_surround_5_0)
                        6 -> stringResource(R.string.label_surround_5_1)
                        7 -> stringResource(R.string.label_surround_7_0)
                        8 -> stringResource(R.string.label_surround_7_1)
                        else -> "${resolution.resolvedChannels}ch"
                    }
                    stringResource(
                        R.string.export_channel_follow_resolved,
                        chName,
                        resolution.resolvedChannels,
                    )
                }
            }
            Text(
                text = detailText,
                style = MaterialTheme.typography.labelSmall,
                color = if (resolution.wasClamped) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BitrateParamsBlock(
    supportedBitrates: List<Int>,
    selectedBitrate: Int,
    onSelect: (Int) -> Unit,
) {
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
            supportedBitrates.forEach { kbps ->
                FilterChip(
                    selected = selectedBitrate == kbps,
                    onClick = { onSelect(kbps) },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BitDepthParamsBlock(
    supportedBitDepths: List<Int>,
    bitDepthMode: BitDepthMode,
    selectedBitDepth: Int,
    resolvedSampleRate: Int,
    resolvedChannels: Int,
    resolution: FormatSupport.BitDepthResolution,
    onFollowSource: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val activeBitDepth = resolution.resolvedBitDepth
    val eqBitrate = FormatSupport.losslessBitrateKbps(
        sampleRate = resolvedSampleRate,
        channels = resolvedChannels,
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
                selected = bitDepthMode == BitDepthMode.FOLLOW_SOURCE,
                onClick = onFollowSource,
                label = { Text(stringResource(R.string.export_bit_depth_follow_source)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bit_depth_follow_source_chip"),
            )
            supportedBitDepths.forEach { depth ->
                FilterChip(
                    selected = bitDepthMode == BitDepthMode.FIXED && selectedBitDepth == depth,
                    onClick = { onSelect(depth) },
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
        if (bitDepthMode == BitDepthMode.FOLLOW_SOURCE) {
            val bdDetail = when {
                !resolution.isDetected -> stringResource(R.string.export_bit_depth_follow_pending)
                resolution.wasAdjusted -> stringResource(
                    R.string.export_bit_depth_follow_adjusted,
                    resolution.sourceMaxBitDepth,
                    resolution.resolvedBitDepth,
                )
                else -> stringResource(
                    R.string.export_bit_depth_follow_resolved,
                    resolution.resolvedBitDepth,
                )
            }
            Text(
                text = bdDetail,
                style = MaterialTheme.typography.labelSmall,
                color = if (resolution.wasAdjusted) {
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
                FormatSupport.formatSampleRate(resolvedSampleRate),
                activeBitDepth,
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
