package ru.andreygeben.vhssatclient.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

/** Shared dark palette for the TV client, matching the web viewer's blue/green accents. */
object VhsColors {
    val Background = Color(0xFF071219)
    val BackgroundDeep = Color(0xFF091823)
    val Surface = Color(0xFF0F1F2C)
    val SurfaceRaised = Color(0xFF162B3A)
    val TextPrimary = Color(0xFFF1F7FB)
    val TextSecondary = Color(0xFF9DB5C7)
    val TextMuted = Color(0xFF6F8A9E)
    val Blue = Color(0xFF38BDF8)
    val BlueSoft = Color(0xFF7DD3FC)
    val Teal = Color(0xFF2DD4BF)
    val Green = Color(0xFF34D399)
    val Violet = Color(0xFF8B7CF6)
    val Amber = Color(0xFFF6B74A)
    val Rose = Color(0xFFFB7185)
    val Orange = Color(0xFFFB923C)

    /** Curated accents keep the grid colourful without looking like a toy. */
    val ChannelAccents = listOf(
        Color(0xFF38BDF8),
        Color(0xFF34D399),
        Color(0xFF818CF8),
        Color(0xFFFBBF5A),
        Color(0xFFF472B6),
        Color(0xFF2DD4BF),
        Color(0xFF60A5FA),
        Color(0xFFFB923C),
    )
}

private val VhsTvColorScheme = darkColorScheme(
    primary = VhsColors.Blue,
    onPrimary = Color(0xFF031725),
    primaryContainer = Color(0xFF12364D),
    onPrimaryContainer = Color(0xFFD9F2FF),
    inversePrimary = Color(0xFF00658F),
    secondary = Color(0xFF9CB4FF),
    onSecondary = Color(0xFF09142B),
    secondaryContainer = Color(0xFF243269),
    onSecondaryContainer = Color(0xFFDDE4FF),
    tertiary = VhsColors.Teal,
    onTertiary = Color(0xFF03211B),
    tertiaryContainer = Color(0xFF0F3B38),
    onTertiaryContainer = Color(0xFFCFFFF6),
    background = VhsColors.Background,
    onBackground = VhsColors.TextPrimary,
    surface = VhsColors.Surface,
    onSurface = VhsColors.TextPrimary,
    surfaceVariant = VhsColors.SurfaceRaised,
    onSurfaceVariant = VhsColors.TextSecondary,
    surfaceTint = VhsColors.Blue,
    inverseSurface = Color(0xFFDDEBF3),
    inverseOnSurface = Color(0xFF142127),
    error = Color(0xFFFF7187),
    onError = Color(0xFF2A0410),
    errorContainer = Color(0xFF4A1420),
    onErrorContainer = Color(0xFFFFD9DE),
    border = Color(0xFF527184),
    borderVariant = Color(0xFF213A4A),
    scrim = Color(0xCC000000),
)

@Composable
fun VhsTvTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = VhsTvColorScheme, content = content)
}
