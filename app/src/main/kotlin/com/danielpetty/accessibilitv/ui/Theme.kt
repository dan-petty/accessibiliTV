package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import com.danielpetty.accessibilitv.core.guard.Mood

private val Ink = Color(0xFF10161B)
private val Paper = Color(0xFFE9EFF1)

private val Colors = darkColorScheme(
    primary = Color(0xFF7FD6C2),
    onPrimary = Color(0xFF00382F),
    primaryContainer = Color(0xFF1C4A41),
    onPrimaryContainer = Color(0xFFD0F5EB),
    background = Ink,
    onBackground = Paper,
    surface = Ink,
    onSurface = Paper,
    surfaceVariant = Color(0xFF1E282F),
    onSurfaceVariant = Color(0xFFB9C5CB),
    inverseSurface = Paper,
    inverseOnSurface = Ink,
    border = Color(0xFF6B7A83),
)

/** Sizes for reading from the sofa. */
private val Letters = Typography(
    headlineMedium = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 18.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 15.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
)

/** Always dark, because a bright TV lights up the room. Always silent, because Compose clicks at every press by itself. */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    SoundEffectOnInteraction(enabled = false) {
        MaterialTheme(colorScheme = Colors, typography = Letters) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = RectangleShape,
                colors = SurfaceDefaults.colors(containerColor = Ink, contentColor = Paper),
            ) { content() }
        }
    }
}

val Mood.color: Color
    get() = when (this) {
        Mood.GOOD -> Color(0xFF7FD6C2)
        Mood.CARE -> Color(0xFFFFC66D)
        Mood.BAD -> Color(0xFFFF9A8F)
        Mood.OFF -> Color(0xFF9AA7AE)
    }
