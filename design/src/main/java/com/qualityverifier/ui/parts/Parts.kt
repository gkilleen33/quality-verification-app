package com.qualityverifier.ui.parts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import com.qualityverifier.ui.theme.Palette
import com.qualityverifier.ui.theme.Shape
import com.qualityverifier.ui.theme.Space

/**
 * The screen parts both apps compose their v0.7.1 screens from (rows 45, 46, 56 and 57),
 * drawn as the approved mockups draw them (`App_FundiBora_v2` and `App_Kagua_v2`, 24 November
 * 2026), so each screen does not draw its own card, row, box or button.
 *
 * The colours are the mockups' own. The theme already has most of them under Material role
 * names (Timber is primary, Sawdust the background); the ones it lacks, the strip tint and the
 * status boxes, are named here. Light only, as the mockups are: both apps' screens set their
 * own backgrounds from these, so a phone in dark mode sees the same warm page.
 */
object Parts {
    val Page get() = Palette.Background
    val Ink get() = Palette.Text
    /** The accent: the main button and a selected control only, never text or arrows. */
    val Brand get() = Palette.Accent
    val Muted get() = Palette.Muted
    val Border get() = Palette.Border
    val ButtonBorder get() = Palette.ControlBorder

    val OffBackground get() = Palette.Disabled
    val OffText get() = Palette.OnDisabled
    val Danger get() = Palette.Danger
    val RadioOff get() = Palette.ControlBorder

    /** The prompt's amber (P19), only inside a status box with its icon. */
    val Amber get() = Palette.PromptContainer
    val AmberBorder get() = Palette.PromptBorder
    val AmberText get() = Palette.OnPromptContainer
    val AmberStrong get() = Palette.OnPromptContainer
}

/** A small rounded label: a row's chip ("Edit", "Linked", "New"), a severity, a menu's On/Off. */
data class Chip(val label: String, val container: Color, val content: Color, val icon: ImageVector? = null) {
    companion object {
        /** "Edit", "New" before it is styled, and any neutral tag (the mockups' default tag). */
        fun neutral(label: String) = Chip(label, Palette.Tag, Palette.OnTag)
        fun linked(label: String) = Chip(label, Palette.SuccessContainer, Palette.OnSuccessContainer, Icons.Filled.Check)
        fun notLinked(label: String) = Chip(label, Palette.Tag, Palette.OnTag)
        fun new(label: String) = Chip(label, Palette.SuccessContainer, Palette.OnSuccessContainer)

        /**
         * A setting's state in the Settings menu: green "On", grey "Off". The words come from
         * the caller, so Kagua can pass its Kiswahili.
         */
        fun state(on: Boolean, onLabel: String, offLabel: String) =
            if (on) Chip(onLabel, Palette.SuccessContainer, Palette.OnSuccessContainer, Icons.Filled.Check) else Chip(offLabel, Palette.Tag, Palette.OnTag)
    }
}

@Composable
fun ChipView(chip: Chip, modifier: Modifier = Modifier, fontSize: Int = 14, bold: Boolean = false) {
    Row(
        modifier
            .clip(RoundedCornerShape(999.dp))
            .background(chip.container)
            .padding(horizontal = Space.S + Space.XS / 2, vertical = Space.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.XS),
    ) {
        chip.icon?.let { Icon(it, contentDescription = null, tint = chip.content, modifier = Modifier.size(13.dp)) }
        Text(
            chip.label,
            color = chip.content,
            fontSize = fontSize.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            lineHeight = 20.sp,
        )
    }
}

/**
 * P16: a white card with a 1 dp border and the one corner size, its title a quiet label at its top,
 * then an optional line of text, then [rows], which sit one under another. Give every row but
 * the first `divider = true`, or use [rowsOf].
 */
@Composable
fun RowCard(
    modifier: Modifier = Modifier,
    heading: String? = null,
    hint: String? = null,
    hintItalic: Boolean = false,
    rows: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Shape.Corner))
            .background(Palette.Surface)
            .border(BorderStroke(1.dp, Parts.Border), RoundedCornerShape(Shape.Corner)),
    ) {
        if (heading != null) CardHeading(heading)
        if (hint != null) {
            Text(
                hint,
                style = lineStyle.copy(fontStyle = if (hintItalic) FontStyle.Italic else FontStyle.Normal),
                color = Parts.Muted,
                modifier = Modifier.padding(horizontal = Space.L, vertical = Space.M),
            )
        }
        rows()
    }
}

