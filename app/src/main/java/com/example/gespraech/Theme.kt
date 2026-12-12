package com.example.gespraech

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Light = lightColorScheme(
    primary = Color(0xFF3B5BDB), onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE4FF), onPrimaryContainer = Color(0xFF0B1F6B),
    secondary = Color(0xFF0C8F8F),
    background = Color(0xFFF6F7FB), surface = Color(0xFFF6F7FB),
    surfaceVariant = Color(0xFFE8EBF5), onSurfaceVariant = Color(0xFF444A5E),
    error = Color(0xFFD64545),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9DB2FF), onPrimary = Color(0xFF0B1F6B),
    primaryContainer = Color(0xFF2A3E94), onPrimaryContainer = Color(0xFFDDE4FF),
    secondary = Color(0xFF58D0D0),
    background = Color(0xFF0F1220), surface = Color(0xFF0F1220),
    surfaceVariant = Color(0xFF1D2236), onSurfaceVariant = Color(0xFFB9BFD6),
    error = Color(0xFFFF8A8A),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(26.dp),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        shapes = AppShapes,
        content = content,
    )
}
