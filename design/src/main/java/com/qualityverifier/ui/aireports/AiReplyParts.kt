package com.qualityverifier.ui.aireports

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qualityverifier.data.aireports.AiReportResult
import com.qualityverifier.domain.AiReplyReports
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.text.AiReplyLabels
import com.qualityverifier.ui.parts.ButtonState
import com.qualityverifier.ui.parts.Parts
import com.qualityverifier.ui.parts.PrimaryButton
import com.qualityverifier.ui.parts.RadioCircle
import com.qualityverifier.ui.parts.StatusKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Row 103's label (v0.7.4): one quiet line at the top of text Claude wrote, in Kagua and Fundi
 * Bora, "Written by AI. It can be wrong." with the outlined sparkle. Neutral, never the accent
 * colour (P8): the reply under it stays the loudest thing on the screen (P7). The icon is
 * decorative; the words say it (P11).
 *
 * A screen element only: never written into a message, its preview, or anything sent.
 */
@Composable
fun AiLabel(labels: AiReplyLabels, modifier: Modifier = Modifier) {
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = Parts.Muted, modifier = Modifier.size(16.dp))
        Text(labels.aiLabel, color = Parts.Muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

/**
 * What a screen needs to draw row 103's label and row 102's control on each reply it shows,
 * passed down as one value. Each function takes the reply's message id on this phone.
 *
 * @property labelsFor the words, in the language the reply is shown in.
 * @property isReported whether the reply is reported from this phone, sent or waiting.
 * @property canReport false on another account's assessment: the label shows and the control
 *   does not. Every assessment a phone holds is its account's own (the server sends no other),
 *   so both apps pass true for their conversations.
 * @property onReport opens the sheet for the reply.
 */
class AiReplyMarks(
    val labelsFor: (String) -> AiReplyLabels,
    val isReported: (String) -> Boolean,
    val canReport: Boolean,
    val onReport: (String) -> Unit,
)

/** Row 103's label for the reply [messageId], or nothing when [marks] is null. */
@Composable
fun AiReplyLabelFor(marks: AiReplyMarks?, messageId: String, modifier: Modifier = Modifier) {
    if (marks != null) AiLabel(marks.labelsFor(messageId), modifier)
}

/** Row 102's control for the reply [messageId], or nothing when it may not be reported here. */
@Composable
fun AiReplyControlFor(marks: AiReplyMarks?, messageId: String, modifier: Modifier = Modifier) {
    if (marks != null && marks.canReport) {
        ReportProblemControl(
            labels = marks.labelsFor(messageId),
            reported = marks.isReported(messageId),
            onClick = { marks.onReport(messageId) },
            modifier = modifier,
        )
    }
}

/**
 * What the report control says and does (row 102), apart from the screen so a test can hold it:
 * "Report a problem", which opens the sheet and is read by TalkBack as "Report a problem with
 * this reply"; or, once a report is sent or saved, "Reported", which opens nothing.
 */
data class ReportControlState(val text: String, val talkBack: String?, val enabled: Boolean) {
    companion object {
        fun of(reported: Boolean, labels: AiReplyLabels): ReportControlState =
            if (reported) ReportControlState(labels.reported, talkBack = null, enabled = false)
            else ReportControlState(labels.reportProblem, labels.reportProblemTalkBack, enabled = true)
    }
}

/**
 * Row 102's control at the end of text Claude wrote: a quiet text button with the outlined flag,
 * in neutral colours (P8), at least 48 dp tall (P13). Shown only on the signed-in account's own
 * assessments; the screens decide that, and show [AiLabel] alone elsewhere.
 */
@Composable
fun ReportProblemControl(
    labels: AiReplyLabels,
    reported: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = ReportControlState.of(reported, labels)
    TextButton(
        onClick = onClick,
        enabled = state.enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = Parts.Muted, disabledContentColor = Parts.Muted),
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { state.talkBack?.let { contentDescription = it } },
    ) {
        Icon(Icons.Outlined.Flag, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(state.text, fontSize = 15.sp)
    }
}

/**
 * The report sheet's state (row 102), apart from the screen so a test can hold its rules: Send
 * stays greyed with "Choose a reason" under it until a reason is chosen (P19); a failure stays
 * on screen with the form, so Send can be pressed again; a report sent or saved replaces the
 * form with what became of it.
 */
data class ReportSheetState(
    val reason: AiReportReason? = null,
    val note: String = "",
    val phase: Phase = Phase.CHOOSING,
) {
    enum class Phase { CHOOSING, SENDING, SENT, SAVED, FAILED }

    /** Send: greyed with its reason until a reason is chosen, and greyed with no line while sending. */
    fun sendButton(labels: AiReplyLabels): ButtonState = when {
        reason == null -> ButtonState(labels.chooseReason)
        phase == Phase.SENDING -> ButtonState("")
        else -> ButtonState.Ready
    }

    /** Whether the reasons, the note and Send are on the sheet. */
    val showsForm: Boolean get() = phase == Phase.CHOOSING || phase == Phase.SENDING || phase == Phase.FAILED

    /** The line the sheet shows, or null for none. */
    fun statusLine(labels: AiReplyLabels): String? = when (phase) {
        Phase.SENT -> labels.thanks
        Phase.SAVED -> labels.savedOffline
        Phase.FAILED -> labels.couldNotSend
        else -> null
    }

    fun choose(chosen: AiReportReason): ReportSheetState = if (phase == Phase.SENDING) this else copy(reason = chosen)

    /** The note as typed, cut at the server's limit, counted as it counts (code points). */
    fun withNote(typed: String): ReportSheetState {
        val limit = AiReplyReports.NOTE_MAX_CHARACTERS
        val cut = if (typed.codePointCount(0, typed.length) <= limit) typed else typed.substring(0, typed.offsetByCodePoints(0, limit))
        return copy(note = cut)
    }

    fun sending(): ReportSheetState = copy(phase = Phase.SENDING)

    fun after(result: AiReportResult): ReportSheetState = copy(
        phase = when (result) {
            AiReportResult.SENT -> Phase.SENT
            AiReportResult.SAVED -> Phase.SAVED
            AiReportResult.REFUSED -> Phase.FAILED
        },
    )

    /** The state as a rotation keeps it: the reason's id, the note, and the phase. */
    fun saved(): List<String> = listOf(reason?.id.orEmpty(), note, phase.name)

    companion object {
        /**
         * The state after a rotation. A send the rotation cut off reopens ready to send again:
         * the report was stored on the phone first, so pressing Send finds it rather than
         * making a second.
         */
        fun restored(saved: List<String>): ReportSheetState {
            val phase = saved.getOrNull(2)?.let { name -> Phase.entries.firstOrNull { it.name == name } } ?: Phase.CHOOSING
            return ReportSheetState(
                reason = AiReportReason.fromId(saved.getOrNull(0)),
                note = saved.getOrNull(1).orEmpty(),
                phase = if (phase == Phase.SENDING) Phase.CHOOSING else phase,
            )
        }

        val Saver: Saver<ReportSheetState, Any> = listSaver(save = { it.saved() }, restore = { restored(it) })
    }
}

/**
 * The report sheet (row 102), a Material bottom sheet over the screen: the three reasons as
 * radio buttons, the optional note, and Send. [onSubmit] stores the report on the phone before it
 * tries the server, so closing the sheet mid-send loses nothing: the next sync sends it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportProblemSheet(
    labels: AiReplyLabels,
    onSubmit: suspend (AiReportReason, String?) -> AiReportResult,
    onDismiss: () -> Unit,
    /**
     * Called on every choice, keystroke and Send. A shop tablet's idle minutes (row 12) restart
     * on it, since touches in the sheet's own window never reach the activity's touch handler.
     */
    onActivity: () -> Unit = {},
) {
    var state by rememberSaveable(stateSaver = ReportSheetState.Saver) { mutableStateOf(ReportSheetState()) }
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color.White) {
        ReportProblemSheetContent(
            labels = labels,
            state = state,
            onReason = { onActivity(); state = state.choose(it) },
            onNote = { onActivity(); state = state.withNote(it) },
            onSend = {
                onActivity()
                val reason = state.reason
                if (reason != null && state.phase != ReportSheetState.Phase.SENDING) {
                    val note = state.note
                    state = state.sending()
                    scope.launch {
                        // Anything unexpected (the phone's database refusing the write, say) is
                        // shown as the failure it is, with Send ready again, never a crash.
                        val result = try {
                            onSubmit(reason, note)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AiReportResult.REFUSED
                        }
                        state = state.after(result)
                    }
                }
            },
        )
    }
}

