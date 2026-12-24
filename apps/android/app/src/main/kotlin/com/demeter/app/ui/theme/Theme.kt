package com.demeter.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp

/** Gold for what can be tapped, red for the one tool to use next, and quiet earth tones for the rest. */
object DemeterColors {
    val Harvest = Color(0xFFD9A441)
    val HarvestDeep = Color(0xFF8C6D1F)
    val Sprout = Color(0xFF7CB342)
    val SproutDeep = Color(0xFF4C8C4A)
    val SoilDark = Color(0xFF15140F)
    val Linen = Color(0xFFFAF6EE)
    val LinenSurface = Color(0xFFFFFDF7)

    /** Only for the one tool to use next. White text on it is 4.98:1, in both themes. */
    val UseNext = Color(0xFFD32F2F)
    val Attention = Color(0xFFE6A817)
}

/** Whether something works: always beside an icon and words, never colour alone. */
data class StatusColors(val good: Color, val warning: Color, val broken: Color)

private val DarkScheme: ColorScheme = darkColorScheme(
    primary = DemeterColors.Harvest,
    onPrimary = Color(0xFF241A05),
    primaryContainer = Color(0xFF3D2F0D),
    onPrimaryContainer = Color(0xFFF2DDAE),
    secondary = DemeterColors.Sprout,
    onSecondary = Color(0xFF15290A),
    secondaryContainer = Color(0xFF3D2F0D),
    onSecondaryContainer = Color(0xFFF2DDAE),
    tertiary = DemeterColors.Attention,
    onTertiary = Color(0xFF2A1D00),
    tertiaryContainer = Color(0xFF3E2E08),
    onTertiaryContainer = Color(0xFFF5DFAE),
    background = DemeterColors.SoilDark,
    onBackground = Color(0xFFEAE5D9),
    // Same as the page, so the top bar never looks like a separate strip.
    surface = DemeterColors.SoilDark,
    onSurface = Color(0xFFEAE5D9),
    surfaceVariant = Color(0xFF454236), // the empty part of an amount bar, which has to show on a card
    onSurfaceVariant = Color(0xFFBDB8AA),
    surfaceContainerLowest = Color(0xFF121109),
    surfaceContainerLow = Color(0xFF1C1B13),
    surfaceContainer = Color(0xFF23221A),
    surfaceContainerHigh = Color(0xFF2B2A20),
    surfaceContainerHighest = Color(0xFF26251D), // cards
    surfaceTint = DemeterColors.Harvest,
    inverseSurface = Color(0xFFEAE5D9),
    inverseOnSurface = Color(0xFF201F1A),
    inversePrimary = DemeterColors.HarvestDeep,
    outline = Color(0xFF8A8574), // 4.13:1 vs dark card #26251D, 4.99:1 vs SoilDark — >= 3:1 on every surface it borders
    outlineVariant = Color(0xFF3B382F),
    error = Color(0xFFFF7A50), // 5.97:1 on cards
)

private val LightScheme: ColorScheme = lightColorScheme(
    primary = DemeterColors.HarvestDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF2DDAE),
    onPrimaryContainer = Color(0xFF3D2F0D),
    secondary = DemeterColors.SproutDeep,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF2DDAE),
    onSecondaryContainer = Color(0xFF3D2F0D),
    tertiary = Color(0xFF9C6F00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF7E3B3),
    onTertiaryContainer = Color(0xFF3A2A00),
    background = DemeterColors.Linen,
    onBackground = Color(0xFF201F1A),
    surface = DemeterColors.Linen,
    onSurface = Color(0xFF201F1A),
    surfaceVariant = Color(0xFFEFE8D8),
    onSurfaceVariant = Color(0xFF5B5850),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    // Sheets, menus and dialogs: near-white, so they lift off the cream page.
    surfaceContainerLow = DemeterColors.LinenSurface,
    surfaceContainer = DemeterColors.LinenSurface,
    surfaceContainerHigh = DemeterColors.LinenSurface,
    surfaceContainerHighest = Color.White, // cards
    surfaceTint = DemeterColors.HarvestDeep,
    inverseSurface = Color(0xFF35342E),
    inverseOnSurface = Color(0xFFF5F0E4),
    inversePrimary = DemeterColors.Harvest,
    outline = Color(0xFF827D6D), // 3.82:1 vs Linen — text fields and chips keep a visible border
    outlineVariant = Color(0xFFD8D1BF),
    error = Color(0xFFB33A17),
)

@Composable
fun statusColors(): StatusColors = if (isSystemInDarkTheme()) {
    StatusColors(good = DemeterColors.Sprout, warning = DemeterColors.Attention, broken = Color(0xFFFF7A50))
} else {
    StatusColors(good = DemeterColors.SproutDeep, warning = Color(0xFF9C6F00), broken = Color(0xFFB33A17))
}

/** Material spaces body text out; at these sizes it reads better set closer. */
private val Type = Typography().run {
    copy(
        bodyLarge = bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(letterSpacing = 0.sp),
    )
}

@Composable
fun DemeterTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        typography = Type,
        content = content,
    )
}
