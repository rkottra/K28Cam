package io.github.rkottra.k28cam.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF0E5F58),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE8E3),
    onPrimaryContainer = Color(0xFF00201D),
    secondary = Color(0xFF7A5200),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDFA8),
    onSecondaryContainer = Color(0xFF271900),
    background = Color(0xFFF5F7F6),
    onBackground = Color(0xFF181D1C),
    surface = Color(0xFFF5F7F6),
    onSurface = Color(0xFF181D1C),
    surfaceVariant = Color(0xFFE1E8E6),
    onSurfaceVariant = Color(0xFF414947),
    surfaceContainer = Color(0xFFEAEFED),
    surfaceContainerHigh = Color(0xFFE4EAE8),
    surfaceContainerHighest = Color(0xFFDEE5E3),
    outline = Color(0xFF6F7977),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF86D4CA),
    onPrimary = Color(0xFF003732),
    primaryContainer = Color(0xFF004F49),
    onPrimaryContainer = Color(0xFFCDE8E3),
    secondary = Color(0xFFF2BE5C),
    onSecondary = Color(0xFF412D00),
    secondaryContainer = Color(0xFF5D4200),
    onSecondaryContainer = Color(0xFFFFDFA8),
    background = Color(0xFF101514),
    onBackground = Color(0xFFDFE4E2),
    surface = Color(0xFF101514),
    onSurface = Color(0xFFDFE4E2),
    surfaceVariant = Color(0xFF3F4947),
    onSurfaceVariant = Color(0xFFBFC9C6),
    surfaceContainer = Color(0xFF1C2120),
    surfaceContainerHigh = Color(0xFF262B2A),
    surfaceContainerHighest = Color(0xFF313635),
    outline = Color(0xFF899391),
)

@Composable
fun K28CamTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