/** The sheet's contents in [state], apart from the bottom sheet, so every state has a preview. */
@Composable
fun ReportProblemSheetContent(
    labels: AiReplyLabels,
    state: ReportSheetState,
    onReason: (AiReportReason) -> Unit,
    onNote: (String) -> Unit,
    onSend: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            labels.sheetTitle,
            color = Parts.Ink,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        if (state.showsForm) {
            val enabled = state.phase != ReportSheetState.Phase.SENDING
            Column(Modifier.selectableGroup()) {
                AiReportReason.entries.forEach { reason ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = state.reason == reason,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = { onReason(reason) },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioCircle(selected = state.reason == reason)
                        Text(labels.reason(reason), color = Parts.Ink, fontSize = 17.sp, lineHeight = 24.sp)
                    }
                }
            }
            OutlinedTextField(
                value = state.note,
                onValueChange = onNote,
                label = { Text(labels.noteField) },
                enabled = enabled,
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        state.statusLine(labels)?.let { line ->
            StatusLine(if (state.phase == ReportSheetState.Phase.FAILED) StatusKind.FAILURE else StatusKind.CONFIRMATION, line)
        }
        if (state.showsForm) PrimaryButton(labels.send, onClick = onSend, state = state.sendButton(labels))
        Spacer(Modifier.height(8.dp))
    }
}

/** A status line in the shared status colours, with its icon and its words (P11), announced (P19). */
@Composable
private fun StatusLine(kind: StatusKind, text: String) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(kind.container)
            .border(1.dp, kind.border, shape)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(kind.icon, contentDescription = null, tint = kind.content, modifier = Modifier.size(22.dp))
        Text(text, color = kind.content, fontSize = 16.sp, lineHeight = 22.sp)
    }
}
