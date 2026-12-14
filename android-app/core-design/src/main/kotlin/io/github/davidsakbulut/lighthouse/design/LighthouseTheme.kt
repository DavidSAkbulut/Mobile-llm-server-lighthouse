package io.github.davidsakbulut.lighthouse.design

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Palette from the WebGUI mockup (OLED black + emerald), shared with webgui/tailwind.config.js. */
object LighthouseColors {
    val Background = Color(0xFF050505)
    val Surface = Color(0xFF141416)
    val Elevated = Color(0xFF1C1C1F)
    val Border = Color(0xFF222226)
    val Text = Color(0xFFF8FAFC)
    val Muted = Color(0xFF9CA3AF)
    val Accent = Color(0xFF00D084)
    val Purple = Color(0xFF8B5CF6)
    val Danger = Color(0xFFF87171)
    /** Navy field behind the ukiyo-e emblem. */
    val EmblemNavy = Color(0xFF0F2B48)
}

private val ColorScheme = darkColorScheme(
    primary = LighthouseColors.Accent,
    onPrimary = Color.Black,
    secondary = LighthouseColors.Purple,
    background = LighthouseColors.Background,
    onBackground = LighthouseColors.Text,
    surface = LighthouseColors.Surface,
    onSurface = LighthouseColors.Text,
    surfaceVariant = LighthouseColors.Elevated,
    onSurfaceVariant = LighthouseColors.Muted,
    outline = LighthouseColors.Border,
    error = LighthouseColors.Danger,
)

@Composable
fun LighthouseTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = ColorScheme, content = content)
}
