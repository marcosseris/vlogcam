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
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.vlogcam.app.camera.CameraEngine
import com.vlogcam.app.camera.EngineState
import com.vlogcam.app.camera.LarpState
import com.vlogcam.app.camera.Lens
import com.vlogcam.app.camera.RecordingState
import com.vlogcam.app.data.CaptureMode
import com.vlogcam.app.data.FlashMode
import com.vlogcam.app.data.VlogSettings
import com.vlogcam.app.ui.theme.VlogColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
    val larp = state.larp
    val showMainOnly = larp != null && !larp.liveUltrawide && state.isRecording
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
            if (state.larp != null) {
                LarpPreview(engine, Modifier.fillMaxSize())
                if (showMainOnly) LarpMainView(engine, Modifier.fillMaxSize())
            } else {
                AndroidView(
                    factory = {
                        // The view outlives its time on screen, so detach it from the holder it was last in.
                        (previewView.parent as? ViewGroup)?.removeView(previewView)
                        previewView
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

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
                            onTap = tap@{ pos ->
                                if (stateNow.larp != null) return@tap
                                if (stateNow.aeAfLocked) engine.unlockFocus()
                                val p = previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                                engine.focusAt(p, lock = false)
                                focusPoint = pos
                                focusKey++
                            },
                            onLongPress = press@{ pos ->
                                if (stateNow.larp != null) return@press
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                val p = previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                                engine.focusAt(p, lock = true)
                                focusPoint = pos
                                focusKey++
                            },
                        )
                    },
            )

            if (larp != null && !showMainOnly) LarpOverlay(larp, state.zoomRatio, settings.showGrid) else if (settings.showGrid) GridOverlay()
            if (settings.showLevel) LevelOverlay()
            if (larp == null) focusPoint?.let { FocusRing(it, focusKey, locked = state.aeAfLocked) }
            ShutterFlash(state.captureCount, state.mode)

            if (state.aeAfLocked) {
                Surface(
                    onClick = engine::unlockFocus,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp),
                ) {
                    Text(
                        "AE/AF lock", style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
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
                if (!state.isRecording) {
                    RoundIcon(Icons.Rounded.Settings, "Settings", iconRotation, onClick = onOpenSettings)
                } else {
                    Spacer(Modifier.width(48.dp))
                }
                Row(
                    Modifier.weight(1f).padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val rec = state.recording
                    if (rec is RecordingState.Active) RecordingPill(rec)
                    else ConfigChip(state.activeConfig, onOpenSettings, Modifier.weight(1f, fill = false))
                    if (state.larp != null || (state.backLenses.isNotEmpty() && !state.isRecording)) {
                        LarpButton(on = state.larp != null, enabled = !state.isRecording) {
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            engine.toggleLarp()
                        }
                    }
                }
                Row(Modifier.widthIn(min = 48.dp), horizontalArrangement = Arrangement.End) {
                    val caps = state.capabilities
                    val nightAvailable = larp == null && when (state.mode) {
                        CaptureMode.VIDEO -> caps?.lowLightBoost == true
                        CaptureMode.PHOTO -> caps?.nightPhoto == true
                    }
                    if (nightAvailable) {
                        RoundIcon(
                            if (state.night) Icons.Rounded.Bedtime else Icons.Rounded.BedtimeOff,
                            "Night", iconRotation, active = state.night, onClick = engine::toggleNight,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    if (larp?.hasFlash ?: (caps?.hasFlash == true)) {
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
                // Keep the last message while the banner slides away.
                var shown by remember { mutableStateOf("") }
                (state.error ?: state.notice)?.let { shown = it }
                val isError = state.error != null
                Surface(
                    onClick = { engine.dismissNotice() },
                    shape = MaterialTheme.shapes.large,
                    color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth(),
                ) {
                    Row(Modifier.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Info, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(shown, style = MaterialTheme.typography.bodyMedium)
                    }
                }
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
                    if (rec is RecordingState.Active && larp != null) {
                        // LARP takes can't be paused.
                    } else if (rec is RecordingState.Active) {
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
                        if (!state.isRecording && larp == null && state.frontLenses.isNotEmpty() && state.backLenses.isNotEmpty()) {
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

/** Controls sit on live video, so their containers let a little of it through. */
private val overlayColor: Color
    @Composable get() = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f)

@Composable
private fun RoundIcon(
    icon: ImageVector,
    description: String,
    rotation: Float,
    active: Boolean = false,
    size: Dp = 48.dp,
    badge: String? = null,
    onClick: () -> Unit,
) {
    BadgedBox(
        badge = {
            badge?.let {
                Badge(
                    // Buttons sit at the screen edge, so keep it over the icon rather than hanging off the side.
                    modifier = Modifier.offset(x = (-14).dp),
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                ) { Text(it) }
            }
        },
    ) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(size),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (active) MaterialTheme.colorScheme.primary else overlayColor,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            Icon(icon, description, Modifier.size(24.dp).rotate(rotation))
        }
    }
}

@Composable
private fun ConfigChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (text.isEmpty()) return
    Surface(
        onClick = onClick, shape = CircleShape, color = overlayColor,
        contentColor = MaterialTheme.colorScheme.onSurface, modifier = modifier,
    ) {
        Text(
            text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** Turns the ultrawide viewfinder with 4K60 main camera recording on and off. Red while on. */
@Composable
private fun LarpButton(on: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val container by animateColorAsState(if (on) VlogColors.Record else overlayColor, label = "larp")
    val content by animateColorAsState(if (on) VlogColors.OnRecord else MaterialTheme.colorScheme.onSurface, label = "larpText")
    Surface(
        checked = on,
        onCheckedChange = { onToggle() },
        enabled = enabled,
        shape = CircleShape,
        color = container,
        contentColor = content,
        border = if (on) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Text(
            "LARP", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** Live ultrawide picture. The camera turns the landscape buffer upright itself. */
@Composable
private fun LarpPreview(engine: CameraEngine, modifier: Modifier) {
    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                holder.setFixedSize(LARP_PREVIEW.width, LARP_PREVIEW.height)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        // It can briefly report the on-screen size first, which the camera wouldn't accept.
                        if (width == LARP_PREVIEW.width && height == LARP_PREVIEW.height) engine.attachLarpPreview(holder.surface)
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) = engine.detachLarpPreview()
                })
            }
        },
        modifier = modifier,
    )
}

private val LARP_PREVIEW = Size(1920, 1080)

/** What's being recorded, for takes where the ultrawide has to be off. Covers the ultrawide view. */
@Composable
private fun LarpMainView(engine: CameraEngine, modifier: Modifier) {
    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                setZOrderMediaOverlay(true)
                holder.setFixedSize(LARP_MAIN_VIEW.width, LARP_MAIN_VIEW.height)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        if (width == LARP_MAIN_VIEW.width && height == LARP_MAIN_VIEW.height) {
                            engine.setLarpMainView(holder.surface, LARP_MAIN_VIEW)
                        }
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) = engine.setLarpMainView(null, LARP_MAIN_VIEW)
                })
            }
        },
        modifier = modifier,
    )
}

