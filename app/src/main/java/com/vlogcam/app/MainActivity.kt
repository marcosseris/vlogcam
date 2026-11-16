package com.vlogcam.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vlogcam.app.camera.CameraEngine
import com.vlogcam.app.data.SettingsRepository
import com.vlogcam.app.ui.CameraScreen
import com.vlogcam.app.ui.SettingsScreen
import com.vlogcam.app.ui.theme.VlogCamTheme
import com.vlogcam.app.ui.theme.VlogColors
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val engine by lazy { CameraEngine(applicationContext) }
    private val repo by lazy { SettingsRepository(applicationContext) }

    private var showSettings by mutableStateOf(false)
    private var uiRotation by mutableFloatStateOf(0f)
    private var surfaceRotation = Surface.ROTATION_0

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val r = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                if (r == surfaceRotation) return
                surfaceRotation = r
                engine.setTargetRotation(r)
                // Rotate icons the short way round so 270° → 0° doesn't spin a full turn.
                val target = r * 90f
                var delta = (target - uiRotation) % 360f
                if (delta > 180f) delta -= 360f
                if (delta < -180f) delta += 360f
                uiRotation += delta
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        setContent {
            VlogCamTheme {
                var cameraGranted by remember { mutableStateOf(hasPermission(Manifest.permission.CAMERA)) }
                var askedOnce by remember { mutableStateOf(false) }
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
                    cameraGranted = result[Manifest.permission.CAMERA] == true || hasPermission(Manifest.permission.CAMERA)
                    askedOnce = true
                }
                // Re-check when returning from system settings.
                LifecycleResumeEffect(Unit) {
                    cameraGranted = hasPermission(Manifest.permission.CAMERA)
                    onPauseOrDispose { }
                }
                LaunchedEffect(Unit) {
                    if (!cameraGranted || !hasPermission(Manifest.permission.RECORD_AUDIO)) {
                        launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                    }
                }

                if (!cameraGranted) {
                    PermissionScreen(askedOnce) {
                        if (askedOnce && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                            )
                        } else {
                            launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                        }
                    }
                } else {
                    CameraApp()
                }
            }
        }
    }

    @Composable
    private fun CameraApp() {
        val settings by repo.settings.collectAsStateWithLifecycle(initialValue = null)
        val state by engine.state.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        val s = settings ?: return

        LaunchedEffect(Unit) { engine.start(this@MainActivity, s) }
        LaunchedEffect(s) { engine.updateSettings(s) }

        BackHandler(enabled = showSettings) { showSettings = false }

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            CameraScreen(
                engine = engine,
                state = state,
                settings = s,
                uiRotation = uiRotation,
                onOpenSettings = { if (!state.isRecording) showSettings = true },
            )
            AnimatedVisibility(
                visible = showSettings,
                enter = slideInHorizontally { it },
                exit = slideOutHorizontally { it },
            ) {
                SettingsScreen(
                    settings = s,
                    caps = state.capabilities,
                    activeConfig = state.activeConfig,
                    onChange = { scope.launch { repo.save(it) } },
                    onBack = { showSettings = false },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
    }

    override fun onPause() {
        orientationListener.disable()
        super.onPause()
    }

    override fun onDestroy() {
        engine.release()
        super.onDestroy()
    }

    /** Volume buttons fire the shutter, like a real camera. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            !showSettings && hasPermission(Manifest.permission.CAMERA)
        ) {
            if (event.repeatCount == 0) engine.shutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hasPermission(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
}

@Composable
private fun PermissionScreen(denied: Boolean, onRequest: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(VlogColors.Background).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.Videocam, null, tint = VlogColors.Accent, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(20.dp))
        Text("VlogCam needs the camera", color = VlogColors.OnSurface, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Text(
            "Allow camera and microphone access to record your trip. Nothing leaves your phone.",
            color = VlogColors.Muted, fontSize = 15.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Button(
            onClick = onRequest,
            colors = ButtonDefaults.buttonColors(containerColor = VlogColors.Accent, contentColor = Color(0xFF231700)),
        ) {
            Text(if (denied) "Open app settings" else "Allow access", fontWeight = FontWeight.SemiBold)
        }
    }
}
