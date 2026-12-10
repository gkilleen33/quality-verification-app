package com.qualityverifier.fundi.ui.coach

import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.Icons
import com.qualityverifier.fundi.ui.speech.rememberReadAloud
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.qualityverifier.domain.DefectMark
import com.qualityverifier.domain.Finding
import com.qualityverifier.text.DetailAnswers
import com.qualityverifier.text.DetailKey
import com.qualityverifier.text.DetailKind
import com.qualityverifier.text.FundiLabels
import com.qualityverifier.text.ImprovementPaging
import com.qualityverifier.text.ImprovementRow
import com.qualityverifier.text.PageExchange
import com.qualityverifier.text.ReportLabels
import com.qualityverifier.ui.parts.BackBar
import com.qualityverifier.ui.parts.ButtonState
import com.qualityverifier.ui.parts.Callout
import com.qualityverifier.ui.parts.ExpandRow
import com.qualityverifier.ui.parts.Parts
import com.qualityverifier.ui.parts.PrimaryButton
import com.qualityverifier.ui.parts.RowCard
import com.qualityverifier.ui.parts.SecondaryButton
import com.qualityverifier.ui.parts.SectionLabel
import com.qualityverifier.ui.parts.lineStyle
import com.qualityverifier.ui.theme.Palette
import com.qualityverifier.ui.theme.Shape
import com.qualityverifier.ui.theme.Space
import java.io.File

/**
 * One improvement's page (v0.7.0, release scope row 43; mockup v2, "Daybed v2: customer value
 * first", signed off 20 to 23 November 2026), drawn over the conversation as the photo viewer
 * is, so going back finds the list where it was.
 *
 * Top to bottom: "All improvements" and "n of N"; the severity and the title; "What the
 * customer thinks" (customer_line), highlighted; "How to fix it" (fix_line), the largest text
 * on the page because it is what the maker acts on (P7); the tool line; "See it on the photo";
 * the four detail buttons as one list that opens each answer in place (rows 37 and 49); "Ask
 * about this improvement", a chat about this improvement only; then "Previous improvement" and
 * "Next improvement". Everything above the chat is drawn from the stored reply, so the page
 * reads with no signal; a detail not yet written needs the network, as on the list before.
 *
 * UI revamp (December 2026): drawn from the shared parts like every other screen. The back bar
 * names the list; "Next improvement" is the page's one filled button, so the step forward is
 * the one solid thing; the customer line is a callout; the details are accordion rows that
 * TalkBack reads as open or closed; the question box has a visible label, not a placeholder.
 */
