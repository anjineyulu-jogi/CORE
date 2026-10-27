package com.core.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.app.update.UpdateStatus
import com.core.viewer.tts.ModelDownloadState
import com.core.viewer.tts.TtsEngineType
import com.core.viewer.tts.TtsModelCatalog
import com.core.viewer.tts.TtsModelManager
import com.core.viewer.tts.TtsModelSpec
import com.core.viewer.tts.TtsVoiceInfo
import kotlin.math.roundToInt

/**
 * Settings Subgroups representing distinct, organized subcollections of application settings.
 */
enum class SettingsSubgroup(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
) {
    VISUAL(
        title = "Visual Accessibility",
        subtitle = "Text zoom, font scale & document layout size",
        icon = Icons.Default.FormatSize
    ),
    HAPTICS(
        title = "Tactile & Haptic Feedback",
        subtitle = "Vibrations for tables, headers & navigation landmarks",
        icon = Icons.Default.Vibration
    ),
    SPEECH(
        title = "Speech & Audio (TTS)",
        subtitle = "TTS engine, voice models, speech rate, pitch & reading modes",
        icon = Icons.Default.RecordVoiceOver
    ),
    PLAYER(
        title = "Player Controls",
        subtitle = "Rewind and fast-forward paragraph jump step size",
        icon = Icons.Default.FastForward
    ),
    SCREEN_READER(
        title = "Screen Reader & TalkBack Tips",
        subtitle = "1:1 semantic headings, table inspection & navigation shortcuts",
        icon = Icons.Default.AccessibilityNew
    ),
    DIAGNOSTICS(
        title = "Diagnostics & Bug Reporting",
        subtitle = "Crash collection telemetry and bug/feedback dispatch",
        icon = Icons.Default.BugReport
    ),
    UPDATES(
        title = "Application Updates",
        subtitle = "In-app updates and version checks",
        icon = Icons.Default.SystemUpdate
    )
}

