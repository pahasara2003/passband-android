package com.example.bandscope.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import java.util.Locale

/** Graphite ramp; in radio mode the only hue in the chrome is the needle, picked to stand off every viridis colour. */
object Ink {
    val Bg = Color(0xFF0E0E0F)
    val Surface = Color(0xFF151516)
    val Raised = Color(0xFF1F1F21)
    val Line = Color(0x17EDEDEB)
    val Text = Color(0xFFEDEDEB)
    val Text2 = Color(0xFFA3A3A0)
    val Muted = Color(0xFF6E6E6B)
    val Needle = Color(0xFFFF5A4F)
    val Good = Color(0xFF7FB77E)
    val Bad = Color(0xFFD9695F)

    // Accents of the satellite and tracking modes
    val Lime = Color(0xFFC8FF00)
    val Orange = Color(0xFFFF8000)
    val Pink = Color(0xFFFF4096)
    val Sky = Color(0xFF3CB9FF)
    val Violet = Color(0xFFAC54FF)
}

val Mono = FontFamily.Monospace

@Composable
fun BandscopeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ink.Text,
            onPrimary = Ink.Bg,
            secondary = Ink.Text2,
            background = Ink.Bg,
            onBackground = Ink.Text,
            surface = Ink.Surface,
            onSurface = Ink.Text,
            onSurfaceVariant = Ink.Text2,
            surfaceContainerLow = Ink.Surface,
            surfaceContainer = Ink.Surface,
            surfaceContainerHigh = Ink.Raised,
            surfaceContainerHighest = Ink.Raised,
            outline = Ink.Muted,
            outlineVariant = Ink.Line,
            error = Ink.Bad,
        ),
        content = content,
    )
}

/** 12500 -> "12.5 kHz", 500 -> "500 Hz" */
fun formatHz(hz: Number): String {
    val v = hz.toDouble()
    return when {
        v >= 1e6 -> "${trim(v / 1e6)} MHz"
        v >= 1e3 -> "${trim(v / 1e3)} kHz"
        else -> "${v.toLong()} Hz"
    }
}

fun formatRate(sps: Int) = "${trim(sps / 1e6)} MS/s"

private fun trim(v: Double) = String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')

fun formatDb(db: Float) = "${if (db < 0) "−" else ""}${Math.round(kotlin.math.abs(db))}"
