package com.obdmagic.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Palette {
    val Regen = Color(0xFFFF6D00)
    val RegenDeep = Color(0xFFD84315)
    val Likely = Color(0xFFFFB300)
    val Ok = Color(0xFF2ECC71)
    val Muted = Color(0xFF7F8C8D)
    val Error = Color(0xFFE74C3C)
}

private val scheme = darkColorScheme(
    primary = Color(0xFFF39C12),
    onPrimary = Color(0xFF1B1B1B),
    secondary = Color(0xFF5DADE2),
    background = Color(0xFF101418),
    surface = Color(0xFF161B21),
    surfaceVariant = Color(0xFF222A33),
    surfaceContainer = Color(0xFF1A2027),
)

@Composable
fun ObdTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)