/**
 * Settings Screen for CORE Accessibility, TTS, and Engine Information.
 * Redesigned into modular subgroups with dedicated subcollection views.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    fontScale: Float,
    onFontScaleChange: (Float) -> Unit,
    hapticsEnabled: Boolean,
    onHapticsToggle: (Boolean) -> Unit,
    ttsSpeed: Float,
    onTtsSpeedChange: (Float) -> Unit,
    ttsPitch: Float,
    onTtsPitchChange: (Float) -> Unit,
    selectedVoiceName: String = "",
    availableVoices: List<TtsVoiceInfo> = emptyList(),
    onVoiceChange: (String) -> Unit = {},
    onTestVoiceClick: () -> Unit = {},
    seekStep: Int = 1,
    onSeekStepChange: (Int) -> Unit = {},
    ttsAnnounceHeadings: Boolean = true,
    onTtsAnnounceHeadingsChange: (Boolean) -> Unit = {},
    ttsAnnouncePageBreaks: Boolean = true,
    onTtsAnnouncePageBreaksChange: (Boolean) -> Unit = {},
    tableLinearizationMode: String = "ROW_WISE",
    onTableLinearizationModeChange: (String) -> Unit = {},
    ttsEngine: String = TtsEngineType.SYSTEM,
    onTtsEngineChange: (String) -> Unit = {},
    modelManager: TtsModelManager? = null,
    updateStatus: UpdateStatus = UpdateStatus.Idle,
    onCheckForUpdates: () -> Unit = {},
    onStartUpdate: () -> Unit = {},
    onCompleteUpdate: () -> Unit = {},
    onOpenFirebaseAppTester: () -> Unit = {},
    onReportBugClick: () -> Unit = {},
    activeSubgroup: SettingsSubgroup? = null,
    onActiveSubgroupChange: ((SettingsSubgroup?) -> Unit)? = null,
    onNavigateUp: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var internalSubgroup by remember { mutableStateOf<SettingsSubgroup?>(null) }
    val currentSubgroup = activeSubgroup ?: internalSubgroup

    fun selectSubgroup(subgroup: SettingsSubgroup?) {
        internalSubgroup = subgroup
        onActiveSubgroupChange?.invoke(subgroup)
    }

    fun navigateUp() {
        if (currentSubgroup != null) {
            selectSubgroup(null)
        } else {
            onNavigateUp?.invoke()
        }
    }

    BackHandler(enabled = currentSubgroup != null) {
        navigateUp()
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp)
    ) {
        if (currentSubgroup == null) {
            // Main Subgroups Overview List
            Text(
                text = "Preferences & Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Select a category below to configure accessibility, audio playback, haptics, and system preferences.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SettingsSubgroup.entries.forEach { subgroup ->
                    SubgroupCardButton(
                        subgroup = subgroup,
                        onClick = { selectSubgroup(subgroup) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))
        } else {
            // Dedicated Subgroup Settings Page with Navigate Up Button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
            ) {
                FilledTonalIconButton(
                    onClick = { navigateUp() },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Navigate Up to Settings"
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentSubgroup.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = currentSubgroup.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(bottom = 16.dp))

            when (currentSubgroup) {
                SettingsSubgroup.VISUAL -> {
                    VisualSettingsContent(
                        fontScale = fontScale,
                        onFontScaleChange = onFontScaleChange
                    )
                }
                SettingsSubgroup.HAPTICS -> {
                    HapticsSettingsContent(
                        hapticsEnabled = hapticsEnabled,
                        onHapticsToggle = onHapticsToggle
                    )
                }
                SettingsSubgroup.SPEECH -> {
                    SpeechSettingsContent(
                        ttsEngine = ttsEngine,
                        onTtsEngineChange = onTtsEngineChange,
                        modelManager = modelManager,
                        ttsSpeed = ttsSpeed,
                        onTtsSpeedChange = onTtsSpeedChange,
                        ttsPitch = ttsPitch,
                        onTtsPitchChange = onTtsPitchChange,
                        selectedVoiceName = selectedVoiceName,
                        availableVoices = availableVoices,
                        onVoiceChange = onVoiceChange,
                        onTestVoiceClick = onTestVoiceClick,
                        ttsAnnounceHeadings = ttsAnnounceHeadings,
                        onTtsAnnounceHeadingsChange = onTtsAnnounceHeadingsChange,
                        ttsAnnouncePageBreaks = ttsAnnouncePageBreaks,
                        onTtsAnnouncePageBreaksChange = onTtsAnnouncePageBreaksChange,
                        tableLinearizationMode = tableLinearizationMode,
                        onTableLinearizationModeChange = onTableLinearizationModeChange
                    )
                }
                SettingsSubgroup.PLAYER -> {
                    PlayerSettingsContent(
                        seekStep = seekStep,
                        onSeekStepChange = onSeekStepChange
                    )
                }
                SettingsSubgroup.SCREEN_READER -> {
                    ScreenReaderTipsContent()
                }
                SettingsSubgroup.DIAGNOSTICS -> {
                    DiagnosticsSettingsContent(
                        onReportBugClick = onReportBugClick
                    )
                }
                SettingsSubgroup.UPDATES -> {
                    UpdatesSettingsContent(
                        updateStatus = updateStatus,
                        onCheckForUpdates = onCheckForUpdates,
                        onStartUpdate = onStartUpdate,
                        onCompleteUpdate = onCompleteUpdate,
                        onOpenFirebaseAppTester = onOpenFirebaseAppTester
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

/**
 * Dedicated Subgroup Overview Button with icon badge, title, subtitle, and navigation chevron.
 */
