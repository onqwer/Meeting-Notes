package com.onqwer.meetingnotes.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 강조 1색(파랑) + 중립 회색. 장식 없이 절제된 화면.
val Accent = Color(0xFF2F5BD3)

private val Light = lightColorScheme(
    primary = Accent, onPrimary = Color.White,
    primaryContainer = Color(0xFFE6ECFB), onPrimaryContainer = Color(0xFF14295E),
    background = Color(0xFFF7F7F8), surface = Color.White, surfaceVariant = Color(0xFFF0F1F3),
    onSurface = Color(0xFF1C1D20), onSurfaceVariant = Color(0xFF5E626B), outline = Color(0xFFD8DAE0),
    error = Color(0xFFC6352B),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8DA8F2), onPrimary = Color(0xFF0E1E47),
    primaryContainer = Color(0xFF22355F), onPrimaryContainer = Color(0xFFDCE4FB),
    background = Color(0xFF111214), surface = Color(0xFF1A1B1E), surfaceVariant = Color(0xFF24262A),
    onSurface = Color(0xFFE6E7EA), onSurfaceVariant = Color(0xFFA3A7B0), outline = Color(0xFF3A3D43),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
