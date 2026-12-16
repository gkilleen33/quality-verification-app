package com.qualityverifier.tracker.data

import android.util.Log
import com.qualityverifier.domain.MobileMoneyNetwork
import com.qualityverifier.domain.MpesaCategory
import com.qualityverifier.domain.MpesaDirection
import com.qualityverifier.domain.MpesaType
import com.qualityverifier.mpesa.MpesaEntry
import com.qualityverifier.mpesa.MpesaRecord
import com.qualityverifier.mpesa.NotificationMessage
import com.qualityverifier.mpesa.TrackerIntake
import com.qualityverifier.mpesa.TrackerReading
import com.qualityverifier.mpesa.TrackerRecord
import com.qualityverifier.text.TrackerConsentText
import com.qualityverifier.text.sha256Hex
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A transaction with what the person said about it, and the network it came from. */
data class TrackerEntry(val network: MobileMoneyNetwork, val entry: MpesaEntry)

/**
 * When ExpenseLog asks the sending question again (row 86; Nathan, 11 December 2026). The
 * server holds this account's agreement to an older wording of it, which said "academic
 * research only", and no longer lets the phone send under it. Asked only of a phone that is
 * reading (sending is never asked without reading), with no withdrawal still to tell the
 * server (the person stopped, and the server will hear), and once per wording: after "Not
 * now" the person turns sending on from Settings, as anyone with sending off does.
 */
object SendingAskedAgain {
    fun asks(
        answers: QuestionAnswers,
        switches: TrackerSwitches,
        pendingWithdrawals: Set<String>,
        askedFor: String?,
        current: String = TrackerConsentText.VERSION,
    ): Boolean = answers.sendAskedAgain &&
        switches.reading &&
        TrackerPreference.READ !in pendingWithdrawals &&
        TrackerPreference.SEND !in pendingWithdrawals &&
        askedFor != current
}

/** What storing one message came to. */
enum class TakeOutcome {
    /** A transaction this phone did not hold. Worth a push. */
    STORED,

    /** Already held, or a count already made: the same message read again. */
    ALREADY_HELD,

    /** Counted as unread for its day. */
    COUNTED,

    /** Not stored and not counted: reading off, before the agreement, or no money moved. */
    NOTHING,
}

/**
 * PesaLog's records on the phone: what the listener stores, what the log shows, the two
 * questions, the push to the server, and deleting the server's copy.
 *
 * The same shape Fundi Bora's M-Pesa records had until v0.7.1 deleted its SMS reader (row 17),
 * with PesaLog's own tables and routes, and Airtel Money as well as M-Pesa.
 */