private val LARP_MAIN_VIEW = Size(1080, 1920)

/** Outlines what the main camera is recording within the ultrawide picture. */
@Composable
private fun LarpOverlay(larp: LarpState, zoom: Float, showGrid: Boolean) {
    if (!larp.ready) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = VlogColors.Record)
        }
        return
    }
    val fraction = (larp.mainFraction / zoom).coerceIn(0.02f, 1f)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val width = maxWidth * fraction
        val height = maxHeight * fraction
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width * fraction
            val h = size.height * fraction
            val left = (size.width - w) / 2
            val top = (size.height - h) / 2
            clipRect(left, top, left + w, top + h, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.35f)) }
        }
        Box(Modifier.size(width, height).border(2.dp, VlogColors.Record)) {
            if (showGrid) GridOverlay()
        }
        FeedLabel(
            "Main ${zoomLabel(zoom)}x · ${larp.mainLabel}", VlogColors.Record, VlogColors.OnRecord,
            Modifier.offset(y = -height / 2 - 18.dp),
        )
        FeedLabel(
            "Ultrawide · view only", overlayColor, MaterialTheme.colorScheme.onSurface,
            Modifier.align(Alignment.TopStart).padding(12.dp),
        )
    }
}

@Composable
private fun FeedLabel(text: String, container: Color, content: Color, modifier: Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.small, color = container, contentColor = content) {
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(8.dp, 4.dp))
    }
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
            .clip(CircleShape)
            .background(if (rec.paused) MaterialTheme.colorScheme.surfaceContainerHigh else VlogColors.Record)
            .padding(horizontal = 12.dp, vertical = 8.dp),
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
        Text(time, color = Color.White, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
        Spacer(Modifier.width(10.dp))
        AudioMeter(rec.audioLevel)
        if (rec.paused) {
            Spacer(Modifier.width(8.dp))
            Text("Paused", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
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
    val larp = state.larp != null
    val active = (if (larp) state.larpLenses.firstOrNull() else state.activeLens) ?: return
    val isFront = active.facing == CameraSelector.LENS_FACING_FRONT
    val lenses = if (larp) state.larpLenses else if (isFront) state.frontLenses else state.backLenses
    if (lenses.size <= 1 && !isFront) return

    // The chip that "owns" the current zoom: highest zoom preset on this camera not above the live zoom.
    val sameCamera = lenses.filter { it.cameraId == active.cameraId }
    val owner = sameCamera.filter { it.zoomRatio <= state.zoomRatio + 0.01f }.maxByOrNull { it.zoomRatio }
        ?: sameCamera.minByOrNull { it.zoomRatio }

    Row(
        Modifier
            .clip(CircleShape)
            .background(overlayColor)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lenses.forEach { lens ->
            val selected = lens.key == owner?.key
            val size by animateDpAsState(if (selected) 48.dp else 40.dp, label = "lens")
            val bg by animateColorAsState(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, label = "lensbg")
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
                    color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.rotate(rotation),
                )
            }
        }
    }
}