/**
 * A card's title (P16), read by TalkBack as a heading. A quiet label rather than a tinted strip:
 * the rows are the content, so the title steps back (emphasize by de-emphasizing).
 */
@Composable
fun CardHeading(text: String) {
    Text(
        text,
        color = Parts.Muted,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Space.L, end = Space.L, top = Space.L, bottom = Space.XS)
            .semantics { heading() },
    )
}

/** The inset line between two rows of a card. */
@Composable
fun RowDivider() {
    Box(Modifier.padding(horizontal = Space.L).fillMaxWidth().heightIn(min = 1.dp, max = 1.dp).background(Parts.Border))
}

/** P22: supporting text at a line height of about 1.5. */
val lineStyle = TextStyle(fontSize = 15.sp, lineHeight = 23.sp)

/**
 * One row of a card: the whole row is the touch target, at least 60 dp tall.
 *
 * @param line the line under the title (15 sp, line height about 1.5, P22).
 * @param topChip a chip above the title: a severity, a verdict.
 * @param chip a chip at the end: "Edit", "Linked", "New".
 * @param value a value at the end, such as a price.
 * @param radio a radio circle at the start; the row is then a radio button.
 * @param chevron whether the row opens a page. Defaults to true when it can be tapped and is
 *   not a radio.
 * @param extra anything more under the line, such as a buyer's meaning beside its tag icon.
 * @param top anything above the title that is not a plain chip, such as a severity's icon and word.
 */
@Composable
fun CardRow(
    title: String,
    modifier: Modifier = Modifier,
    line: String? = null,
    onClick: (() -> Unit)? = null,
    divider: Boolean = false,
    topChip: Chip? = null,
    chip: Chip? = null,
    value: String? = null,
    radio: Boolean? = null,
    chevron: Boolean = onClick != null && radio == null,
    titleColor: Color = Parts.Ink,
    enabled: Boolean = true,
    extra: (@Composable () -> Unit)? = null,
    top: (@Composable () -> Unit)? = null,
    onClickLabel: String? = null,
    /** Drawn before the text, such as the photo of an improvement (UI revamp, December 2026). */
    leading: (@Composable () -> Unit)? = null,
) {
    Column(modifier) {
        if (divider) RowDivider()
        val touch = when {
            onClick == null -> Modifier
            radio != null -> Modifier.selectable(selected = radio, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            else -> Modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
        }
        Row(
            touch
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(start = Space.L, end = Space.M, top = Space.M, bottom = Space.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.M),
        ) {
            if (radio != null) RadioCircle(radio)
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.XS)) {
                topChip?.let { ChipView(it) }
                top?.invoke()
                Text(title, color = titleColor, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                line?.let { Text(it, style = lineStyle, color = Parts.Muted) }
                extra?.invoke()
            }
            chip?.let { ChipView(it) }
            value?.let { Text(it, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Parts.Ink) }
            if (chevron) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Parts.Muted,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/** The round radio button every single choice uses (P25). Drawn, not Material's, to match the mockups. */
@Composable
fun RadioCircle(selected: Boolean, modifier: Modifier = Modifier) {
    val ring = if (selected) Parts.Brand else Parts.RadioOff
    Box(
        modifier
            .size(22.dp)
            .border(2.dp, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(12.dp).clip(CircleShape).background(Parts.Brand))
    }
}

/** The three kinds of status box (P19). */
enum class StatusKind(
    private val colours: () -> Triple<Color, Color, Color>,
    val icon: ImageVector,
) {
    /** Red: something failed. Stays until it is fixed or its button is pressed. */
    FAILURE({ Triple(Palette.DangerContainer, Palette.DangerBorder, Palette.OnDangerContainer) }, Icons.Filled.Warning),

    /** Green: something worked, shown where the result is ("Report sent to …"). */
    CONFIRMATION({ Triple(Palette.SuccessContainer, Palette.SuccessBorder, Palette.OnSuccessContainer) }, Icons.Filled.Check),

    /** Amber: something the person is asked to do. */
    PROMPT({ Triple(Parts.Amber, Parts.AmberBorder, Parts.AmberText) }, Icons.Outlined.Info);

    // Read each time, so a status box follows dark mode.
    val container: Color get() = colours().first
    val border: Color get() = colours().second
    val content: Color get() = colours().third
}

/** A status box: an icon, a title, a line, and one button. */
@Composable
fun StatusBox(
    kind: StatusKind,
    title: String,
    line: String,
    button: String,
    onButton: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Shape.Corner))
            .background(kind.container)
            .border(1.dp, kind.border, RoundedCornerShape(Shape.Corner))
            // Announced when it appears after a tap, as the mockup's role="status" is.
            .semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = Space.L, vertical = Space.M),
        verticalArrangement = Arrangement.spacedBy(Space.M),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(kind.icon, contentDescription = null, tint = kind.content, modifier = Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, color = kind.content, fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
                if (line.isNotBlank()) Text(line, color = kind.content, style = lineStyle)
            }
        }
        OutlinedButton(
            onClick = onButton,
            shape = RoundedCornerShape(Shape.Corner),
            border = BorderStroke(1.dp, kind.content),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = Palette.Surface, contentColor = kind.content),
            contentPadding = PaddingValues(horizontal = Space.L),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(button, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
    }
}

