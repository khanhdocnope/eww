package com.localfocusguard.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Bảng màu đồng bộ với desktop (`desktop/src/style.css`), nền OLED #050505. */
object GuardColors {
    val Bg = Color(0xFF050505)
    val Surface = Color(0xFF0D0D0F)
    val Surface2 = Color(0xFF121216)
    val Border = Color(0xFF1C1C21)
    val BorderStrong = Color(0xFF2A2A32)
    val Text = Color(0xFFE8E8EA)
    val Muted = Color(0xFF8A8A93)
    val Accent = Color(0xFF7CFFB2)
    val OnAccent = Color(0xFF04150B)
    val Warn = Color(0xFFFFB86B)
    val Danger = Color(0xFFFF5C5C)
    val Windows = Color(0xFF8AB4FF)
}

private val GuardColorScheme = darkColorScheme(
    primary = GuardColors.Accent,
    onPrimary = GuardColors.OnAccent,
    primaryContainer = GuardColors.Accent,
    onPrimaryContainer = GuardColors.OnAccent,
    secondary = GuardColors.Windows,
    onSecondary = GuardColors.OnAccent,
    background = GuardColors.Bg,
    onBackground = GuardColors.Text,
    surface = GuardColors.Surface,
    onSurface = GuardColors.Text,
    surfaceVariant = GuardColors.Surface2,
    onSurfaceVariant = GuardColors.Muted,
    outline = GuardColors.BorderStrong,
    outlineVariant = GuardColors.Border,
    error = GuardColors.Danger,
    onError = GuardColors.OnAccent,
)

private val GuardTypography = Typography()

@Composable
fun GuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GuardColorScheme,
        typography = GuardTypography,
        content = content,
    )
}