class TrackerRepository(
    private val dao: TrackerDao,
    private val prefs: TrackerPreference,
    private val api: TrackerApi,
    private val now: () -> Long = System::currentTimeMillis,
) {

    val switches: StateFlow<TrackerSwitches> = prefs.switches
    val listener: StateFlow<ListenerStatus> = prefs.listener

    // ---- reading

    /**
     * Stores what one notification message amounts to (TrackerIntake). Nothing is stored or
     * counted once reading is off: the switch is read again here, for every message, so a
     * listener callback that began before the switch moved stores nothing after it.
     */
    suspend fun take(message: NotificationMessage): TakeOutcome {
        val since = prefs.readingSince ?: return TakeOutcome.NOTHING
        val at = now()
        return when (val reading = TrackerIntake.read(message, since)) {
            is TrackerReading.Read -> {
                prefs.messageFound(at)
                if (dao.insertIfNew(reading.record.toEntity(at)) != -1L) {
                    TakeOutcome.STORED
                } else {
                    // A copy read earlier from a notification cut before its balance ("...New
                    // M-PESA") has no balance or fee; this copy may have them. Filled only
                    // before upload.
                    val record = reading.record.record
                    dao.fillMissing(reading.record.network.id, record.code, record.feeKes, record.balanceAfterKes)
                    TakeOutcome.ALREADY_HELD
                }
            }
            is TrackerReading.Unread -> {
                prefs.messageFound(at)
                // The same message, seen again in an updated or reposted notification, counts once.
                val key = sha256Hex("${message.network.id}|${message.receivedAt}|${message.text}".toByteArray())
                dao.pruneCounted(before = at - COUNTED_KEEP_MILLIS)
                val counted = dao.countUnread(reading.network.id, reading.day.toString(), CountedUnreadEntity(key, at), at)
                if (counted) TakeOutcome.COUNTED else TakeOutcome.ALREADY_HELD
            }
            TrackerReading.Ignored, TrackerReading.NotMoney -> TakeOutcome.NOTHING
        }
    }

    fun listenerConnected() = prefs.listenerConnected(now())
    fun listenerDisconnected() = prefs.listenerDisconnected(now())

    // ---- the screens

    fun observeEntries(): Flow<List<TrackerEntry>> = dao.observeAll().map { rows -> rows.mapNotNull { it.toEntry() } }

    fun observeEntry(network: String, code: String): Flow<TrackerEntry?> = dao.observe(network, code).map { it?.toEntry() }

    /**
     * Records what the person says a transaction was for. Local first; the server hears on
     * the next push, if sending is on. The screen offers only the categories the direction
     * allows (MpesaCategory.choicesFor), which the server holds too.
     */
    suspend fun annotate(network: String, code: String, category: MpesaCategory?, comment: String?) {
        // Cut by characters as the server counts them (code points), never inside a pair.
        val text = comment?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (it.codePointCount(0, it.length) <= MAX_COMMENT) it else it.substring(0, it.offsetByCodePoints(0, MAX_COMMENT))
        }
        dao.annotate(network, code, category?.id, text, now())
    }

    // ---- the two questions

    // Each of the four below is the person turning a switch, which also ends any answers owed
    // since the terms (row 98): their own choice is newer than anything the server holds.

    /** Agrees to reading, and reads from [at], the moment the person said yes. */
    suspend fun agreeToReading(at: Long): ConsentOutcome {
        // A withdrawal made offline goes first, so the server's newest row is this agreement.
        flushWithdrawals()
        val outcome = api.agree(TrackerPreference.READ)
        if (outcome == ConsentOutcome.Agreed) {
            prefs.startReading(at)
            prefs.answersOwed = false
        }
        return outcome
    }

    /** Agrees to sending. Only after reading: the server refuses it otherwise. */
    suspend fun agreeToSending(): ConsentOutcome {
        if (!prefs.switches.value.reading) return ConsentOutcome.Failed
        flushWithdrawals()
        val outcome = api.agree(TrackerPreference.SEND)
        if (outcome == ConsentOutcome.Agreed) {
            prefs.startSending()
            prefs.answersOwed = false
        }
        return outcome
    }

    /** Stops reading and sending on this phone at once; the server hears when it can. */
    suspend fun stopReading() {
        prefs.stopReading()
        prefs.answersOwed = false
        flushWithdrawals()
    }

    /** Stops sending on this phone at once; the server hears when it can. */
    suspend fun stopSending() {
        prefs.stopSending()
        prefs.answersOwed = false
        flushWithdrawals()
    }

    /**
     * After a sign-in on a phone that has no answers recorded: takes the server's word for
     * what this account already agreed to elsewhere, so the questions are not asked again.
     * Reading counts only messages that arrive from now on, here, since nothing older was
     * agreed to on this phone.
     *
     * Never turns on a switch the person turned off here while the server could not hear it
     * (row 96): the withdrawal still waiting to be sent is the newer answer, and turning the
     * switch on would also forget it (startReading and startSending clear it). Stopping reading
     * withdraws sending too, so a reading withdrawal still waiting keeps both off.
     *
     * Answers read end any answers owed since the terms (row 98), whatever they turned on.
     * Answers not read leave them owed, and change nothing. Answers owed when the read began, and
     * no longer owed, or owed afresh, when it ends are not taken, and null is returned: while they
     * were on their way the person turned a switch, deleted their records, or signed out (and
     * perhaps another account signed in), and that is newer. Without this, a slow read at an
     * opening could turn reading back on just after the person turned it off and the server
     * recorded it, or apply one account's answers to the next.
     */
    suspend fun adoptServerAnswers(): QuestionAnswers? {
        val turn = prefs.answersOwedTurn.takeIf { prefs.answersOwed }
        val answers = api.answers() ?: return null
        if (turn != null && (!prefs.answersOwed || prefs.answersOwedTurn != turn)) return null
        val pending = prefs.pendingWithdrawals
        if (answers.readAgreed && !prefs.switches.value.reading && TrackerPreference.READ !in pending) {
            prefs.startReading(now())
        }
        if (answers.sendAgreed && prefs.switches.value.reading && !prefs.sending &&
            TrackerPreference.SEND !in pending && TrackerPreference.READ !in pending
        ) {
            prefs.startSending()
        }
        prefs.answersOwed = false
        return answers
    }

    /**
     * Whether the server's answers are still to be taken (row 98). Accepting ExpenseLog's terms
     * records reading and sending on the server (row 96), and the step after the terms takes
     * them; when it cannot, for example with no signal, each opening that starts on Home takes
     * them instead (AtOpening).
     */
    val answersOwed: Boolean get() = prefs.answersOwed

    /** The server holds the person's agreement to ExpenseLog's terms, so its answers are owed. */
    fun oweAnswers() {
        prefs.answersOwed = true
    }

    /**
     * Signing out ends answers owed. Whoever signs in next passes the terms screen again, which
     * owes them again (TermsViewModel).
     */
    fun signedOut() {
        prefs.answersOwed = false
    }

    /**
     * Whether ExpenseLog asks the sending question again now (row 86), from the server's
     * [answers]; null, when the server could not be reached, asks nothing, and the next
     * opening that reaches it decides. When it asks, sending stops here at once, without a
     * withdrawal: the older agreement stays on record, it is only no longer in force, and the
     * server refuses uploads under it anyway. Records keep being read and kept meanwhile, and
     * go with the next push after a yes, as anything kept while sending is off does.
     */
    fun asksSendingAgain(answers: QuestionAnswers?): Boolean {
        val asks = answers != null && SendingAskedAgain.asks(
            answers = answers,
            switches = prefs.switches.value,
            pendingWithdrawals = prefs.pendingWithdrawals,
            askedFor = prefs.sendingAskedAgainFor,
        )
        if (asks && prefs.sending) prefs.stopSending(record = false)
        return asks
    }

    /** [asksSendingAgain], asking the server first. */
    suspend fun asksSendingAgain(): Boolean = asksSendingAgain(api.answers())

    /**
     * The person said "Not now" to the sending question asked again: it is not asked again for
     * this wording, and Settings turns sending on. A yes is recorded by [agreeToSending] as any
     * yes is, and needs nothing here.
     */
    fun sendingAskedAgainAnswered() = prefs.sendingAskedAgain(TrackerConsentText.VERSION)

    /** Whether the account just signed in is one PesaLog can use. */
    suspend fun accountCheck(): AccountCheck = api.accountCheck()

    // ---- the push

    private val pushing = Mutex()

    /**
     * Sends what the phone owes: withdrawals, then, while sending is on, new transactions,
     * notes on transactions the server holds, and unread counts. Everything not confirmed
     * stays and is tried again at the next push. One push at a time: the listener and the
     * screens can each start one. The sending switch is read again before every request.
     *
     * Returns how many rows the server confirmed.
     */
    suspend fun push(): Int = pushing.withLock {
        flushWithdrawals()
        var confirmed = 0

        while (prefs.sending) {
            val batch = dao.notUploaded(BATCH)
            if (batch.isEmpty()) break
            when (val outcome = api.upload(batch)) {
                is UploadOutcome.Done -> {
                    // A refused row is marked too: it would be refused again, and leaving it
                    // would put it at the head of every batch for ever.
                    val done = outcome.accepted + outcome.rejected
                    if (done.isEmpty()) break
                    val at = now()
                    done.forEach { dao.markUploaded(it.network, it.code, at) }
                    confirmed += outcome.accepted.size
                    if (outcome.rejected.isNotEmpty()) Log.w(TAG, "Server refused ${outcome.rejected.size} transactions")
                }
                UploadOutcome.SendingRefused -> return@withLock confirmed.also { serverRefusedSending() }
                UploadOutcome.Later -> return@withLock confirmed
            }
            if (batch.size < BATCH) break
        }

        for (row in dao.unsyncedAnnotations()) {
            if (!prefs.sending) return@withLock confirmed
            val annotatedAt = row.annotatedAt!!
            when (api.annotate(row)) {
                NoteOutcome.SAVED -> {
                    dao.markAnnotationSynced(row.network, row.code, annotatedAt)
                    confirmed++
                }
                NoteOutcome.DROPPED -> dao.markAnnotationSynced(row.network, row.code, annotatedAt)
                NoteOutcome.LATER -> Unit
                NoteOutcome.SENDING_REFUSED -> return@withLock confirmed.also { serverRefusedSending() }
            }
        }

        for (days in dao.unsyncedUnreadDays().chunked(UNREAD_ROWS_PER_REQUEST)) {
            if (!prefs.sending) break
            when (api.unread(days, TrackerIntake.PARSER_VERSION)) {
                true -> {
                    days.forEach { dao.markUnreadDaySynced(it.network, it.day, it.updatedAt) }
                    confirmed += days.size
                }
                null -> return@withLock confirmed.also { serverRefusedSending() }
                false -> break
            }
        }
        confirmed
    }

    // ---- deletion

    /**
     * Deletes every record PesaLog sent from this account on the server (terms section 8).
     * The server withdraws sending in the same step, so sending stops here too, with nothing
     * more to tell it. The rows on this phone stay, marked as sent, so turning sending on
     * again later does not send them back. It turns sending off as the person's own choice, so
     * it also ends any answers owed since the terms (row 98).
     */
    suspend fun deleteFromServer(): DeleteOutcome = pushing.withLock {
        val outcome = api.deleteRecords()
        if (outcome is DeleteOutcome.Deleted) {
            prefs.stopSending(record = false)
            prefs.answersOwed = false
        }
        outcome
    }

    /**
     * Sends any withdrawal the server has not recorded yet: at sign-out, before the tokens go;
     * and before ExpenseLog's terms are agreed (row 96), as [agreeToReading] does before its
     * agreement, since accepting the terms records reading and sending unless the server's
     * newest row for each is a withdrawal.
     */
    suspend fun sendWithdrawals() = flushWithdrawals()

    /** Sends the withdrawals made on this phone that the server has not recorded. */
    private suspend fun flushWithdrawals() {
        // Reading first: on the server it withdraws sending as well.
        for (kind in listOf(TrackerPreference.READ, TrackerPreference.SEND)) {
            if (kind in prefs.pendingWithdrawals && api.withdraw(kind)) prefs.withdrawalRecorded(kind)
        }
    }

    /** The server holds no agreement to sending: withdrawn on another phone, or never recorded. */
    private fun serverRefusedSending() {
        Log.i(TAG, "Server holds no agreement to sending; sending turned off on this phone")
        prefs.stopSending(record = false)
    }

    private companion object {
        const val TAG = "TrackerRepository"

        /** Transactions per upload. The server takes up to 500. */
        const val BATCH = 100

        /** V33's tracker_transactions_comment_length. */
        const val MAX_COMMENT = 500

        /** Unread rows per request. The server takes up to 124. */
        const val UNREAD_ROWS_PER_REQUEST = 60

        /** How long a counted message's key is kept: longer than a notification stays up. */
        const val COUNTED_KEEP_MILLIS = 7L * 24 * 60 * 60 * 1000
    }
}

