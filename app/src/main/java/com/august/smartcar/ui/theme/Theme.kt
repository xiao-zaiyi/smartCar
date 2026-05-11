package com.august.smartcar.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFFF0B84B),
    onPrimary = Color(0xFF111111),
    primaryContainer = Color(0xFFFFE8B6),
    onPrimaryContainer = Color(0xFF241A00),
    secondary = Color(0xFF64D2FF),
    onSecondary = Color(0xFF09111A),
    secondaryContainer = Color(0xFF18314A),
    onSecondaryContainer = Color(0xFFD9F2FF),
    tertiary = Color(0xFF8BFFB0),
    background = Color(0xFFF5F7FA),
    surface = Color.White,
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE6EBF2),
    onSurfaceVariant = Color(0xFF4B5A6B),
    error = Color(0xFFE85D75)
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFF0B84B),
    onPrimary = Color(0xFF111111),
    primaryContainer = Color(0xFF3A2A0B),
    onPrimaryContainer = Color(0xFFFFE7B8),
    secondary = Color(0xFF64D2FF),
    onSecondary = Color(0xFF061018),
    secondaryContainer = Color(0xFF17324A),
    onSecondaryContainer = Color(0xFFD7F1FF),
    tertiary = Color(0xFF8BFFB0),
    background = Color(0xFF081019),
    surface = Color(0xFF101A27),
    onSurface = Color(0xFFF3F5F7),
    surfaceVariant = Color(0xFF182435),
    onSurfaceVariant = Color(0xFFB9C7D5),
    error = Color(0xFFFF7A7A)
)

@Composable
fun SmartCarTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.primary.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
