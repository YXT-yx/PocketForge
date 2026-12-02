package com.pocketforge.agent.ui.design

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class MuseThemeMode(val label: String) {
    LIGHT("浅色纸感"),
    DARK("深色暖墨"),
    SYSTEM("跟随系统")
}

data class MusePalette(
    val isDark: Boolean,
    val bg: Color,
    val s1: Color,
    val s2: Color,
    val s3: Color,
    val codeSurface: Color,
    val brand: Color,
    val brandSoft: Color,
    val brandBorder: Color,
    val onBrand: Color,
    val ink: Color,
    val onInk: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val divider: Color,
    val cardBorder: Color,
    val success: Color,
    val successSoft: Color,
    val warning: Color,
    val warningSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    // Context-driven Space Accents (Muse Spaces)
    val spaceApk: Color,
    val spaceGit: Color,
    val spaceMemory: Color,
    val spaceMedia: Color,
    val spaceFiles: Color
)

/**
 * PocketForge "Muse Edition" Design System Tokens
 * Inspired by Meta Muse (Alex Cornell):
 * - Anti-AI warm tactile paper & ink aesthetic (Light & Dark adaptive)
 * - Friendly conversational geometry (generous organic radii, subtle warm borders)
 * - Context-aware Space accents for modular mini-apps
 */
object V5Tokens {

    val LightPalette = MusePalette(
        isDark = false,
        bg = Color(0xFFFAF8F5),          // Warm Alabaster Paper
        s1 = Color(0xFFFFFFFF),          // Crisp Elevated Card
        s2 = Color(0xFFF2EFE9),          // Warm Stone (User message bubble & subtle pills)
        s3 = Color(0xFFE7E2D9),          // Tactile Active / Pressed Track
        codeSurface = Color(0xFFF4F1EA), // Soft Warm Code Canvas
        brand = Color(0xFFD9613F),       // Warm Muse Terracotta / Coral Clay
        brandSoft = Color(0x1FD9613F),
        brandBorder = Color(0x52D9613F),
        onBrand = Color(0xFFFFFFFF),
        ink = Color(0xFF1A1917),         // Deep Charcoal Ink (Primary CTA pill)
        onInk = Color(0xFFFAF8F5),
        textPrimary = Color(0xFF1A1917),
        textSecondary = Color(0xFF635F58),
        textMuted = Color(0xFF98938A),
        divider = Color(0x141A1917),
        cardBorder = Color(0x121A1917),
        success = Color(0xFF23865B),
        successSoft = Color(0x1A23865B),
        warning = Color(0xFFC87A19),
        warningSoft = Color(0x1FC87A19),
        danger = Color(0xFFD64545),
        dangerSoft = Color(0x1AD64545),
        spaceApk = Color(0xFF257D5D),    // Botanical Sage
        spaceGit = Color(0xFF34699E),    // Slate Ocean
        spaceMemory = Color(0xFFC47A22), // Warm Ochre
        spaceMedia = Color(0xFFB34F6C),  // Terracotta Rose
        spaceFiles = Color(0xFF6A5D4D)   // Warm Umber
    )

    val DarkPalette = MusePalette(
        isDark = true,
        bg = Color(0xFF141311),          // Cozy Warm Obsidian (never cold blue-black)
        s1 = Color(0xFF1D1C19),          // Elevated Warm Slate
        s2 = Color(0xFF272521),          // Warm Stone Bubble
        s3 = Color(0xFF33312B),          // Active Pill / Sheet Surface
        codeSurface = Color(0xFF191815),
        brand = Color(0xFFE87756),       // Softened Warm Coral
        brandSoft = Color(0x26E87756),
        brandBorder = Color(0x66E87756),
        onBrand = Color(0xFFFFFFFF),
        ink = Color(0xFFF3F0EA),         // Warm Ivory Ink CTA
        onInk = Color(0xFF141311),
        textPrimary = Color(0xFFF3F0EA),
        textSecondary = Color(0xFFA8A39A),
        textMuted = Color(0xFF736E65),
        divider = Color(0x17FFFFFF),
        cardBorder = Color(0x14FFFFFF),
        success = Color(0xFF3FB680),
        successSoft = Color(0x243FB680),
        warning = Color(0xFFE89B38),
        warningSoft = Color(0x24E89B38),
        danger = Color(0xFFEF6464),
        dangerSoft = Color(0x24EF6464),
        spaceApk = Color(0xFF47B88E),
        spaceGit = Color(0xFF6CA5DE),
        spaceMemory = Color(0xFFE69E45),
        spaceMedia = Color(0xFFDF7B98),
        spaceFiles = Color(0xFFB5A48E)
    )

    var isDark by mutableStateOf(false)

    val palette: MusePalette
        get() = if (isDark) DarkPalette else LightPalette

    object Colors {
        val Bg: Color get() = palette.bg
        val S1: Color get() = palette.s1
        val S2: Color get() = palette.s2
        val S3: Color get() = palette.s3
        val CodeSurface: Color get() = palette.codeSurface

        val Brand: Color get() = palette.brand
        val BrandSoft: Color get() = palette.brandSoft
        val BrandBorder: Color get() = palette.brandBorder
        val OnBrand: Color get() = palette.onBrand

        val Ink: Color get() = palette.ink
        val OnInk: Color get() = palette.onInk

        val TextPrimary: Color get() = palette.textPrimary
        val TextSecondary: Color get() = palette.textSecondary
        val TextMuted: Color get() = palette.textMuted
        val Divider: Color get() = palette.divider
        val CardBorder: Color get() = palette.cardBorder

        val Success: Color get() = palette.success
        val SuccessSoft: Color get() = palette.successSoft
        val Warning: Color get() = palette.warning
        val WarningSoft: Color get() = palette.warningSoft
        val Danger: Color get() = palette.danger
        val DangerSoft: Color get() = palette.dangerSoft

        val SpaceApk: Color get() = palette.spaceApk
        val SpaceGit: Color get() = palette.spaceGit
        val SpaceMemory: Color get() = palette.spaceMemory
        val SpaceMedia: Color get() = palette.spaceMedia
        val SpaceFiles: Color get() = palette.spaceFiles
    }

    object Space {
        val xs = 4.dp
        val sm = 8.dp
        val md = 12.dp
        val lg = 16.dp
        val xl = 22.dp
        val xxl = 30.dp
    }

    object Radius {
        val sm = 10.dp
        val md = 16.dp
        val lg = 22.dp
        val xl = 28.dp
        val pill = 999.dp
    }

    object TypeSize {
        val hero = 26.sp
        val display = 21.sp
        val title = 16.sp
        val body = 15.sp
        val caption = 13.sp
        val micro = 11.5.sp
    }
}
