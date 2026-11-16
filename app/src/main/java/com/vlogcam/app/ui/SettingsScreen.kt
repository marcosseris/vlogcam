package com.vlogcam.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vlogcam.app.camera.CameraCapabilities
import com.vlogcam.app.data.Bitrate
import com.vlogcam.app.data.FrameRate
import com.vlogcam.app.data.PhotoFormat
import com.vlogcam.app.data.PhotoResolution
import com.vlogcam.app.data.Processing
import com.vlogcam.app.data.Stabilization
import com.vlogcam.app.data.VideoResolution
import com.vlogcam.app.data.VlogSettings
import com.vlogcam.app.ui.theme.VlogColors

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

    Column(
        Modifier
            .fillMaxSize()
            .background(VlogColors.Background)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = VlogColors.OnSurface)
            }
            Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = VlogColors.OnSurface)
        }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
            verticalArrangement = Arrangement.spacedBy(20.dp),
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
                SwitchRow("Level", "Horizon line that turns gold when straight.", settings.showLevel, onChange = { onChange(settings.copy(showLevel = it)) })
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
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(VlogColors.Surface)
            .padding(18.dp),
    ) {
        Text(
            c.cameraName.uppercase() + if (c.physicalLenses > 1) " · ${c.physicalLenses} LENSES" else "",
            color = VlogColors.Muted, fontSize = 12.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            activeConfig.ifEmpty { "—" },
            color = VlogColors.Accent, fontSize = 26.sp, fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Options this lens can't do are dimmed. Changes apply instantly – the line above is what the camera is really using.",
            color = VlogColors.Muted, fontSize = 13.sp,
        )
    }
}

@Composable
private fun Section(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp)) {
            Icon(icon, null, tint = VlogColors.Accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, color = VlogColors.OnSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(VlogColors.Surface)
                .padding(vertical = 6.dp),
        ) { content() }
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
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(title, color = VlogColors.OnSurface, fontSize = 16.sp)
            subtitle?.let {
                Spacer(Modifier.width(6.dp))
                Text(it, color = VlogColors.Muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(VlogColors.SurfaceHigh)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { opt ->
                val isOn = opt == selected
                val canPick = enabled(opt)
                val bg by animateColorAsState(if (isOn) VlogColors.Accent else Color.Transparent, label = "seg")
                val fg = if (isOn) Color(0xFF231700) else VlogColors.OnSurface
                Box(
                    Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(bg)
                        .alpha(if (canPick || isOn) 1f else 0.35f)
                        .clickable(enabled = canPick && !isOn) { onSelect(opt) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label(opt), color = fg, fontSize = 14.sp, textAlign = TextAlign.Center,
                        fontWeight = if (isOn) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
                    )
                }
            }
        }
        if (description != null) {
            AnimatedContent(description, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "desc") { d ->
                Text(d, color = VlogColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, start = 2.dp))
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
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .alpha(if (enabled) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = VlogColors.OnSurface, fontSize = 16.sp)
            description?.let { Text(it, color = VlogColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp)) }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF231700),
                checkedTrackColor = VlogColors.Accent,
                uncheckedThumbColor = VlogColors.Muted,
                uncheckedTrackColor = VlogColors.SurfaceHigh,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun Footnote(text: String) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Box(Modifier.padding(top = 7.dp).size(4.dp).clip(CircleShape).background(VlogColors.Muted))
        Spacer(Modifier.width(10.dp))
        Text(text, color = VlogColors.Muted, fontSize = 13.sp, lineHeight = 18.sp)
    }
}
