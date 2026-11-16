package com.vlogcam.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object VlogColors {
    val Accent = Color(0xFFFFC24B)       // golden-hour amber
    val Record = Color(0xFFFF4D4D)
    val Background = Color(0xFF0E0F13)
    val Surface = Color(0xFF181A20)
    val SurfaceHigh = Color(0xFF22252D)
    val OnSurface = Color(0xFFF2F2F5)
    val Muted = Color(0xFF9BA0AB)
    val Scrim = Color(0x99000000)
}

private val scheme = darkColorScheme(
    primary = VlogColors.Accent,
    onPrimary = Color(0xFF231700),
    secondary = VlogColors.Accent,
    background = VlogColors.Background,
    onBackground = VlogColors.OnSurface,
    surface = VlogColors.Surface,
    onSurface = VlogColors.OnSurface,
    surfaceVariant = VlogColors.SurfaceHigh,
    onSurfaceVariant = VlogColors.Muted,
    error = VlogColors.Record,
)

@Composable
fun VlogCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