/**
 * Whether a button can be pressed, and if not, what is missing (P19). A greyed button keeps its
 * place on the screen and says why under it, so a slow reader sees what to do rather than a
 * button that does nothing.
 */
data class ButtonState(val missing: String? = null) {
    val enabled: Boolean get() = missing == null

    /** The line under a greyed button; null when the button can be pressed. */
    val reason: String? get() = missing

    companion object {
        val Ready = ButtonState()
    }
}

/** The filled 56 dp button: one per screen, the main step (P18). */
@Composable
fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    state: ButtonState = ButtonState.Ready,
) {
    AppButton(label, onClick, modifier, icon, state, primary = true)
}

/** The outlined 56 dp button for a second step beside the main one. */
@Composable
fun SecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    state: ButtonState = ButtonState.Ready,
) {
    AppButton(label, onClick, modifier, icon, state, primary = false)
}

@Composable
private fun AppButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    icon: ImageVector?,
    state: ButtonState,
    primary: Boolean,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.S)) {
        val shape = RoundedCornerShape(Shape.Corner)
        val content: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(24.dp)) }
                Text(label, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
        val size = Modifier.fillMaxWidth().heightIn(min = 56.dp)
        if (primary) {
            Button(
                onClick = onClick,
                enabled = state.enabled,
                shape = shape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Parts.Brand,
                    contentColor = Palette.OnAccent,
                    disabledContainerColor = Parts.OffBackground,
                    disabledContentColor = Parts.OffText,
                ),
                modifier = size,
            ) { content() }
        } else {
            OutlinedButton(
                onClick = onClick,
                enabled = state.enabled,
                shape = shape,
                border = BorderStroke(1.dp, if (state.enabled) Parts.ButtonBorder else Parts.OffBackground),
                // Ink, not the accent: only the main button carries the accent.
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Palette.Surface,
                    contentColor = Parts.Ink,
                    disabledContainerColor = Parts.OffBackground,
                    disabledContentColor = Parts.OffText,
                ),
                modifier = size,
            ) { content() }
        }
        // A blank reason greys the button with no line, for a step whose field says what is missing.
        state.reason?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                style = lineStyle,
                color = Parts.Muted,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * The bar at the top of a screen below Home: Back names the screen it returns to ("‹ Home",
 * "‹ Daybed", "‹ My workers"; P27), with optional text on the right.
 */
@Composable
fun BackBar(backLabel: String, onBack: () -> Unit, modifier: Modifier = Modifier, right: String? = null) {
    Column(modifier.fillMaxWidth().background(Parts.Page)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier
                    .weight(1f, fill = false)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onBack)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = Parts.Ink, modifier = Modifier.size(22.dp))
                // A long piece name is cut with an ellipsis rather than pushing the right text out.
                Text(
                    backLabel,
                    color = Parts.Ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            right?.let {
                Text(
                    it,
                    color = Parts.Muted,
                    fontSize = 15.sp,
                    maxLines = 1,
                    // Short ("1 of 3"), so it keeps its width and the back label takes the rest.
                    modifier = Modifier.padding(start = Space.M),
                )
            }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 1.dp, max = 1.dp).background(Parts.Border))
    }
}

