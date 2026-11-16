package com.vlogcam.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.util.Size
import android.view.HapticFeedbackConstants
import androidx.camera.core.CameraSelector
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BedtimeOff
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Exposure
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.vlogcam.app.camera.CameraEngine
import com.vlogcam.app.camera.EngineState
import com.vlogcam.app.camera.Lens
import com.vlogcam.app.camera.RecordingState
import com.vlogcam.app.data.CaptureMode
import com.vlogcam.app.data.FlashMode
import com.vlogcam.app.data.VlogSettings
import com.vlogcam.app.ui.theme.VlogColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

@Composable
fun CameraScreen(
    engine: CameraEngine,
    state: EngineState,
    settings: VlogSettings,
    uiRotation: Float,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    LaunchedEffect(previewView) { engine.attachPreview(previewView.surfaceProvider) }

    var showEv by remember { mutableStateOf(false) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusKey by remember { mutableStateOf(0) }

    val iconRotation by animateFloatAsState(uiRotation, tween(300), label = "rot")
    val aspect = if (state.mode == CaptureMode.VIDEO) 9f / 16f else 3f / 4f

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // ---------------------------------------------------------------- viewfinder
        Box(
            Modifier
                .align(if (state.mode == CaptureMode.VIDEO) Alignment.Center else Alignment.TopCenter)
                .then(
                    if (state.mode == CaptureMode.PHOTO) {
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(top = 64.dp)
                    } else Modifier,
                )
                .fillMaxWidth()
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(if (state.mode == CaptureMode.PHOTO) 18.dp else 0.dp)),
        ) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

            val stateNow by rememberUpdatedState(state)
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (zoom != 1f) engine.pinchZoom(zoom)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { pos ->
                                if (stateNow.aeAfLocked) engine.unlockFocus()
                                val p = previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                                engine.focusAt(p, lock = false)
                                focusPoint = pos
                                focusKey++
                            },
                            onLongPress = { pos ->
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                val p = previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                                engine.focusAt(p, lock = true)
                                focusPoint = pos
                                focusKey++
                            },
                        )
                    },
            )

            if (settings.showGrid) GridOverlay()
            if (settings.showLevel) LevelOverlay()
            focusPoint?.let { FocusRing(it, focusKey, locked = state.aeAfLocked) }
            ShutterFlash(state.captureCount, state.mode)

            if (state.aeAfLocked) {
                Text(
                    "AE/AF LOCK",
                    color = Color(0xFF231700), fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 72.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(VlogColors.Accent)
                        .clickable { engine.unlockFocus() }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        // ---------------------------------------------------------------- top bar
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(96.dp)) {
                    if (!state.isRecording) {
                        RoundIcon(Icons.Rounded.Settings, "Settings", iconRotation, onClick = onOpenSettings)
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val rec = state.recording
                    if (rec is RecordingState.Active) RecordingPill(rec)
                    else ConfigChip(state.activeConfig, iconRotation, onOpenSettings)
                }
                Row(Modifier.width(96.dp), horizontalArrangement = Arrangement.End) {
                    val caps = state.capabilities
                    val nightAvailable = when (state.mode) {
                        CaptureMode.VIDEO -> caps?.lowLightBoost == true
                        CaptureMode.PHOTO -> caps?.nightPhoto == true
                    }
                    if (nightAvailable) {
                        RoundIcon(
                            if (state.night) Icons.Rounded.Bedtime else Icons.Rounded.BedtimeOff,
                            "Night", iconRotation, active = state.night, onClick = engine::toggleNight,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    if (caps?.hasFlash == true) {
                        if (state.mode == CaptureMode.VIDEO) {
                            RoundIcon(
                                if (state.torchOn) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                                "Torch", iconRotation, active = state.torchOn, onClick = engine::toggleTorch,
                            )
                        } else {
                            RoundIcon(
                                when (state.flash) {
                                    FlashMode.OFF -> Icons.Rounded.FlashOff
                                    FlashMode.AUTO -> Icons.Rounded.FlashAuto
                                    FlashMode.ON -> Icons.Rounded.FlashOn
                                },
                                "Flash", iconRotation, active = state.flash != FlashMode.OFF, onClick = engine::cycleFlash,
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = state.notice != null || state.error != null,
                enter = fadeIn() + slideInVertically(), exit = fadeOut() + slideOutVertically(),
            ) {
                val msg = state.error ?: state.notice.orEmpty()
                Text(
                    msg, color = VlogColors.OnSurface, fontSize = 13.sp,
                    modifier = Modifier
                        .padding(top = 10.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xE61A1C22))
                        .clickable { engine.dismissNotice() }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            LaunchedEffect(state.notice) {
                if (state.notice != null) {
                    delay(6000)
                    engine.dismissNotice()
                }
            }
        }

        // ---------------------------------------------------------------- bottom controls
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(bottom = 16.dp, top = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(showEv) {
                ExposureSlider(state, onChange = engine::setExposure)
            }

            LensRow(state, iconRotation, onSelect = engine::selectLens)
            Spacer(Modifier.height(14.dp))

            AnimatedVisibility(!state.isRecording) {
                ModeSwitcher(state.mode, onSelect = engine::setMode)
            }
            Spacer(Modifier.height(16.dp))

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                    val rec = state.recording
                    if (rec is RecordingState.Active) {
                        RoundIcon(
                            if (rec.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            if (rec.paused) "Resume" else "Pause", iconRotation, size = 56.dp,
                            onClick = engine::togglePause,
                        )
                    } else {
                        GalleryThumb(state.lastMediaUri, iconRotation)
                    }
                }

                ShutterButton(state) {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    engine.shutter()
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        if (!state.isRecording && state.frontLenses.isNotEmpty() && state.backLenses.isNotEmpty()) {
                            RoundIcon(Icons.Rounded.Cameraswitch, "Switch camera", iconRotation, size = 56.dp, onClick = engine::flipCamera)
                        }
                    }
                }
            }
        }

        // Exposure toggle, floating at the right edge of the viewfinder.
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
        ) {
            val ev = state.exposureIndex * state.exposureStep
            RoundIcon(
                Icons.Rounded.Exposure, "Exposure", iconRotation,
                active = showEv || state.exposureIndex != 0,
                badge = if (state.exposureIndex != 0) "%+.1f".format(Locale.US, ev) else null,
                onClick = { showEv = !showEv },
            )
        }
    }
}

// -------------------------------------------------------------------- pieces

@Composable
private fun RoundIcon(
    icon: ImageVector,
    description: String,
    rotation: Float,
    active: Boolean = false,
    size: androidx.compose.ui.unit.Dp = 44.dp,
    badge: String? = null,
    onClick: () -> Unit,
) {
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(if (active) VlogColors.Accent.copy(alpha = 0.22f) else VlogColors.Scrim)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon, description,
                tint = if (active) VlogColors.Accent else Color.White,
                modifier = Modifier.size(size * 0.5f).rotate(rotation),
            )
        }
        badge?.let {
            Text(
                it, fontSize = 10.sp, color = Color(0xFF231700), fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = 10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(VlogColors.Accent)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

@Composable
private fun ConfigChip(text: String, rotation: Float, onClick: () -> Unit) {
    if (text.isEmpty()) return
    Text(
        text,
        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp,
        modifier = Modifier
            .rotate(if (abs(rotation % 180f) > 45f) 0f else rotation)
            .clip(RoundedCornerShape(50))
            .background(VlogColors.Scrim)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun RecordingPill(rec: RecordingState.Active) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot",
    )
    val totalSec = rec.durationNanos / 1_000_000_000L
    val time = "%02d:%02d".format(Locale.US, totalSec / 60, totalSec % 60)
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (rec.paused) VlogColors.Scrim else VlogColors.Record.copy(alpha = 0.9f))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .alpha(if (rec.paused) 1f else pulse)
                .clip(CircleShape)
                .background(Color.White),
        )
        Spacer(Modifier.width(8.dp))
        Text(time, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.width(10.dp))
        AudioMeter(rec.audioLevel)
        if (rec.paused) {
            Spacer(Modifier.width(8.dp))
            Text("PAUSED", color = VlogColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Five-bar mic meter so you can tell the audio is actually being captured. */
@Composable
private fun AudioMeter(level: Float) {
    val smoothed by animateFloatAsState(level.coerceIn(0f, 1f), tween(120), label = "audio")
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(5) { i ->
            val threshold = (i + 1) / 6f
            val on = smoothed * 1.6f >= threshold
            Box(
                Modifier
                    .width(3.dp)
                    .height((6 + i * 2).dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(if (on) Color.White else Color.White.copy(alpha = 0.3f)),
            )
        }
    }
}

private fun zoomLabel(z: Float): String {
    val rounded = (z * 10).roundToInt() / 10f
    return when {
        rounded < 1f -> String.format(Locale.US, "%.1f", rounded).removePrefix("0")
        rounded == rounded.toInt().toFloat() -> rounded.toInt().toString()
        else -> String.format(Locale.US, "%.1f", rounded)
    }
}

@Composable
private fun LensRow(state: EngineState, rotation: Float, onSelect: (Lens) -> Unit) {
    val active = state.activeLens ?: return
    val isFront = active.facing == CameraSelector.LENS_FACING_FRONT
    val lenses = if (isFront) state.frontLenses else state.backLenses
    if (lenses.size <= 1 && !isFront) return

    // The chip that "owns" the current zoom: highest zoom preset on this camera not above the live zoom.
    val sameCamera = lenses.filter { it.cameraId == active.cameraId }
    val owner = sameCamera.filter { it.zoomRatio <= state.zoomRatio + 0.01f }.maxByOrNull { it.zoomRatio }
        ?: sameCamera.minByOrNull { it.zoomRatio }

    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(VlogColors.Scrim)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lenses.forEach { lens ->
            val selected = lens.key == owner?.key
            val size by animateDpAsState(if (selected) 44.dp else 36.dp, label = "lens")
            val bg by animateColorAsState(if (selected) Color(0x33FFFFFF) else Color.Transparent, label = "lensbg")
            val text = when {
                lens.label.isNotEmpty() -> lens.label
                selected -> zoomLabel(state.zoomRatio) + "x"
                else -> zoomLabel(lens.equivalentZoom)
            }
            Box(
                Modifier
                    .height(size)
                    .width(if (lens.label.length > 3) 92.dp else size)
                    .clip(CircleShape)
                    .background(bg)
                    .clickable { onSelect(lens) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text,
                    color = if (selected) VlogColors.Accent else Color.White,
                    fontSize = if (selected) 13.sp else 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.rotate(rotation),
                )
            }
        }
    }
}

@Composable
private fun ModeSwitcher(mode: CaptureMode, onSelect: (CaptureMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(CaptureMode.VIDEO to "VIDEO", CaptureMode.PHOTO to "PHOTO").forEach { (m, label) ->
            val selected = m == mode
            Text(
                label,
                color = if (selected) Color(0xFF231700) else Color.White,
                fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (selected) VlogColors.Accent else Color.Transparent)
                    .clickable { onSelect(m) }
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun ShutterButton(state: EngineState, onClick: () -> Unit) {
    val recording = state.isRecording
    val isVideo = state.mode == CaptureMode.VIDEO
    val innerScale by animateFloatAsState(if (recording) 0.45f else 0.82f, label = "shutterScale")
    val corner by animateFloatAsState(if (recording) 0.22f else 0.5f, label = "shutterCorner")
    val inner by animateColorAsState(if (isVideo) VlogColors.Record else Color.White, label = "shutterColor")
    var pressed by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (pressed) 0.9f else 1f, label = "press")

    Box(
        Modifier
            .size(80.dp)
            .scale(press)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { onClick() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White, radius = size.minDimension / 2 - 3.dp.toPx(), style = Stroke(4.dp.toPx()))
            val side = size.minDimension * innerScale
            drawRoundRect(
                color = if (state.capturing) inner.copy(alpha = 0.5f) else inner,
                topLeft = Offset((size.width - side) / 2, (size.height - side) / 2),
                size = androidx.compose.ui.geometry.Size(side, side),
                cornerRadius = CornerRadius(side * corner),
            )
        }
        if (state.capturing) {
            CircularProgressIndicator(color = VlogColors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(80.dp))
        }
    }
}

@Composable
private fun GalleryThumb(uri: Uri?, rotation: Float) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, uri) {
        value = if (uri == null) null else withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(192, 192), null) }.getOrNull()
        }
    }
    Box(
        Modifier
            .size(52.dp)
            .rotate(rotation)
            .clip(RoundedCornerShape(14.dp))
            .background(VlogColors.SurfaceHigh)
            .border(2.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
            .clickable(enabled = uri != null) { uri?.let { openMedia(context, it) } },
    ) {
        bitmap?.let {
            Image(it.asImageBitmap(), "Last capture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

private fun openMedia(context: Context, uri: Uri) {
    val type = context.contentResolver.getType(uri)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}

@Composable
private fun ExposureSlider(state: EngineState, onChange: (Int) -> Unit) {
    val range = state.exposureRange
    if (range.first == range.last) return
    var local by remember(state.exposureIndex) { mutableFloatStateOf(state.exposureIndex.toFloat()) }
    Row(
        Modifier
            .padding(horizontal = 32.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(50))
            .background(VlogColors.Scrim)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "%+.1f".format(Locale.US, local.roundToInt() * state.exposureStep),
            color = VlogColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(44.dp),
        )
        Slider(
            value = local,
            onValueChange = {
                local = it
                onChange(it.roundToInt())
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = VlogColors.Accent,
                activeTrackColor = VlogColors.Accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            "0", color = Color.White, fontSize = 13.sp,
            modifier = Modifier.clickable { local = 0f; onChange(0) }.padding(8.dp),
        )
    }
}

@Composable
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(alpha = 0.28f)
        val w = 1.dp.toPx()
        for (i in 1..2) {
            val x = size.width * i / 3f
            val y = size.height * i / 3f
            drawLine(c, Offset(x, 0f), Offset(x, size.height), w)
            drawLine(c, Offset(0f, y), Offset(size.width, y), w)
        }
    }
}

/** Device roll from gravity: 0° = upright, positive = rotated clockwise. Null when lying flat. */
@Composable
private fun rememberRoll(): Float? {
    val context = LocalContext.current
    var roll by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
                roll = if (abs(z) > 8.5f) null else Math.toDegrees(atan2(-x.toDouble(), y.toDouble())).toFloat()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        sensor?.let { sm?.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { sm?.unregisterListener(listener) }
    }
    return roll
}

@Composable
private fun LevelOverlay() {
    val roll = rememberRoll() ?: return
    val nearest = (roll / 90f).roundToInt() * 90f
    val deviation = roll - nearest
    if (abs(deviation) > 20f) return
    val level = abs(deviation) < 1f
    val color by animateColorAsState(if (level) VlogColors.Accent else Color.White.copy(alpha = 0.75f), label = "level")
    Canvas(Modifier.fillMaxSize()) {
        val cx = size.width / 2
        val cy = size.height / 2
        val half = size.minDimension * 0.18f
        // Fixed reference ticks aligned with the current orientation.
        rotate(nearest, Offset(cx, cy)) {
            drawLine(Color.White.copy(alpha = 0.5f), Offset(cx - half - 26f, cy), Offset(cx - half - 6f, cy), 2.dp.toPx(), StrokeCap.Round)
            drawLine(Color.White.copy(alpha = 0.5f), Offset(cx + half + 6f, cy), Offset(cx + half + 26f, cy), 2.dp.toPx(), StrokeCap.Round)
        }
        // Live horizon.
        rotate(nearest - deviation, Offset(cx, cy)) {
            drawLine(color, Offset(cx - half, cy), Offset(cx + half, cy), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun FocusRing(pos: Offset, key: Int, locked: Boolean) {
    val alpha = remember { Animatable(0f) }
    val scale = remember { Animatable(1.4f) }
    LaunchedEffect(key) {
        alpha.snapTo(1f)
        scale.snapTo(1.4f)
        scale.animateTo(1f, tween(220))
        if (!locked) {
            delay(1400)
            alpha.animateTo(0f, tween(400))
        }
    }
    LaunchedEffect(locked) { if (!locked && alpha.value > 0f) { delay(1200); alpha.animateTo(0f, tween(400)) } }
    val ringPx = 72.dp
    Box(
        Modifier
            .offset { IntOffset((pos.x - ringPx.toPx() / 2).roundToInt(), (pos.y - ringPx.toPx() / 2).roundToInt()) }
            .size(ringPx)
            .scale(scale.value)
            .alpha(alpha.value)
            .border(1.5.dp, if (locked) VlogColors.Accent else Color.White, CircleShape),
    )
}

@Composable
private fun ShutterFlash(count: Int, mode: CaptureMode) {
    val a = remember { Animatable(0f) }
    LaunchedEffect(count) {
        if (count == 0 || mode != CaptureMode.PHOTO) return@LaunchedEffect
        a.snapTo(0.85f)
        a.animateTo(0f, tween(250))
    }
    if (a.value > 0f) Box(Modifier.fillMaxSize().alpha(a.value).background(Color.Black))
}
