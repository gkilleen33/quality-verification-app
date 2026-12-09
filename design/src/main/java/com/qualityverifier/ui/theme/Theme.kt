package com.qualityverifier.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.qualityverifier.domain.VerdictLevel
import com.qualityverifier.domain.VerdictSwatch
import com.qualityverifier.domain.VerdictSwatches

// Every Material role is named from [Palette], so stock components (dialogs, text fields,
// menus) match the shared parts instead of falling back to Material's purple baseline.
private fun colorsNow() = if (Palette.dark) darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Palette.AccentContainer,
    onPrimaryContainer = Palette.OnAccentContainer,
    secondary = Palette.Text,
    onSecondary = Palette.Surface,
    secondaryContainer = Palette.Tag,
    onSecondaryContainer = Palette.OnTag,
    tertiary = Palette.Muted,
    onTertiary = Palette.Surface,
    background = Palette.Background,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Tag,
    onSurfaceVariant = Palette.Muted,
    surfaceTint = Palette.Surface,
    surfaceBright = Palette.Surface,
    surfaceDim = Palette.Disabled,
    surfaceContainerLowest = Palette.Surface,
    surfaceContainerLow = Palette.Surface,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.Surface,
    surfaceContainerHighest = Palette.Tag,
    inverseSurface = Palette.Text,
    inverseOnSurface = Palette.Surface,
    outline = Palette.ControlBorder,
    outlineVariant = Palette.Border,
    error = Palette.Danger,
    onError = Palette.Surface,
    errorContainer = Palette.DangerContainer,
    onErrorContainer = Palette.OnDangerContainer,
    scrim = Palette.Scrim,
) else lightColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Palette.AccentContainer,
    onPrimaryContainer = Palette.OnAccentContainer,
    secondary = Palette.Text,
    onSecondary = Palette.Surface,
    secondaryContainer = Palette.Tag,
    onSecondaryContainer = Palette.OnTag,
    tertiary = Palette.Muted,
    onTertiary = Palette.Surface,
    background = Palette.Background,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Tag,
    onSurfaceVariant = Palette.Muted,
    surfaceTint = Palette.Surface,
    surfaceBright = Palette.Surface,
    surfaceDim = Palette.Disabled,
    surfaceContainerLowest = Palette.Surface,
    surfaceContainerLow = Palette.Surface,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.Surface,
    surfaceContainerHighest = Palette.Tag,
    inverseSurface = Palette.Text,
    inverseOnSurface = Palette.Surface,
    outline = Palette.ControlBorder,
    outlineVariant = Palette.Border,
    error = Palette.Danger,
    onError = Palette.Surface,
    errorContainer = Palette.DangerContainer,
    onErrorContainer = Palette.OnDangerContainer,
    scrim = Palette.Scrim,
)

/**
 * Verdict badge colours, one pair per level, as Compose reads them.
 *
 * The hex lives in [VerdictSwatches] in `:shared`, not here. The admin portal renders the
 * same verdicts as CSS so a reviewer can hold this page beside a phone, and it cannot
 * depend on an Android library — so the values sit where both renderers can reach them
 * and this file is only the Compose binding. It used to be the other way round, with the
 * portal carrying a copy of the hex under a comment asking somebody to keep the two in
 * step by hand.
 */
data class VerdictColors(val container: Color, val onContainer: Color)

/** `#RRGGBB` as an opaque Compose colour. */
private fun String.toColor(): Color =
    Color(("FF" + removePrefix("#")).toLong(16))

private fun VerdictSwatch.toColors() = VerdictColors(container.toColor(), onContainer.toColor())

@Composable
fun verdictColors(level: VerdictLevel): VerdictColors =
    VerdictSwatches.of(level, dark = Palette.dark).toColors()

/**
 * Type is a step larger than Material defaults throughout. The app is used outdoors,
 * on small phones, by people with varying literacy — legibility beats density.
 */
private val AppTypography = Typography().let { base ->
    base.copy(
        headlineMedium = base.headlineMedium.copy(fontSize = 30.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontSize = 20.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 16.sp, lineHeight = 24.sp),
        labelLarge = base.labelLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
        // The wordmark. Weight and letterspacing rather than a bundled typeface: the
        // mockup's Bricolage and IBM Plex pairing would cost either a font download at
        // first launch or a few hundred KB of APK, and buys nothing usable in a shed.
        displaySmall = base.displaySmall.copy(
            fontSize = 34.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp,
        ),
    )
}

@Composable
fun QualityVerifierTheme(
    // Light unless asked: Kagua stays light; Fundi Bora passes the phone's setting. Every shared
    // part reads [Palette], which switches with this, so no screen is left half light.
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    Palette.dark = darkTheme
    val colors = colorsNow()
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }
    MaterialTheme(colorScheme = colors, typography = AppTypography, content = content)
}