@Composable
fun ImprovementPage(
    rows: List<ImprovementRow>,
    /** The open row's place in [rows], from 0. */
    position: Int,
    labels: FundiLabels,
    reportLabels: ReportLabels,
    /** The photo the improvement names, by path on this phone, with its mark; null for none. */
    photoOf: (Finding) -> Pair<String, DefectMark>?,
    onOpenMark: (String, DefectMark) -> Unit,
    details: DetailAnswers,
    /** Asks Claude for one detail; null where nothing can be sent, such as an older reply. */
    onRequestDetail: ((DetailKind, String) -> Unit)?,
    /** This improvement's questions and answers, oldest first. */
    exchanges: List<PageExchange>,
    /** Sends a question about this improvement; null where nothing can be sent. */
    onAsk: ((String) -> Unit)?,
    /** A turn is on its way, so the newest question without an answer is being answered. */
    sending: Boolean,
    /** Opens the page at this position. */
    onGoTo: (Int) -> Unit,
    /** "Done" on the last page: opens the closing screen (row 56). */
    onFinish: () -> Unit,
    onClose: () -> Unit,
    /** The failed-turn and unanswered-turn rows, as the conversation draws them. */
    statusRows: @Composable () -> Unit,
    /** Marked fixed by the maker (UI revamp); null where it cannot be marked, such as an older reply. */
    fixed: Boolean? = null,
    onFixed: (Boolean) -> Unit = {},
) {
    BackHandler(onBack = onClose)
    val row = rows.getOrNull(position) ?: return
    val finding = row.finding
    // One scroll position per page, so Next opens the next page at its top, and a rotation
    // keeps the place on this one.
    val scroll = rememberSaveable(position, saver = ScrollState.Saver) { ScrollState(0) }

    Column(Modifier.fillMaxSize().background(Parts.Page).systemBarsPadding().imePadding()) {
        BackBar(labels.allImprovements, onClose, right = labels.improvementOf(position + 1, rows.size))

        Column(
            Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = Space.L, vertical = Space.L),
            verticalArrangement = Arrangement.spacedBy(Space.XL),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.S)) {
                SeverityBadge(finding.severity, reportLabels)
                Text(finding.title, color = Parts.Ink, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
            }

            // Their own photo with a ring on the problem, first and large (UI revamp, December
            // 2026): the maker recognises it before reading. Drawn at the photo's own shape so
            // the ring sits where the mark says. A tap opens the full viewer.
            photoOf(finding)?.let { (path, mark) -> MarkedPhoto(path, mark, labels.seeOnPhoto) { onOpenMark(path, mark) } }

            // Listen instead of reading, in the language shown, when the phone has that voice.
            val reader = rememberReadAloud(labels.code)
            if (reader.available) {
                SecondaryButton(
                    if (reader.speaking) labels.stopListening else labels.listen,
                    onClick = { reader.speak(labels.readAloudText(finding.title, finding.customerLine, finding.fixLine, finding.toolLine)) },
                    icon = if (reader.speaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                )
            }

            if (finding.customerLine.isNotBlank()) Callout(labels.customerThinks, finding.customerLine)

            if (finding.fixLine.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(Space.S)) {
                    SectionLabel(labels.howToFix)
                    // The largest text on the page: what the maker acts on (P7).
                    Text(finding.fixLine, color = Parts.Ink, fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
                    if (finding.toolLine.isNotBlank()) {
                        Text(finding.toolLine, style = lineStyle, color = Parts.Muted)
                    }
                }
            }

            // The maker's own record that it is done: never the app's claim (see FixMarks).
            if (fixed != null) {
                Column(verticalArrangement = Arrangement.spacedBy(Space.XS)) {
                    SecondaryButton(
                        if (fixed) labels.markedFixed else labels.markFixed,
                        onClick = { onFixed(!fixed) },
                        icon = Icons.Filled.Check,
                    )
                    if (fixed) Text(labels.markedFixedNote, style = lineStyle, color = Parts.Muted)
                }
            }

            DetailList(finding, labels, details, onRequestDetail)

            PageChat(row, labels, exchanges, onAsk, sending)

            // Next is the page's one filled button; Previous steps back quietly beside it.
            Row(horizontalArrangement = Arrangement.spacedBy(Space.M)) {
                val previous = ImprovementPaging.previous(position)
                val forward = ImprovementPaging.forward(position, rows.size)
                SecondaryButton(
                    labels.previousImprovement,
                    onClick = { previous?.let(onGoTo) },
                    state = if (previous != null) ButtonState.Ready else ButtonState(missing = ""),
                    modifier = Modifier.weight(1f),
                )
                // The last page ends on a designed screen, not a greyed-out Next (row 56, P17).
                PrimaryButton(
                    labels.forwardLabel(forward),
                    onClick = {
                        when (forward) {
                            is ImprovementPaging.Forward.Page -> onGoTo(forward.position)
                            ImprovementPaging.Forward.Closing -> onFinish()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        statusRows()
    }
}

/**
 * The four details as accordion rows in one card (rows 37 and 49). A tap opens the answer in
 * place when the reply, a prefetch or an earlier tap already holds it, and otherwise asks Claude
 * for it; a second tap closes it.
 */
@Composable
private fun DetailList(
    finding: Finding,
    labels: FundiLabels,
    details: DetailAnswers,
    onRequestDetail: ((DetailKind, String) -> Unit)?,
) {
    // Saved across rotation, per improvement and button.
    var open by rememberSaveable(finding.title) { mutableStateOf(emptySet<String>()) }
    RowCard {
        DetailKind.entries.forEachIndexed { index, kind ->
            val key = DetailKey(kind, finding.title.trim())
            val text = kind.storedIn(finding).ifBlank { details.answers[key].orEmpty() }
            val writing = key in details.pending
            val isOpen = kind.name in open
            ExpandRow(
                title = labels.detailLabel(kind),
                open = isOpen,
                divider = index > 0,
                enabled = text.isNotBlank() || writing || onRequestDetail != null,
                onToggle = {
                    open = if (isOpen) open - kind.name else open + kind.name
                    if (!isOpen && text.isBlank() && !writing) onRequestDetail?.invoke(kind, finding.title.trim())
                },
            ) {
                when {
                    text.isNotBlank() -> Text(text, color = Parts.Ink, fontSize = 17.sp, lineHeight = 26.sp)
                    writing -> Text(labels.detailWriting, style = lineStyle, color = Parts.Muted)
                }
            }
        }
    }
}

/**
 * "Ask about this improvement": the page's own chat. A question sent here carries the
 * improvement (ImprovementQuestion), is answered about it only, and shows on this page and
 * nowhere else.
 */
@Composable
private fun PageChat(
    row: ImprovementRow,
    labels: FundiLabels,
    exchanges: List<PageExchange>,
    onAsk: ((String) -> Unit)?,
    sending: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.M)) {
        SectionLabel(labels.askThisImprovement)
        exchanges.forEachIndexed { index, exchange ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                Text(
                    exchange.question,
                    color = Parts.Ink,
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    modifier = Modifier
                        .fillMaxWidth(0.85f)
                        .clip(RoundedCornerShape(Shape.Corner))
                        .background(Palette.Tag)
                        .padding(horizontal = Space.M, vertical = Space.S),
                )
            }
            val answer = exchange.answer
            when {
                answer != null -> Text(answer, color = Parts.Ink, fontSize = 17.sp, lineHeight = 26.sp)
                // Only the newest question can be the turn in flight.
                sending && index == exchanges.lastIndex -> Text(labels.detailWriting, style = lineStyle, color = Parts.Muted)
            }
        }
        if (onAsk != null) {
            var text by rememberSaveable(row.key.number, row.key.title) { mutableStateOf("") }
            // A visible label that stays when typing starts, not a placeholder that disappears.
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(labels.replyHint) },
                shape = RoundedCornerShape(Shape.Corner),
                modifier = Modifier.fillMaxWidth(),
            )
            SecondaryButton(
                labels.send,
                onClick = {
                    onAsk(text)
                    text = ""
                },
                state = if (text.isNotBlank()) ButtonState.Ready else ButtonState(missing = ""),
            )
        }
    }
}

/** The improvement's photo at its own shape, with a ring where the mark is. */
@Composable
private fun MarkedPhoto(path: String, mark: DefectMark, label: String, onOpen: () -> Unit) {
    var ratio by remember(path) { mutableFloatStateOf(4f / 3f) }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(Shape.Corner))
            .clickable(onClickLabel = label, onClick = onOpen),
    ) {
        AsyncImage(
            model = File(path),
            contentDescription = label,
            contentScale = ContentScale.FillBounds,
            onSuccess = { state ->
                val size = state.painter.intrinsicSize
                if (size.width > 0f && size.height > 0f) ratio = size.width / size.height
            },
            modifier = Modifier.fillMaxSize(),
        )
        val ring = 44.dp
        Box(
            Modifier
                .offset(x = maxWidth * mark.x.toFloat() - ring / 2, y = maxHeight * mark.y.toFloat() - ring / 2)
                .size(ring)
                .border(3.dp, Color.White, CircleShape)
                .padding(3.dp)
                .border(3.dp, Palette.Accent, CircleShape),
        )
    }
}
