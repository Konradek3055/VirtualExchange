package pl.virtualexchange.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Green = Color(0xFF089981)
val Red = Color(0xFFF23645)
val Gold = Color(0xFFF2B84B)
val AccentBlue = Color(0xFF2962FF)

private val Scheme = darkColorScheme(
    primary = Color(0xFFF0B90B),
    onPrimary = Color(0xFF181A20),
    secondary = Color(0xFF24C8B5),
    onSecondary = Color(0xFF061412),
    background = Color(0xFF0B0E11),
    surface = Color(0xFF161A1E),
    surfaceVariant = Color(0xFF1E2329),
    onBackground = Color(0xFFFFFFFF),
    onSurface = Color(0xFFFFFFFF),
    onSurfaceVariant = Color(0xFF848E9C),
    outline = Color(0xFF2B3139),
)

@Composable
fun VeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
