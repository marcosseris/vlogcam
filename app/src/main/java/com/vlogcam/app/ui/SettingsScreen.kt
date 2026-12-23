package com.vlogcam.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vlogcam.app.camera.CameraCapabilities
import com.vlogcam.app.data.Bitrate
import com.vlogcam.app.data.FrameRate
import com.vlogcam.app.data.PhotoFormat
import com.vlogcam.app.data.PhotoResolution
import com.vlogcam.app.data.Processing
import com.vlogcam.app.data.Stabilization
import com.vlogcam.app.data.VideoResolution
import com.vlogcam.app.data.VlogSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: VlogSettings,
    caps: CameraCapabilities?,
    activeConfig: String,
    onChange: (VlogSettings) -> Unit,
    onBack: () -> Unit,
) {
    val c = caps ?: CameraCapabilities(cameraName = "Camera")
    val resSupported = if (settings.hdrVideo && c.hdrVideo) c.hdrResolutions else c.sdrResolutions

    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            LargeTopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                },
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                scrollBehavior = scroll,
            )
        },
    ) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(insets)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            SummaryCard(c, activeConfig)

            Section("Video", Icons.Rounded.Videocam) {
                SegmentRow(
                    title = "Resolution",
                    options = VideoResolution.entries,
                    selected = settings.resolution,
                    label = { it.label },
                    enabled = { resSupported.isEmpty() || it in resSupported },
                    onSelect = { onChange(settings.copy(resolution = it)) },
                )
                SegmentRow(
                    title = "Frame rate",
                    subtitle = "fps",
                    options = FrameRate.entries,
                    selected = settings.frameRate,
                    label = { it.label },
                    enabled = { it in c.frameRates },
                    onSelect = { onChange(settings.copy(frameRate = it)) },
                )
                SwitchRow(
                    title = "HDR video",
                    description = if (c.hdrVideo) "10-bit HLG. Keeps bright skies and dark shadows in the same shot."
                    else "Not supported on this lens",
                    checked = settings.hdrVideo && c.hdrVideo,
                    enabled = c.hdrVideo,
                    onChange = { onChange(settings.copy(hdrVideo = it)) },
                )
                SegmentRow(
                    title = "Stabilisation",
                    options = Stabilization.entries,
                    selected = settings.stabilization,
                    label = { it.label },
                    enabled = {
                        when (it) {
                            Stabilization.OFF -> true
                            Stabilization.STANDARD -> c.videoStabilization
                            Stabilization.ENHANCED -> c.previewStabilization
                        }
                    },
                    description = settings.stabilization.description,
                    onSelect = { onChange(settings.copy(stabilization = it)) },
                )
                SwitchRow(
                    title = "Optical stabilisation (OIS)",
                    description = if (c.opticalStabilization) "Moving lens element – sharper low-light footage."
                    else "This lens has no OIS",
                    checked = settings.opticalStabilization && c.opticalStabilization,
                    enabled = c.opticalStabilization,
                    onChange = { onChange(settings.copy(opticalStabilization = it)) },
                )
                SegmentRow(
                    title = "Bitrate",
                    options = Bitrate.entries,
                    selected = settings.bitrate,
                    label = { it.label },
                    description = settings.bitrate.description,
                    onSelect = { onChange(settings.copy(bitrate = it)) },
                )
                SwitchRow(
                    title = "Record audio",
                    description = "Uses a USB-C or Bluetooth mic automatically when connected.",
                    checked = settings.recordAudio,
                    onChange = { onChange(settings.copy(recordAudio = it)) },
                )
            }

            Section("LARP", Icons.Rounded.Videocam) {
                Footnote(
                    "The LARP button next to the resolution records the main camera (4K60) and the ultrawide (4K30) as two files. " +
                        "It uses its own resolution, frame rate and maximum bitrate, without HDR or electronic stabilisation.",
                )
            }

            Section("Photo", Icons.Rounded.CameraAlt) {
                SegmentRow(
                    title = "Format",
                    options = PhotoFormat.entries,
                    selected = settings.photoFormat,
                    label = { it.label },
                    enabled = { it in c.photoFormats },
                    description = settings.photoFormat.description,
                    onSelect = { onChange(settings.copy(photoFormat = it)) },
                )
                SegmentRow(
                    title = "Resolution",
                    options = PhotoResolution.entries,
                    selected = settings.photoResolution,
                    label = { it.label },
                    description = settings.photoResolution.description,
                    onSelect = { onChange(settings.copy(photoResolution = it)) },
                )
            }

            Section("Image processing", Icons.Rounded.AutoAwesome) {
                SegmentRow(
                    title = "Processing",
                    options = Processing.entries,
                    selected = settings.processing,
                    label = { it.label },
                    enabled = {
                        when (it) {
                            Processing.PIXEL -> true
                            else -> c.canDisableNoiseReduction || c.canDisableSharpening
                        }
                    },
                    description = settings.processing.description,
                    onSelect = { onChange(settings.copy(processing = it)) },
                )
                Footnote(
                    "Applies to both photo and video. Natural and Off also skip Google's HDR+ photo merge, " +
                        "so pair them with RAW or a tripod in very dark scenes – or use the moon button for Night.",
                )
            }

            Section("Display", Icons.Rounded.GridOn) {
                SwitchRow("Grid", "Rule-of-thirds guides.", settings.showGrid, onChange = { onChange(settings.copy(showGrid = it)) })
                SwitchRow("Level", "Horizon line that lights up when straight.", settings.showLevel, onChange = { onChange(settings.copy(showLevel = it)) })
                SwitchRow(
                    "Mirror selfie camera",
                    "Save selfie videos as you see them in the viewfinder, instead of true-to-life.",
                    settings.mirrorFrontCamera,
                    onChange = { onChange(settings.copy(mirrorFrontCamera = it)) },
                )
            }

            Section("Tips", Icons.Rounded.Info) {
                Footnote("Volume buttons work as the shutter. Long-press the viewfinder to lock focus and exposure.")
                Footnote("Files are saved to DCIM/VlogCam.")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SummaryCard(c: CameraCapabilities, activeConfig: String) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(24.dp)) {
            Text(
                c.cameraName + if (c.physicalLenses > 1) " · ${c.physicalLenses} lenses" else "",
                style = MaterialTheme.typography.labelLarge,
            )
            Text(activeConfig.ifEmpty { "—" }, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 4.dp))
            Text(
                "Options this lens can't do are dimmed. Changes apply instantly – the line above is what the camera is really using.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun Section(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        }
        Card(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(vertical = 8.dp)) { content() }
        }
    }
}

@Composable
private fun <T> SegmentRow(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    subtitle: String? = null,
    enabled: (T) -> Boolean = { true },
    description: String? = null,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let {
                Spacer(Modifier.width(6.dp))
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(8.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, opt ->
                val isOn = opt == selected
                SegmentedButton(
                    selected = isOn,
                    onClick = { if (!isOn) onSelect(opt) },
                    enabled = isOn || enabled(opt),
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    icon = {},
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                ) { Text(label(opt), maxLines = 1) }
            }
        }
        if (description != null) {
            AnimatedContent(description, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "desc") { d ->
                Text(
                    d, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    description: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = description?.let { { Text(it) } },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                thumbContent = if (checked) {
                    { Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize)) }
                } else null,
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .alpha(if (enabled) 1f else 0.45f),
    )
}

@Composable
private fun Footnote(text: String) {
    Text(
        text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
