package dev.namdev.billingoauth.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object SampleColors {
    val Brand = Color(0xFF3D6BE0)
    val Ink = Color(0xFF13213A)
    val Warning = Color(0xFFB25E00)
    val WarningBg = Color(0xFFFFF1DC)
    val Danger = Color(0xFFB3261E)
    val DangerBg = Color(0xFFFCE4E2)
    val Info = Color(0xFF2B5DB8)
    val InfoBg = Color(0xFFE3ECFC)
    val Success = Color(0xFF1E7A46)
    val Demo = Color(0xFF7A4FD1)

    /** Neutral letter avatars: providers' real logos and button styles belong in a shipping app, not in a sample. */
    val Google = Color(0xFF4A6FA5)
    val Microsoft = Color(0xFF4F7A5B)
    val Dropbox = Color(0xFF3F6E9E)
}

private val Light = lightColorScheme(
    primary = SampleColors.Brand,
    onPrimary = Color.White,
    secondary = SampleColors.Ink,
    background = Color(0xFFF4F6FB),
    surface = Color.White,
    surfaceVariant = Color(0xFFE9EDF6),
    onSurface = SampleColors.Ink,
    onSurfaceVariant = Color(0xFF4A5672),
    outline = Color(0xFFC5CDDF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9DB7FF),
    onPrimary = Color(0xFF0B1A3D),
    background = Color(0xFF0E1526),
    surface = Color(0xFF172036),
    surfaceVariant = Color(0xFF222D47),
    onSurface = Color(0xFFE6EAF4),
    onSurfaceVariant = Color(0xFFB4BED6),
    outline = Color(0xFF3A4766),
)

@Composable
fun SampleTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
