package com.qualityverifier.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The one place both apps' colours, corners and spacing are defined (UI revamp, December 2026,
 * from the Design, Build, Ship course's design-system method). Change a colour here and every
 * screen follows; no screen should write its own hex.
 *
 * Theme: light Wood grain (chosen 5 Dec 2026 from the theme gallery; Grady: "simpler, less
 * distracting"). Mood: "workshop: matte, clear, sturdy". Used outdoors, in sun, on cheap phones, by people
 * reading in a second language, so: a quiet neutral page, near-black text, and ONE accent,
 * spent only on the main action of each screen (and on a selected control). Everything else
 * is ink, muted grey or a thin line. Status colours (red, green, amber) only ever appear with
 * an icon and a word, never on their own.
 *
 * Contrast on white, measured: Text 16.4:1, Muted 6.6:1 (6.1:1 on the page), Accent 6.5:1 (all pass the 4.5:1
 * minimum for body text).
 */
object Palette {
    // The five roles, plus the line.
    val Background = Color(0xFFF4F7F5)
    val Surface = Color(0xFFFFFFFF)
    val Text = Color(0xFF18221E)
    val Muted = Color(0xFF526059)
    val Border = Color(0xFFDCE5E0)
    /** The main action only. */
    val Accent = Color(0xFF0F6B4B)
    val OnAccent = Color(0xFFFFFFFF)
    /** The accent pressed or as a quiet fill (selected chips). */
    val AccentContainer = Color(0xFFE3F1EA)
    val OnAccentContainer = Color(0xFF0B3D2B)

    // Controls at rest and disabled.
    val ControlBorder = Color(0xFF869A90)
    val Disabled = Color(0xFFE4EAE6)
    val OnDisabled = Color(0xFF5E6A64)
    /** A neutral tag ("Edit", "Not linked", "Off"). */
    val Tag = Color(0xFFEAF0EC)
    val OnTag = Color(0xFF34413B)

    // Status, always beside an icon and a word.
    val Danger = Color(0xFFB42318)
    val DangerContainer = Color(0xFFFBE4E1)
    val DangerBorder = Color(0xFFE9B0A9)
    val OnDangerContainer = Color(0xFF5C130C)
    val SuccessContainer = Color(0xFFE3EFE6)
    val SuccessBorder = Color(0xFFB5D3BE)
    val OnSuccessContainer = Color(0xFF173A24)
    val PromptContainer = Color(0xFFFCF1D9)
    val PromptBorder = Color(0xFFE7C987)
    val OnPromptContainer = Color(0xFF5E3D00)

    /** The dim behind the Settings menu. */
    val Scrim = Color(0xFF18221E)
}

/** One corner size for every card, button, field and panel ("soft, not round"); chips are pills. */
object Shape {
    val Corner = 12.dp
    val Small = 6.dp
}

/** The spacing scale: 4, 8, 12, 16, 24, 32. Nothing in between. */
object Space {
    val XS = 4.dp
    val S = 8.dp
    val M = 12.dp
    val L = 16.dp
    val XL = 24.dp
    val XXL = 32.dp
}
