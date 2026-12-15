package me.kelstar.deskpad.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val DeskPadDarkColorScheme = darkColorScheme(
    primary = CyanAccent,
    onPrimary = VoidBlack,
    primaryContainer = CyanMuted,
    onPrimaryContainer = TextPrimary,
    secondary = EmeraldOk,
    onSecondary = VoidBlack,
    background = VoidBlack,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = SurfaceOutline,
    error = RoseError,
    onError = VoidBlack,
)

@Composable
fun DeskPadTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DeskPadDarkColorScheme,
        typography = Typography,
        content = content,
    )
}
