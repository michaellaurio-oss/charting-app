package com.laurio.charting.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Navy = Color(0xFF1F4E79)
val Blue = Color(0xFF2E75B6)
val AlertRed = Color(0xFFB3261E)
val AlertRedBg = Color(0xFFFDECEA)
val OkGreen = Color(0xFF2E7D32)
val OkGreenBg = Color(0xFFE8F5E9)
val WarnAmber = Color(0xFF8A5A00)
val WarnAmberBg = Color(0xFFFFF4E0)
val Muted = Color(0xFF6B7280)
val SourceBg = Color(0xFFEAF2FB)

private val Colors = lightColorScheme(
    primary = Navy,
    secondary = Blue,
    error = AlertRed,
    background = Color(0xFFF7F8FA),
    surface = Color.White,
)

@Composable
fun ChartingTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
