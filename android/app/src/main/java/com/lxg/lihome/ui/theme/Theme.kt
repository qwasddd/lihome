package com.lxg.lihome.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

// Static brand / status swatches.
val SignalBlue = Color(0xFF3B4A6B)
val SignalCyan = Color(0xFF2B7FB8)
val SignalGreen = Color(0xFF2E9E7B)
val SignalCoral = Color(0xFFE06A5A)

// Semantic status colors shared by smart-home cards (air quality, online state, alerts).
val StatusGood = Color(0xFF2E9E7B)
val StatusModerate = Color(0xFFDD9134)
val StatusPoor = Color(0xFFE06A5A)
val StatusOnline = Color(0xFF34B37E)

// Five tonal surface steps (L0 page, L1 group, L2 card, L3 inset, L4 selected).
// Cards (L2) are elevated white on a soft grey page (L0), following the
// "white card floating on wallpaper" hierarchy used by Mi Home / Apple Home.
private val LightL0 = Color(0xFFF3F5F9)
private val LightL1 = Color(0xFFF9FAFC)
private val LightL2 = Color(0xFFFFFFFF)
private val LightL3 = Color(0xFFF0F3F8)
private val LightL4 = Color(0xFFE4EAF3)
private val LightOn = Color(0xFF1B2230)
private val LightOnVariant = Color(0xFF6B7585)

private val DarkL0 = Color(0xFF0E1117)
private val DarkL1 = Color(0xFF161B24)
private val DarkL2 = Color(0xFF1D232E)
private val DarkL3 = Color(0xFF262E3C)
private val DarkL4 = Color(0xFF313B4C)
private val DarkOn = Color(0xFFE8EDF5)
private val DarkOnVariant = Color(0xFFA7B0BE)

/**
 * Material You accent options. Each one carries a light pair (primary/container)
 * and a dark pair so switching colours works in both day and night themes.
 */
enum class Accent(
    val label: String,
    val primary: Color,
    val container: Color,
    val darkPrimary: Color,
    val darkContainer: Color,
) {
    Blue("蓝灰", SignalBlue, Color(0xFFDCE8FB), Color(0xFFA9C4F5), Color(0xFF263A5C)),
    Cyan("青蓝", Color(0xFF246C7A), Color(0xFFD9EEF2), Color(0xFF8FD3E0), Color(0xFF1D4A54)),
    Purple("暮紫", Color(0xFF5A4A7A), Color(0xFFE6E0F4), Color(0xFFCBB9F2), Color(0xFF3E3257)),
    Coral("珊瑚", Color(0xFF9B4B3F), Color(0xFFF6E2DE), Color(0xFFFFB4A5), Color(0xFF5C2E26)),
}

private fun scheme(accent: Accent, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = accent.darkPrimary,
        onPrimary = Color(0xFF0D1219),
        primaryContainer = accent.darkContainer,
        onPrimaryContainer = accent.darkPrimary,
        inversePrimary = accent.primary,
        secondary = accent.darkPrimary,
        onSecondary = Color(0xFF0D1219),
        secondaryContainer = accent.darkContainer,
        onSecondaryContainer = accent.darkPrimary,
        tertiary = accent.darkPrimary,
        onTertiary = Color(0xFF0D1219),
        tertiaryContainer = accent.darkContainer,
        onTertiaryContainer = accent.darkPrimary,
        background = DarkL0,
        onBackground = DarkOn,
        surface = DarkL2,
        onSurface = DarkOn,
        surfaceVariant = DarkL3,
        onSurfaceVariant = DarkOnVariant,
        surfaceContainerLowest = DarkL0,
        surfaceContainerLow = DarkL1,
        surfaceContainer = DarkL2,
        surfaceContainerHigh = DarkL3,
        surfaceContainerHighest = DarkL4,
        outline = DarkL4,
        outlineVariant = DarkL4,
    )
} else {
    lightColorScheme(
        primary = accent.primary,
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = accent.container,
        onPrimaryContainer = accent.primary,
        inversePrimary = accent.darkPrimary,
        secondary = accent.primary,
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = accent.container,
        onSecondaryContainer = accent.primary,
        tertiary = accent.primary,
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = accent.container,
        onTertiaryContainer = accent.primary,
        background = LightL0,
        onBackground = LightOn,
        surface = LightL2,
        onSurface = LightOn,
        surfaceVariant = LightL3,
        onSurfaceVariant = LightOnVariant,
        surfaceContainerLowest = LightL0,
        surfaceContainerLow = LightL1,
        surfaceContainer = LightL2,
        surfaceContainerHigh = LightL3,
        surfaceContainerHighest = LightL4,
        outline = LightL4,
        outlineVariant = LightL4,
    )
}

/** User-selectable day/night preference; `System` follows the device setting. */
enum class ThemeMode(val label: String) {
    System("跟随系统"),
    Light("浅色"),
    Dark("深色"),
}

@Composable
fun zControlTheme(
    accent: Accent = Accent.Blue,
    themeMode: ThemeMode = ThemeMode.System,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    MaterialTheme(
        colorScheme = scheme(accent, dark),
        content = content,
    )
}

@Composable
fun zControlTheme(
    accent: Accent = Accent.Blue,
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = scheme(accent, darkTheme),
        content = content,
    )
}

// Tonal surfaces resolved from the active theme, so accent + day/night switching
// propagates to every card without touching individual screens.
val L0: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerLowest

val L1: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerLow

val L2: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer

val L3: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHigh

val L4: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHighest

val OnSurface: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface

val OnSurfaceVariant: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant
