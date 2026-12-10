package com.qualityverifier.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
    /**
     * Dark mode (Fundi Bora follows the phone's setting). State, so every screen redraws when it
     * flips. Dark Wood grain: near-black green page, light text, a brighter green accent; every
     * text pair measured at 5.4:1 or more, control borders 3.4:1.
     */
    var dark by mutableStateOf(false)

    private fun pick(light: Long, darkHex: Long) = Color(if (dark) darkHex else light)

    // The five roles, plus the line.
    val Background: Color get() = pick(0xFFF4F7F5, 0xFF0A120F)
    val Surface: Color get() = pick(0xFFFFFFFF, 0xFF111C18)
    val Text: Color get() = pick(0xFF18221E, 0xFFE6EFEA)
    val Muted: Color get() = pick(0xFF526059, 0xFF97ABA1)
    val Border: Color get() = pick(0xFFDCE5E0, 0xFF1E2C27)
    /** The main action only. */
    val Accent: Color get() = pick(0xFF0F6B4B, 0xFF34D399)
    val OnAccent: Color get() = pick(0xFFFFFFFF, 0xFF06251A)
    /** The accent pressed or as a quiet fill (selected chips). */
    val AccentContainer: Color get() = pick(0xFFE3F1EA, 0xFF123327)
    val OnAccentContainer: Color get() = pick(0xFF0B3D2B, 0xFFB9E6D2)

    // Controls at rest and disabled.
    val ControlBorder: Color get() = pick(0xFF869A90, 0xFF5C7268)
    val Disabled: Color get() = pick(0xFFE4EAE6, 0xFF1A2622)
    val OnDisabled: Color get() = pick(0xFF5E6A64, 0xFF8A9C93)
    /** A neutral tag ("Edit", "Not linked", "Off"). */
    val Tag: Color get() = pick(0xFFEAF0EC, 0xFF1A2622)
    val OnTag: Color get() = pick(0xFF34413B, 0xFFC9D6CF)

    // Status, always beside an icon and a word.
    val Danger: Color get() = pick(0xFFB42318, 0xFFFF8A80)
    val DangerContainer: Color get() = pick(0xFFFBE4E1, 0xFF3A1512)
    val DangerBorder: Color get() = pick(0xFFE9B0A9, 0xFF6E2A24)
    val OnDangerContainer: Color get() = pick(0xFF5C130C, 0xFFFFD9D4)
    val SuccessContainer: Color get() = pick(0xFFE3EFE6, 0xFF123327)
    val SuccessBorder: Color get() = pick(0xFFB5D3BE, 0xFF23533F)
    val OnSuccessContainer: Color get() = pick(0xFF173A24, 0xFFB9E6D2)
    val PromptContainer: Color get() = pick(0xFFFCF1D9, 0xFF3A2E10)
    val PromptBorder: Color get() = pick(0xFFE7C987, 0xFF6B5420)
    val OnPromptContainer: Color get() = pick(0xFF5E3D00, 0xFFFBE3A6)

    /** The dim behind the Settings menu. */
    val Scrim: Color get() = pick(0xFF18221E, 0xFF000000)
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
