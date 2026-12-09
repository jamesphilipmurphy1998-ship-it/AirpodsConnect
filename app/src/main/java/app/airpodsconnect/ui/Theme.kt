package app.airpodsconnect.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val White = Color(0xFFFFFFFF)
private val Grey50 = Color(0xFFF7F7F8)
private val Grey100 = Color(0xFFF0F0F2)
private val Grey200 = Color(0xFFE6E6E9)
private val Grey300 = Color(0xFFD4D4D8)
private val Grey600 = Color(0xFF6B6B72)
private val Ink = Color(0xFF1C1C1E)

/** White and light-grey scheme, always light (ignores system dark mode and wallpaper colours). */
private val AppColors = lightColorScheme(
    primary = Ink,
    onPrimary = White,
    secondary = Grey600,
    onSecondary = White,
    background = White,
    onBackground = Ink,
    surface = White,
    onSurface = Ink,
    surfaceVariant = Grey100,
    onSurfaceVariant = Grey600,
    surfaceTint = White,
    surfaceContainerLowest = White,
    surfaceContainerLow = Grey50,
    surfaceContainer = Grey100,
    surfaceContainerHigh = Grey100,
    surfaceContainerHighest = Grey100,
    outline = Grey300,
    outlineVariant = Grey200,
    secondaryContainer = Grey200,
    onSecondaryContainer = Ink,
    primaryContainer = Grey200,
    onPrimaryContainer = Ink,
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, content = content)
}
