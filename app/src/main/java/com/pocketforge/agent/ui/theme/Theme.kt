package com.pocketforge.agent.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.pocketforge.agent.ui.design.MuseThemeMode
import com.pocketforge.agent.ui.design.V5Tokens

/**
 * Dynamic reactive bridge mapped onto the Muse Adaptive Palette
 * so IDE, GitHub, and Markdown renderers switch cleanly between Light & Dark modes.
 */
object StudioColors {
    val BgCanvas: Color get() = V5Tokens.Colors.Bg
    val BgRail: Color get() = V5Tokens.Colors.S1
    val BgSurface: Color get() = V5Tokens.Colors.S1
    val BgElevated: Color get() = V5Tokens.Colors.S2
    val BgTerminal: Color get() = V5Tokens.Colors.CodeSurface
    val BgInput: Color get() = V5Tokens.Colors.S2

    val BorderSubtle: Color get() = V5Tokens.Colors.Divider
    val BorderHighlight: Color get() = V5Tokens.Colors.CardBorder
    val BorderAccent: Color get() = V5Tokens.Colors.Brand

    val AccentIndigo: Color get() = V5Tokens.Colors.Brand
    val AccentIndigoGlow: Color get() = V5Tokens.Colors.Brand
    val AccentCyan: Color get() = V5Tokens.Colors.SpaceGit
    val AccentEmerald: Color get() = V5Tokens.Colors.Success
    val AccentAmber: Color get() = V5Tokens.Colors.Warning
    val AccentRose: Color get() = V5Tokens.Colors.Danger
    val AccentViolet: Color get() = V5Tokens.Colors.SpaceMedia

    val TextPrimary: Color get() = V5Tokens.Colors.TextPrimary
    val TextSecondary: Color get() = V5Tokens.Colors.TextSecondary
    val TextMuted: Color get() = V5Tokens.Colors.TextMuted
}

private fun buildLightScheme() = lightColorScheme(
    primary = V5Tokens.LightPalette.ink,
    onPrimary = V5Tokens.LightPalette.onInk,
    primaryContainer = V5Tokens.LightPalette.brandSoft,
    onPrimaryContainer = V5Tokens.LightPalette.textPrimary,
    secondary = V5Tokens.LightPalette.brand,
    onSecondary = Color.White,
    secondaryContainer = V5Tokens.LightPalette.s2,
    onSecondaryContainer = V5Tokens.LightPalette.textPrimary,
    tertiary = V5Tokens.LightPalette.success,
    background = V5Tokens.LightPalette.bg,
    onBackground = V5Tokens.LightPalette.textPrimary,
    surface = V5Tokens.LightPalette.s1,
    onSurface = V5Tokens.LightPalette.textPrimary,
    surfaceVariant = V5Tokens.LightPalette.s2,
    onSurfaceVariant = V5Tokens.LightPalette.textSecondary,
    surfaceContainerLow = V5Tokens.LightPalette.s1,
    surfaceContainer = V5Tokens.LightPalette.s2,
    surfaceContainerHigh = V5Tokens.LightPalette.s3,
    outline = V5Tokens.LightPalette.divider,
    error = V5Tokens.LightPalette.danger
)

private fun buildDarkScheme() = darkColorScheme(
    primary = V5Tokens.DarkPalette.ink,
    onPrimary = V5Tokens.DarkPalette.onInk,
    primaryContainer = V5Tokens.DarkPalette.brandSoft,
    onPrimaryContainer = V5Tokens.DarkPalette.textPrimary,
    secondary = V5Tokens.DarkPalette.brand,
    onSecondary = Color.White,
    secondaryContainer = V5Tokens.DarkPalette.s2,
    onSecondaryContainer = V5Tokens.DarkPalette.textPrimary,
    tertiary = V5Tokens.DarkPalette.success,
    background = V5Tokens.DarkPalette.bg,
    onBackground = V5Tokens.DarkPalette.textPrimary,
    surface = V5Tokens.DarkPalette.s1,
    onSurface = V5Tokens.DarkPalette.textPrimary,
    surfaceVariant = V5Tokens.DarkPalette.s2,
    onSurfaceVariant = V5Tokens.DarkPalette.textSecondary,
    surfaceContainerLow = V5Tokens.DarkPalette.s1,
    surfaceContainer = V5Tokens.DarkPalette.s2,
    surfaceContainerHigh = V5Tokens.DarkPalette.s3,
    outline = V5Tokens.DarkPalette.divider,
    error = V5Tokens.DarkPalette.danger
)

private val MuseTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = V5Tokens.TypeSize.display,
        lineHeight = 29.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = V5Tokens.TypeSize.title,
        lineHeight = 23.sp,
        letterSpacing = (-0.15).sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = V5Tokens.TypeSize.body,
        lineHeight = 23.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = V5Tokens.TypeSize.caption,
        lineHeight = 19.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = V5Tokens.TypeSize.micro,
        lineHeight = 16.sp
    )
)

@Composable
fun PocketForgeTheme(
    uiScale: Float = 0.92f,
    themeMode: MuseThemeMode = MuseThemeMode.LIGHT,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        MuseThemeMode.LIGHT -> false
        MuseThemeMode.DARK -> true
        MuseThemeMode.SYSTEM -> systemDark
    }
    V5Tokens.isDark = useDark

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !useDark
                controller.isAppearanceLightNavigationBars = !useDark
            }
        }
    }

    val baseDensity = LocalDensity.current
    val clamped = uiScale.coerceIn(0.68f, 1.15f)
    val scaledDensity = Density(
        density = baseDensity.density * clamped,
        fontScale = baseDensity.fontScale * clamped
    )

    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalContentColor provides V5Tokens.Colors.TextPrimary
    ) {
        MaterialTheme(
            colorScheme = if (useDark) buildDarkScheme() else buildLightScheme(),
            typography = MuseTypography,
            content = content
        )
    }
}