private fun TrackerRecord.toEntity(storedAt: Long) = TransactionEntity(
    network = network.id,
    code = record.code,
    direction = record.direction.id,
    type = record.type.id,
    amountKes = record.amountKes,
    feeKes = record.feeKes,
    balanceAfterKes = record.balanceAfterKes,
    occurredAt = record.occurredAt,
    counterpartyName = record.counterpartyName,
    counterpartyPhone = record.counterpartyPhone,
    parserVersion = TrackerIntake.PARSER_VERSION,
    storedAt = storedAt,
    counterpartyMasked = record.counterpartyMasked,
)

/** Null for a row a later build wrote with a vocabulary this one does not know. */
private fun TransactionEntity.toEntry(): TrackerEntry? {
    val record = MpesaRecord(
        code = code,
        direction = MpesaDirection.fromId(direction) ?: return null,
        type = MpesaType.fromId(type) ?: return null,
        amountKes = amountKes,
        feeKes = feeKes,
        balanceAfterKes = balanceAfterKes,
        occurredAt = occurredAt,
        counterpartyName = counterpartyName,
        counterpartyPhone = counterpartyPhone,
        counterpartyMasked = counterpartyMasked,
    )
    val network = MobileMoneyNetwork.fromId(network) ?: return null
    return TrackerEntry(network, MpesaEntry(record, MpesaCategory.fromId(category), pieceId = null, comment = comment))
}
