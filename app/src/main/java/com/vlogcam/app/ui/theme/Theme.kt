package com.vlogcam.app.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Colours that mean the same thing whatever the wallpaper; everything else comes from the Material scheme. */
object VlogColors {
    val Record = Color(0xFFE5383B)
    val OnRecord = Color.White
}

/** Golden-hour amber, for phones without wallpaper colours (before Android 12). */
private val amberScheme = darkColorScheme(
    primary = Color(0xFFFFC24B),
    onPrimary = Color(0xFF412D00),
    primaryContainer = Color(0xFF5D4200),
    onPrimaryContainer = Color(0xFFFFDEA6),
    secondary = Color(0xFFD8C4A0),
    onSecondary = Color(0xFF3B2F15),
    secondaryContainer = Color(0xFF53452A),
    onSecondaryContainer = Color(0xFFF5E0BB),
    tertiary = Color(0xFFB0CFAA),
    onTertiary = Color(0xFF1D361B),
    background = Color(0xFF16130B),
    onBackground = Color(0xFFEAE1D4),
    surface = Color(0xFF16130B),
    onSurface = Color(0xFFEAE1D4),
    surfaceVariant = Color(0xFF4D4639),
    onSurfaceVariant = Color(0xFFD0C5B4),
    surfaceContainerLowest = Color(0xFF110E07),
    surfaceContainerLow = Color(0xFF1F1B13),
    surfaceContainer = Color(0xFF231F17),
    surfaceContainerHigh = Color(0xFF2E2921),
    surfaceContainerHighest = Color(0xFF39342B),
    outline = Color(0xFF998F80),
    outlineVariant = Color(0xFF4D4639),
)

@Composable
fun VlogCamTheme(content: @Composable () -> Unit) {
    // Always dark: a bright interface around a viewfinder makes exposure hard to judge.
    val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamicDarkColorScheme(LocalContext.current) else amberScheme
    MaterialTheme(colorScheme = scheme, content = content)
}