/** A screen's title and the line under it. */
@Composable
fun ScreenTitle(title: String, modifier: Modifier = Modifier, line: String? = null) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title,
            color = Parts.Ink,
            fontSize = 26.sp,
            lineHeight = 32.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        line?.let { Text(it, color = Parts.Muted, fontSize = 17.sp, lineHeight = 26.sp) }
    }
}

/**
 * The callout: a small label and a large line ("What it means for you"). A white card with a
 * thick ink bar at its start, so it leads by size and weight rather than by a second colour.
 */
@Composable
fun Callout(label: String, text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Shape.Corner))
            .background(Palette.Surface)
            .border(1.dp, Parts.Border, RoundedCornerShape(Shape.Corner))
            .height(IntrinsicSize.Min),
    ) {
        Box(Modifier.width(Space.XS).fillMaxHeight().background(Parts.Ink))
        Row(
            Modifier.padding(horizontal = Space.L, vertical = Space.M),
            horizontalArrangement = Arrangement.spacedBy(Space.M),
        ) {
            icon?.let { Icon(it, contentDescription = null, tint = Parts.Ink, modifier = Modifier.size(24.dp)) }
            Column(verticalArrangement = Arrangement.spacedBy(Space.XS)) {
                Text(label, color = Parts.Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(text, color = Parts.Ink, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The app's wordmark, "Fundi Bora" or "KAGUA", and its tagline when it has one. */
@Composable
fun Wordmark(text: String, modifier: Modifier = Modifier, tagline: String? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text, color = Parts.Ink, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp)
        tagline?.let { Text(it, style = lineStyle, color = Parts.Muted) }
    }
}

/** One step of "How it works" on a welcome screen. */
data class WelcomeStep(val title: String, val line: String)

/**
 * The first launch (P17): the app's wordmark, a title, a card "How it works" of three rows,
 * and two buttons. Each app supplies its own words (rows 56 and 57).
 */
@Composable
fun WelcomeContent(
    wordmark: String,
    title: String,
    howItWorks: String,
    steps: List<WelcomeStep>,
    primary: String,
    onPrimary: () -> Unit,
    secondary: String,
    onSecondary: () -> Unit,
    modifier: Modifier = Modifier,
    tagline: String? = null,
) {
    // Scrolls: on a small phone with large text the two buttons would otherwise fall off the screen.
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.L, vertical = Space.XL),
        verticalArrangement = Arrangement.spacedBy(Space.L),
    ) {
        Wordmark(wordmark, tagline = tagline)
        ScreenTitle(title)
        RowCard(heading = howItWorks) {
            steps.forEachIndexed { i, step -> CardRow(step.title, line = step.line, divider = i > 0) }
        }
        PrimaryButton(primary, onPrimary)
        SecondaryButton(secondary, onSecondary)
    }
}

/**
 * A row that opens its answer in place (an accordion row): the title, a down or up arrow, and
 * [content] under it while [open]. TalkBack reads it as a button with its state ("Open" or
 * "Closed", or the caller's words), and it opens with a short ease-out (200 ms), as the design
 * system's motion says. Rows sit in a [RowCard]; give every row but the first `divider = true`.
 */
@Composable
fun ExpandRow(
    title: String,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    divider: Boolean = false,
    enabled: Boolean = true,
    openWord: String = "Open",
    closedWord: String = "Closed",
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.animateContentSize(tween(durationMillis = 200, easing = FastOutSlowInEasing))) {
        if (divider) RowDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = if (open) openWord else closedWord }
                .heightIn(min = 60.dp)
                .padding(start = Space.L, end = Space.M, top = Space.M, bottom = Space.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.M),
        ) {
            Text(
                title,
                color = if (enabled) Parts.Ink else Parts.OffText,
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = Parts.Muted,
                modifier = Modifier.size(24.dp),
            )
        }
        if (open) {
            Column(
                Modifier.fillMaxWidth().padding(start = Space.L, end = Space.L, bottom = Space.L),
                verticalArrangement = Arrangement.spacedBy(Space.S),
                content = content,
            )
        }
    }
}

/** A small label above a block of text ("How to fix it", "Tool"): muted, semibold, a heading. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = Parts.Muted,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.semantics { heading() },
    )
}
