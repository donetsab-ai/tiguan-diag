package com.tiguan.diag.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Bg = Color(0xFF0E1318)
val Panel = Color(0xFF151C24)
val Panel2 = Color(0xFF1A232E)
val TopBar = Color(0xFF0B1015)
val Line = Color(0xFF263241)
val TextMain = Color(0xFFE6EDF3)
val Muted = Color(0xFF8B9BB0)
val Accent = Color(0xFF3D9BFF)
val Accent2 = Color(0xFF1F6FD1)
val OkGreen = Color(0xFF3FB950)
val BadRed = Color(0xFFF85149)
val WarnYellow = Color(0xFFE3A008)
val OilOrange = Color(0xFFF0A020)

private val AppColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Accent2,
    onPrimaryContainer = Color.White,
    secondary = Accent,
    onSecondary = Color.White,
    background = Bg,
    onBackground = TextMain,
    surface = Panel,
    onSurface = TextMain,
    surfaceVariant = Panel2,
    onSurfaceVariant = Muted,
    outline = Line,
    error = BadRed,
    onError = Color.White,
)

@Composable
fun TiguanTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, content = content)
}