@Composable
private fun ModeSwitcher(mode: CaptureMode, onSelect: (CaptureMode) -> Unit) {
    val modes = listOf(
        Triple(CaptureMode.VIDEO, "Video", Icons.Rounded.Videocam),
        Triple(CaptureMode.PHOTO, "Photo", Icons.Rounded.PhotoCamera),
    )
    SingleChoiceSegmentedButtonRow(Modifier.width(240.dp)) {
        modes.forEachIndexed { i, (m, label, icon) ->
            SegmentedButton(
                selected = m == mode,
                onClick = { onSelect(m) },
                shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                colors = SegmentedButtonDefaults.colors(inactiveContainerColor = overlayColor),
                icon = { Icon(icon, null, Modifier.size(SegmentedButtonDefaults.IconSize)) },
            ) { Text(label) }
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
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, strokeWidth = 3.dp, modifier = Modifier.size(80.dp))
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
            .size(56.dp)
            .rotate(rotation)
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(2.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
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
            .clip(CircleShape)
            .background(overlayColor)
            .padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "%+.1f".format(Locale.US, local.roundToInt() * state.exposureStep),
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.width(44.dp),
        )
        Slider(
            value = local,
            onValueChange = {
                local = it
                onChange(it.roundToInt())
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { local = 0f; onChange(0) }) { Text("Reset") }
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
    val color by animateColorAsState(if (level) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.75f), label = "level")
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
            .border(1.5.dp, if (locked) MaterialTheme.colorScheme.primary else Color.White, CircleShape),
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