@Composable
private fun SubgroupCardButton(
    subgroup: SettingsSubgroup,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = subgroup.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = subgroup.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subgroup.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Open ${subgroup.title}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Subgroup Content Sections
// ---------------------------------------------------------------------------

@Composable
private fun VisualSettingsContent(
    fontScale: Float,
    onFontScaleChange: (Float) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.FormatSize, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Text Zoom / Scale", fontWeight = FontWeight.SemiBold)
                }
                Text(
                    text = "${(fontScale * 100).roundToInt()}%",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = fontScale,
                onValueChange = onFontScaleChange,
                valueRange = 0.8f..1.8f,
                steps = 9,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "Scales all headings, paragraphs, lists, and table cells uniformly without overflowing viewport boundaries.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HapticsSettingsContent(
    hapticsEnabled: Boolean,
    onHapticsToggle: (Boolean) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Vibration, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text("Boundary Haptics", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Vibrates when entering/exiting tables and navigating past H1 headings.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Switch(
                checked = hapticsEnabled,
                onCheckedChange = onHapticsToggle
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SpeechSettingsContent(
    ttsEngine: String,
    onTtsEngineChange: (String) -> Unit,
    modelManager: TtsModelManager?,
    ttsSpeed: Float,
    onTtsSpeedChange: (Float) -> Unit,
    ttsPitch: Float,
    onTtsPitchChange: (Float) -> Unit,
    selectedVoiceName: String,
    availableVoices: List<TtsVoiceInfo>,
    onVoiceChange: (String) -> Unit,
    onTestVoiceClick: () -> Unit,
    ttsAnnounceHeadings: Boolean,
    onTtsAnnounceHeadingsChange: (Boolean) -> Unit,
    ttsAnnouncePageBreaks: Boolean,
    onTtsAnnouncePageBreaksChange: (Boolean) -> Unit,
    tableLinearizationMode: String,
    onTableLinearizationModeChange: (String) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // 1. TTS Engine Selector
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("TTS Engine Mode", fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Select between standard Android system voices and natural on-device neural synthesis powered by sherpa-onnx.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = ttsEngine == TtsEngineType.SYSTEM,
                    onClick = { onTtsEngineChange(TtsEngineType.SYSTEM) },
                    label = { Text("System TTS") }
                )
                FilterChip(
                    selected = ttsEngine == TtsEngineType.NEURAL_KOKORO,
                    onClick = { onTtsEngineChange(TtsEngineType.NEURAL_KOKORO) },
                    label = { Text("Kokoro Neural") }
                )
                FilterChip(
                    selected = ttsEngine == TtsEngineType.NEURAL_PIPER,
                    onClick = { onTtsEngineChange(TtsEngineType.NEURAL_PIPER) },
                    label = { Text("Piper Neural") }
                )
            }

            // Neural Model Download Card
            if (ttsEngine != TtsEngineType.SYSTEM && modelManager != null) {
                val activeSpec: TtsModelSpec = remember(ttsEngine) {
                    when (ttsEngine) {
                        TtsEngineType.NEURAL_PIPER -> TtsModelCatalog.PIPER_LESSAC
                        else -> TtsModelCatalog.KOKORO_MULTI
                    }
                }
                val downloadStates by modelManager.downloadStates.collectAsState()
                val downloadState = downloadStates[activeSpec.id] ?: if (modelManager.isModelDownloaded(activeSpec)) {
                    ModelDownloadState.Downloaded
                } else {
                    ModelDownloadState.NotDownloaded
                }
                val isDownloaded = downloadState is ModelDownloadState.Downloaded || modelManager.isModelDownloaded(activeSpec)

                Spacer(modifier = Modifier.height(12.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeSpec.displayName,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "Size: ${activeSpec.estimatedSizeText} • ${activeSpec.license} License",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isDownloaded) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = "Installed",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "Installed",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        when (downloadState) {
                            is ModelDownloadState.Downloading -> {
                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Downloading voice pack...", fontSize = 12.sp)
                                        Text("${downloadState.progressPercent}%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    LinearProgressIndicator(
                                        progress = { downloadState.progressPercent / 100f },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    OutlinedButton(
                                        onClick = { modelManager.cancelDownload(activeSpec.id) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Cancel Download")
                                    }
                                }
                            }
                            is ModelDownloadState.Extracting -> {
                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Extracting and installing neural weights...", fontSize = 12.sp)
                                    }
                                }
                            }
                            is ModelDownloadState.Error -> {
                                Column {
                                    Text(
                                        text = "Download error: ${downloadState.message}",
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 11.sp
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Button(
                                        onClick = { modelManager.downloadModel(activeSpec) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Retry Download")
                                    }
                                }
                            }
                            else -> {
                                if (isDownloaded) {
                                    OutlinedButton(
                                        onClick = { modelManager.deleteModel(activeSpec) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Delete Voice Pack to Free Storage")
                                    }
                                } else {
                                    Button(
                                        onClick = { modelManager.downloadModel(activeSpec) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Download Voice Pack (${activeSpec.estimatedSizeText})")
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "On-device neural models run 100% privately on your device. No document text or audio is ever sent to the network. TalkBack screen reader users can stay on System TTS for standard synthetic voice.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(16.dp))

            // Speech Rate
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Speech Rate", fontWeight = FontWeight.SemiBold)
                }
                Text("${"%.2f".format(ttsSpeed)}x", fontWeight = FontWeight.Bold)
            }
            Slider(
                value = ttsSpeed,
                onValueChange = onTtsSpeedChange,
                valueRange = 0.75f..2.0f,
                steps = 5,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Speech Pitch
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Speech Pitch", fontWeight = FontWeight.SemiBold)
                }
                Text("${"%.2f".format(ttsPitch)}x", fontWeight = FontWeight.Bold)
            }
            Slider(
                value = ttsPitch,
                onValueChange = onTtsPitchChange,
                valueRange = 0.8f..1.5f,
                steps = 7,
                modifier = Modifier.fillMaxWidth()
            )
            if (ttsEngine != TtsEngineType.SYSTEM) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Pitch adjustment applies to System TTS. On-device neural voices speak using the model's natural trained pitch.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Controls the speech rate and voice pitch for in-reader Text-To-Speech. Automatically saved and applied during document playback.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(16.dp))

            // Dynamic Language and Voice Pickers
            if (ttsEngine == TtsEngineType.SYSTEM) {
                val defaultVoice = availableVoices.find { it.isDefault } ?: availableVoices.firstOrNull()
                val defaultLangName = defaultVoice?.languageDisplayName?.ifBlank { "System Default" } ?: "System Default"

                val distinctLanguages = remember(availableVoices, defaultLangName) {
                    val all = availableVoices
                        .map { 
                            val display = it.languageDisplayName.ifBlank { "System Default" }
                            val code = it.languageCode
                            display to code
                        }
                        .distinctBy { it.first }

                    val (defaultLangs, otherLangs) = all.partition { it.first == defaultLangName }
                    defaultLangs + otherLangs.sortedBy { it.first }
                }

                val selectedVoice = availableVoices.find { it.name == selectedVoiceName }
                    ?: availableVoices.find { it.isDefault }
                    ?: availableVoices.firstOrNull()

                val currentLanguage = selectedVoice?.languageDisplayName?.ifBlank {
                    distinctLanguages.firstOrNull()?.first ?: "System Default"
                } ?: (distinctLanguages.firstOrNull()?.first ?: "System Default")

                val voicesInCurrentLanguage = remember(availableVoices, currentLanguage) {
                    val filtered = availableVoices.filter { 
                        it.languageDisplayName == currentLanguage || 
                        (currentLanguage == "System Default" && it.isDefault)
                    }
                    if (filtered.isNotEmpty()) {
                        filtered.sortedWith(compareByDescending<TtsVoiceInfo> { it.isDefault }.thenBy { it.displayName })
                    } else availableVoices
                }

                var langMenuExpanded by remember { mutableStateOf(false) }
                var voiceMenuExpanded by remember { mutableStateOf(false) }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.VolumeUp, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("System Language & Voice Selection", fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Languages and voices loaded from your device's default Text-To-Speech engine. Defaults to your active system voice.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Combo Box 1: Language Selection
                ExposedDropdownMenuBox(
                    expanded = langMenuExpanded,
                    onExpandedChange = { langMenuExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = currentLanguage,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("TTS Language") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = langMenuExpanded) },
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = langMenuExpanded,
                        onDismissRequest = { langMenuExpanded = false }
                    ) {
                        if (distinctLanguages.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("System Default Language") },
                                onClick = { langMenuExpanded = false }
                            )
                        } else {
                            distinctLanguages.forEach { (langName, _) ->
                                DropdownMenuItem(
                                    text = { Text(langName, fontWeight = if (langName == currentLanguage) FontWeight.Bold else FontWeight.Normal) },
                                    onClick = {
                                        langMenuExpanded = false
                                        val firstVoice = availableVoices.firstOrNull { it.languageDisplayName == langName && it.isDefault }
                                            ?: availableVoices.firstOrNull { it.languageDisplayName == langName }
                                        if (firstVoice != null) {
                                            onVoiceChange(firstVoice.name)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Combo Box 2: Voice Selection
                ExposedDropdownMenuBox(
                    expanded = voiceMenuExpanded,
                    onExpandedChange = { voiceMenuExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = selectedVoice?.displayName ?: if (voicesInCurrentLanguage.isEmpty()) "Default System Voice" else "Select Voice",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("TTS Voice") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = voiceMenuExpanded) },
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = voiceMenuExpanded,
                        onDismissRequest = { voiceMenuExpanded = false }
                    ) {
                        if (voicesInCurrentLanguage.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("Default System Voice") },
                                onClick = {
                                    onVoiceChange("")
                                    voiceMenuExpanded = false
                                }
                            )
                        } else {
                            voicesInCurrentLanguage.forEach { voice ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                voice.displayName,
                                                fontWeight = if (voice.name == selectedVoiceName) FontWeight.Bold else FontWeight.Medium
                                            )
                                            Text(voice.name, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    onClick = {
                                        onVoiceChange(voice.name)
                                        voiceMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            } else {
                // Neural Voice Selection (Piper or Kokoro)
                var neuralVoiceMenuExpanded by remember { mutableStateOf(false) }
                val neuralVoices = remember(ttsEngine, availableVoices) {
                    if (availableVoices.isNotEmpty()) availableVoices else {
                        TtsModelCatalog.getModelsForEngine(ttsEngine).map {
                            TtsVoiceInfo(name = it.id, locale = "en-US", displayName = it.displayName)
                        }
                    }
                }
                val selectedNeuralVoice = neuralVoices.find { it.name == selectedVoiceName } ?: neuralVoices.firstOrNull()

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.VolumeUp, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Neural Voice Selection", fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.height(8.dp))

                ExposedDropdownMenuBox(
                    expanded = neuralVoiceMenuExpanded,
                    onExpandedChange = { neuralVoiceMenuExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = selectedNeuralVoice?.displayName ?: "Select Neural Voice",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("On-Device Neural Voice") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = neuralVoiceMenuExpanded) },
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = neuralVoiceMenuExpanded,
                        onDismissRequest = { neuralVoiceMenuExpanded = false }
                    ) {
                        neuralVoices.forEach { voice ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(voice.displayName, fontWeight = if (voice.name == selectedVoiceName) FontWeight.Bold else FontWeight.Medium)
                                        Text(voice.name, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                },
                                onClick = {
                                    onVoiceChange(voice.name)
                                    neuralVoiceMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onTestVoiceClick,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Test Selected Voice")
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(16.dp))

            // Structure Announcement Toggles
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Announce Headings during Speech", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Speaks 'Heading Level X' before reading document headers",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = ttsAnnounceHeadings,
                    onCheckedChange = onTtsAnnounceHeadingsChange
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Announce Page Breaks during Speech", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Speaks 'Page X of Y' when crossing page boundaries",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = ttsAnnouncePageBreaks,
                    onCheckedChange = onTtsAnnouncePageBreaksChange
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Table Speech Reading Mode", fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Choose how TTS reads tables: row-by-row or column-by-column",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf("ROW_WISE" to "Row-wise", "COLUMN_WISE" to "Column-wise", "OFF" to "Off").forEach { (mode, label) ->
                        FilterChip(
                            selected = tableLinearizationMode == mode,
                            onClick = { onTableLinearizationModeChange(mode) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerSettingsContent(
    seekStep: Int,
    onSeekStepChange: (Int) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.FastForward, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Rewind & Fast-Forward Jump Step", fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Configure how many paragraphs or text sections to jump when pressing the Rewind or Fast-Forward buttons in the document reader.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                listOf(1, 2, 3, 5).forEach { stepOption ->
                    FilterChip(
                        selected = seekStep == stepOption,
                        onClick = { onSeekStepChange(stepOption) },
                        label = { Text(if (stepOption == 1) "1 Section" else "$stepOption Sections") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun ScreenReaderTipsContent() {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AccessibilityNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("1:1 Semantic Mapping", fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "• Headings: Landmark headings that include the level, such as Heading level 2. In TalkBack, switch granularity to Headings and swipe to jump between sections.\n• Tables: Speech reads one row at a time, with the header that covers that column. The grid shows the first 12 rows. Inspect reads every row and moves by column.\n• Lists: Announces item number or bullet, including nested level.",
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DiagnosticsSettingsContent(
    onReportBugClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Automatic Crash Collection & Feedback", fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "CORE continuously monitors app stability and automatically dispatches crash reports to Firebase. You can also manually submit reports or suggestions.",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onReportBugClick,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Report a Bug / Send Feedback", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun UpdatesSettingsContent(
    updateStatus: UpdateStatus,
    onCheckForUpdates: () -> Unit,
    onStartUpdate: () -> Unit,
    onCompleteUpdate: () -> Unit,
    onOpenFirebaseAppTester: () -> Unit = {}
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Seamless In-App Updates", fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Updates are delivered directly within the application. If you have the Firebase App Tester app installed, you can also download new beta releases directly from it.",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))

            when (updateStatus) {
                is UpdateStatus.Checking -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Text("Checking for updates...", fontSize = 13.sp)
                    }
                }
                is UpdateStatus.Available -> {
                    Column {
                        Text(
                            text = "A new version of CORE is available (v${updateStatus.availableVersionCode}).",
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = onStartUpdate,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Download & Install Update Now")
                        }
                    }
                }
                is UpdateStatus.Downloading -> {
                    Column {
                        Text("Downloading update: ${updateStatus.progressPercent}%", fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { updateStatus.progressPercent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                is UpdateStatus.ReadyToInstall -> {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Update ready to install!", fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = onCompleteUpdate,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Restart to Complete Update")
                        }
                    }
                }
                is UpdateStatus.UpToDate -> {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("CORE is up to date (Version 1.0.15-beta)", fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onCheckForUpdates,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Check for Updates")
                        }
                    }
                }
                is UpdateStatus.Error -> {
                    Column {
                        Text(updateStatus.message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onCheckForUpdates,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Retry Check for Updates")
                        }
                    }
                }
                UpdateStatus.Idle -> {
                    OutlinedButton(
                        onClick = onCheckForUpdates,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Check for Updates")
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = onOpenFirebaseAppTester,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open Firebase App Tester")
            }
        }
    }
}
