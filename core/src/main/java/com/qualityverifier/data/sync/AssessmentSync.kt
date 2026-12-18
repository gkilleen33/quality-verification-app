package com.qualityverifier.data.sync

import android.util.Log
import com.qualityverifier.data.db.SessionImageStore
import com.qualityverifier.data.auth.TokenStore
import com.qualityverifier.data.session.SessionRepository
import com.qualityverifier.data.session.SyncedMessage
import com.qualityverifier.data.session.SyncedSession
import com.qualityverifier.data.workers.ServerStudio
import com.qualityverifier.data.workers.ServerWorker
import com.qualityverifier.data.workers.StudioDays
import com.qualityverifier.data.session.ReviewAnswers
import com.qualityverifier.data.aireports.AiReplyReports
import com.qualityverifier.data.workers.StudioRepository
import com.qualityverifier.data.workers.WorkerRepository
import com.qualityverifier.domain.Employment
import com.qualityverifier.domain.ItemType
import com.qualityverifier.domain.Role
import com.qualityverifier.domain.WorkPart
import com.qualityverifier.domain.WorkerSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * Brings the phone's copy of the assessments up to date with the server's.
 *
 * Until this existed the server wrote and never read: it held every assessment while the
 * phone could not see any of them, so reinstalling the app or moving to a new handset lost
 * a customer's whole history with a perfectly good copy sitting on disk.
 *
 * Deliberately one-directional. Assessments are created on the phone and pushed by the
 * chat client as they happen, so the only thing missing was pulling down what this
 * particular handset has never seen. A two-way merge would need conflict rules for
 * conversations that cannot conflict.
 */
class AssessmentSync(
    private val client: SyncClient,
    private val sessions: SessionRepository,
    private val images: SessionImageStore,
    /** Holds the cached evaluator flag, refreshed on every run. */
    private val tokens: TokenStore,
    /** The roster, pushed before the pull and merged after it. */
    private val workers: WorkerRepository,
    /** The studios this account works at (V31), pushed and pulled with the roster. */
    private val studios: StudioRepository,
    /**
     * Whether this app has a roster at all. Kagua does not: its account would get a 403
     * from the roster route on every sync, which is a request with no answer worth paying for.
     */
    private val rosterEnabled: Boolean,
    /** Fundi Bora's answers to "Which studio are you at today?" (V34). Null in Kagua. */
    private val studioDays: StudioDays? = null,
    /** Fundi Bora testers' "Was this review helpful?" answers (V36). Null in Kagua. */
    private val reviewAnswers: ReviewAnswers? = null,
    /** Reports of a problem with a reply Claude wrote (V48, row 102), in both apps. */
    private val aiReports: AiReplyReports? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {

    data class Result(
        val fetched: Int,
        val deletesFlushed: Int,
        val reachedServer: Boolean,
        /** Evaluator reviews that reached the server, or were refused as unusable. */
        val reviews: Int = 0,
        /** Piece names that reached the server, or will never be taken. */
        val names: Int = 0,
        /** Roster writes and session worker sets that reached the server. */
        val rosterWrites: Int = 0,
        /** The push steps that did not finish ([Pushed.failed]). */
        val failed: List<SyncStep> = emptyList(),
        /**
         * Assessments the server listed, the phone lacked, and the server then would not hand
         * over: no connection by then, usually. They come with the next sync. Not ones passed
         * over on purpose (dismissed here, or of a kind this build does not know).
         */
        val missed: Int = 0,
        /**
         * Those of [missed] that this run of the app had not missed before. A first download
         * is cut short by these alone (row 81): an assessment the server fails to hand over
         * on the retry as well is one it cannot serve, not a lost signal, and waiting on it
         * would keep "can't reach the server" on Home for good on a phone that is online.
         */
        val newlyMissed: Int = 0,
    )

    /** Assessments a sync of this run of the app could not fetch, by id. See [Result.newlyMissed]. */
    private val missedBefore = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val _status = MutableStateFlow(SyncStatus())

    /** How the last [run] went: when it failed and what did not go, or nothing once one finished. */
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _firstDownloadPending = MutableStateFlow(tokens.firstDownloadPending())

    /**
     * True from a sign-in until the first [run] after it has read the server's list through
     * (v0.7.2, row 81). On a phone that does not hold the account's assessments, they arrive
     * one at a time with their photos, over minutes; Home showed one piece, then two, then
     * five, with no sign that more were coming. While this is true each app's Home says so.
     *
     * Kept in the token store as well, so it survives a restart mid-download and goes with a
     * sign-out. A run that fails leaves it set: the list was not read, so more may still come.
     */
    val firstDownloadPending: StateFlow<Boolean> = _firstDownloadPending.asStateFlow()

    /**
     * An account has entered on this phone, by a sign-in or by a registration. The container
     * calls it from the auth client once the tokens are saved. A sign-in has a first download
     * to wait for; a registration has nothing to fetch, and clears whatever an earlier account
     * left in memory.
     */
    fun entered(bySignIn: Boolean) {
        tokens.setFirstDownloadPending(bySignIn)
        _firstDownloadPending.value = bySignIn
    }

    /**
     * Pushes what the phone owes, then fetches anything it does not have, and records in
     * [status] whether it all went. A step that failed is named there, and the rest of the
     * sync still ran.
     *
     * One at a time (v0.7.1): Kagua's Home and My reports both sync when they open, and two
     * runs at once each read the phone's list before the other wrote to it, so both fetched
     * every report and its photos. A second caller waits, then runs against what the first
     * wrote, which costs one list request.
     */
    suspend fun run(): Result = runLock.withLock { runOnce() }

    private val runLock = Mutex()

    /**
     * Runs [block] while no sync is running, and lets none start until it returns (v0.7.2,
     * row 76). The clear after an account is deleted runs in here: a sync that wrote an
     * assessment or a photo during the clear, or after it, would put back what the person
     * had just deleted.
     *
     * The lock is what guarantees it: [block] starts only once the running sync has left,
     * and a sync that asks meanwhile waits. The flag is what makes the wait short: the
     * running sync stops at its next step, before it writes anything more, and one queued
     * ahead of [block] stops as soon as it gets the lock. One queued behind [block] may
     * find the flag already down and run; the caller has removed the tokens by then, so it
     * asks the server for nothing.
     *
     * @param whileWaiting run once the flag is up, and again every [STOP_POLL_MILLIS] until
     *   the lock is free. The container cancels the requests in flight here, so the running
     *   sync is not left waiting on a photo. More than once, because the sync may have
     *   passed its last check and started one more request just after the first cancel.
     */
    suspend fun <T> stoppedWhile(whileWaiting: () -> Unit = {}, block: suspend () -> T): T {
        stopAsked.incrementAndGet()
        try {
            whileWaiting()
            // Polled rather than queued for, so there is a moment to cancel again in. A
            // sync queued ahead gets the lock first, finds the flag up and leaves at once.
            while (!runLock.tryLock()) {
                delay(STOP_POLL_MILLIS)
                whileWaiting()
            }
            try {
                return block()
            } finally {
                runLock.unlock()
            }
        } finally {
            stopAsked.decrementAndGet()
        }
    }

    private val stopAsked = AtomicInteger(0)

    /**
     * Ends this sync if [stoppedWhile] is waiting for it. As a cancellation, which every
     * caller already treats as "not a failure": the status keeps what the last finished
     * sync left, and no screen says the sync failed.
     */
    private fun stopIfAsked() {
        if (stopAsked.get() > 0) throw CancellationException("Sync stopped: the phone's copy is being cleared")
    }

    private suspend fun runOnce(): Result {
        stopIfAsked()
        // Whose first download this run may end (row 81). A run started for an account that
        // has since signed out must not end the next account's.
        val account = tokens.userId()
        val firstDownload = _firstDownloadPending.value
        val result = try {
            pushAndPull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _status.value = SyncStatus(failedAt = now(), failed = listOf(SyncStep.PULL), lastSucceededAt = _status.value.lastSucceededAt)
            throw e
        }
        // During a first download, an assessment the server listed and would not hand over is
        // a download that did not finish: the signal went part-way. Said as a failed pull, so
        // Home shows "can't reach the server" with its "Try again" rather than a short list
        // and nothing else (row 81). On an ordinary sync it is as before: fetched next time.
        // Only for assessments not missed before: one that fails on the retry too does not
        // hold the download open.
        val cutShort = firstDownload && result.reachedServer && result.newlyMissed > 0
        val failed = result.failed + listOfNotNull(SyncStep.PULL.takeIf { !result.reachedServer || cutShort })
        // The pieces on the phone are the server's as of any sync that reached it, even one
        // where a single row was refused.
        val reached = if (result.reachedServer) now() else _status.value.lastSucceededAt
        _status.value = if (failed.isEmpty()) {
            SyncStatus(lastSucceededAt = reached)
        } else {
            SyncStatus(failedAt = now(), failed = failed, lastSucceededAt = reached)
        }
        // The server's list was read through and everything on it fetched: whatever it had for
        // this account is on the phone, so the first download after a sign-in is over.
        if (firstDownload && result.reachedServer && !cutShort && account != null && tokens.userId() == account) {
            tokens.setFirstDownloadPending(false)
            _firstDownloadPending.value = false
        }
        return result
    }

    /**
     * Pushes what the phone owes, then fetches anything it does not have.
     *
     * Deletions go first on purpose: otherwise a sync could re-download the very
     * assessment the customer just deleted, because the server has not been told yet.
     * Evaluator reviews go up in the same pass and for the same reason — they are unsent
     * local work, and a failing pull should not strand them for another cycle.
     */
    private suspend fun pushAndPull(): Result = withContext(io) {
        val pushed = push()
        val (deletes, reviews, names, rosterWrites) = pushed

        // Refreshed here so a promotion in the portal reaches the phone without a
        // re-install. Null means the server was unreachable, in which case the cached
        // answer is better than assuming either way.
        // The account's own number comes with it (row 52), for the studio form; a server
        // before v0.7.0 sends none, and the copy from sign-in is kept.
        stopIfAsked()
        client.profileFlags()?.let { flags ->
            tokens.setTester(flags.isTester)
            // A shop's tablet (row 12), on the same footing: the sign-in answer set it, and
            // this keeps it right if that answer was missed.
            tokens.setShopMode(flags.shopMode)
            flags.phone?.let(tokens::setOwnPhone)
        }

        // The roster comes down before the sessions that refer to it.
        stopIfAsked()
        if (rosterEnabled) client.workers()?.let { roster ->
            stopIfAsked()
            workers.mergeFromServer(
                roster.map {
                    ServerWorker(
                        it.id, it.name, it.archivedAt, phone = it.phone,
                        // Null from a server before V30, which the repository reads as
                        // "no opinion"; a kind this build does not know reads the same way.
                        employment = it.employment?.let(Employment::fromId),
                        linked = it.linked,
                    )
                },
            )
        }
        // The studio list too, with the server's word on which are linked.
        stopIfAsked()
        if (rosterEnabled) client.studios()?.let { list ->
            stopIfAsked()
            studios.mergeFromServer(
                list.map { ServerStudio(it.id, it.name, it.phone, it.archivedAt, it.linked) },
            )
        }

        stopIfAsked()
        val remote = client.sessions()
            ?: return@withContext Result(
                0, deletes, reachedServer = false, reviews = reviews, names = names, rosterWrites = rosterWrites,
                failed = pushed.failed,
            )

        val known = sessions.knownSessions()
        // Reports the customer dropped from this phone while choosing to leave our copy
        // alone. Fetching them back would make the delete look like it failed.
        val dismissed = sessions.dismissedSessions()
        var fetched = 0
        var missed = 0
        var newlyMissed = 0
        for (summary in remote) {
            // Before each assessment, so a clear waits for one request at most, not the list.
            stopIfAsked()
            if (summary.id in dismissed) continue
            // A piece's stage (V44, row 55) changes without its assessments changing, so it is
            // read from every summary, not only from the ones fetched below. Kept only when
            // newer than the phone's, which also covers a set made on this phone a moment ago.
            val stagedPiece = summary.pieceId
            val stage = summary.pieceStage
            val stageAt = summary.pieceStageSetAt
            if (stagedPiece != null && stage != null && stageAt != null) {
                sessions.applyPieceStage(stagedPiece, stage, stageAt)
            }
            val localStamp = known[summary.id]
            // Skip anything the phone already has at the same age or newer. The common
            // case is a phone that created the assessment itself, so most of a list will
            // be skipped without a second request.
            if (localStamp != null && localStamp >= summary.updatedAt) continue

            val detail = client.session(summary.id)
            if (detail == null) {
                missed++
                // The first time this run of the app has missed it. One the server will not
                // hand over twice running is not a lost signal: see [Result.newlyMissed].
                if (missedBefore.add(summary.id)) newlyMissed++
                continue
            }
            missedBefore.remove(summary.id)
            val itemType = ItemType.fromId(detail.session.itemTypeId)
            if (itemType == null) {
                // A protocol this build does not know about — an older app against a newer
                // server. Skipped rather than guessed, so it reappears after an update
                // instead of being stored as the wrong kind of thing.
                Log.w(TAG, "Skipping ${summary.id}: unknown item type ${detail.session.itemTypeId}")
                continue
            }

            // Each photo keeps the number the server gives it, counted across the whole
            // conversation (PhotoShelf), whether or not it downloads: a defect names its
            // photo by that number (row 19), and a gap must not shift the rest.
            var photoNumber = 0
            val messages = detail.messages.map { message ->
                val fetched = message.blobs.map { sha -> ++photoNumber to fetchPhoto(summary.id, sha) }
                    .filter { it.second != null }
                SyncedMessage(
                    id = message.id,
                    role = if (message.role == "USER") Role.USER else Role.ASSISTANT,
                    text = message.text,
                    ordinal = message.ordinal,
                    createdAt = message.createdAt,
                    attachmentPaths = fetched.map { it.second!! },
                    attachmentNumbers = fetched.map { it.first },
                    composed = message.composed,
                )
            }

            stopIfAsked()
            sessions.writeSynced(
                SyncedSession(
                    id = detail.session.id,
                    itemType = itemType,
                    createdAt = detail.session.createdAt,
                    updatedAt = detail.session.updatedAt,
                    preview = detail.session.preview,
                    verdictLevelId = detail.session.verdictLevelId,
                    verdictLanguage = detail.session.verdictLanguage,
                    previousSessionId = detail.session.previousSessionId,
                    intakeAnswers = detail.session.intakeAnswers,
                    pieceId = detail.session.pieceId,
                    pieceLabel = detail.session.pieceLabel,
                    pieceMine = detail.session.pieceMine,
                    pieceStudioId = detail.session.pieceStudioId,
                    pieceStudioChosen = detail.session.pieceStudioChosen,
                    pieceStudioCorrected = detail.session.pieceStudioCorrected,
                    isFinal = detail.session.final,
                ),
                messages,
            )
            // A piece first seen in this sync has its row only now.
            if (stagedPiece != null && stage != null && stageAt != null) {
                sessions.applyPieceStage(stagedPiece, stage, stageAt)
            }
            if (rosterEnabled) workers.applySynced(
                detail.session.id,
                detail.session.workers.map { WorkerSlot(it.workerId, part = it.part?.let(WorkPart::fromId)) },
            )
            fetched++
        }
        Result(
            fetched, deletes, reachedServer = true, reviews = reviews, names = names, rosterWrites = rosterWrites,
            failed = pushed.failed, missed = missed, newlyMissed = newlyMissed,
        )
    }

    /** What one [push] sent, counted as [Result] counts it. */
    data class Pushed(
        val deletes: Int,
        val reviews: Int,
        val names: Int,
        val rosterWrites: Int,
        /** The steps that threw, or left rows unsent; each was logged. Empty when all went. */
        val failed: List<SyncStep> = emptyList(),
    )

    /**
     * Sends everything the phone owes the server, and fetches nothing.
     *
     * The first half of [run], and on its own the push at sign-out (see
     * `AppContainer.signOut`): the account's queues have to reach the server before a
     * different account's sign-in clears them, and a pull then would only download photos
     * for an account that is leaving.
     *
     * Unanswered turns are not in it. Resending one costs a model call, which is the
     * customer's to choose with the retry on that conversation (see `ChatViewModel`).
     */
    suspend fun push(): Pushed = withContext(io) {
        // Each step on its own (v0.6.0, row 6): one that throws, a full disk or a reply
        // that will not parse, used to end the push there, and every later step waited a
        // cycle behind it. Now it is logged and named in [Pushed.failed], and the rest go.
        // A step whose rows stay unsent without throwing is named too, so the screens can
        // say the last sync did not finish.
        val failed = mutableListOf<SyncStep>()
        suspend fun step(which: SyncStep, block: suspend () -> Pair<Int, Boolean>): Int =
            try {
                stopIfAsked()
                val (sent, allSent) = block()
                if (!allSent) failed += which
                sent
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Sync step ${which.name} failed; kept for the next sync", e)
                failed += which
                0
            }

        val deletes = step(SyncStep.DELETES) {
            var sent = 0
            var all = true
            for (id in sessions.pendingRemoteDeletes()) {
                if (client.deleteSession(id)) {
                    sessions.clearPendingRemoteDelete(id)
                    sent++
                } else {
                    all = false
                }
            }
            sent to all
        }

        // Reviews go up before anything comes down, same as deletes: they are the phone's
        // own unsent work, and a pull failing should not strand them for another cycle.
        val reviews = step(SyncStep.REVIEWS) { pushReviews() to sessions.pendingTesterFeedback().isEmpty() } +
            step(SyncStep.REVIEW_ANSWERS) {
                val answers = reviewAnswers ?: return@step 0 to true
                answers.push().let { it to answers.allSent() }
            }

        // Reports of an AI reply (row 102), the phone's own unsent work like the reviews. Not
        // counted in any field of the result; a report left unsent names the step in [failed].
        step(SyncStep.AI_REPORTS) {
            val reports = aiReports ?: return@step 0 to true
            reports.push().let { it to reports.allSent() }
        }

        // Names too, and before the pull for the same reason: a pull that landed first
        // would write the server's older name over the one the maker just typed.
        var names = step(SyncStep.PIECE_NAMES) {
            var sent = 0
            var all = true
            for (change in sessions.unsyncedPieceLabels()) {
                if (client.renamePiece(change.pieceId, change.label)) {
                    sessions.markPieceLabelSynced(change)
                    sent++
                } else {
                    all = false
                }
            }
            sent to all
        }
        // Studio labels (V34) on the same footing as the names: a pull landing first would
        // put the server's label back over the maker's correction.
        names += step(SyncStep.PIECE_STUDIOS) {
            var sent = 0
            var all = true
            for (change in sessions.unsyncedPieceStudios()) {
                if (client.setPieceStudio(change.pieceId, change.studioId)) {
                    sessions.markPieceStudioSent(change)
                    sent++
                } else {
                    all = false
                }
            }
            sent to all
        }
        // Today's studio, if answering it did not reach the server at the time.
        names += step(SyncStep.STUDIO_DAYS) {
            val days = studioDays ?: return@step 0 to true
            days.push().let { it to days.allSent() }
        }

        // The roster before any session that names it, so the server never meets a
        // worker id it has no row for.
        var rosterAllSent = true
        var rosterWrites = step(SyncStep.WORKERS) {
            var sent = 0
            if (rosterEnabled) for (change in workers.unsynced()) {
                if (client.upsertWorker(change.id, change.name, change.archived, change.phone, change.employment)) {
                    workers.markSynced(change)
                    sent++
                } else {
                    rosterAllSent = false
                }
            }
            sent to rosterAllSent
        }
        if (SyncStep.WORKERS in failed) rosterAllSent = false
        // The studio list, on the same footing as the roster: the phone's own unsent work.
        rosterWrites += step(SyncStep.STUDIOS) {
            var sent = 0
            var all = true
            if (rosterEnabled) for (change in studios.unsynced()) {
                if (client.upsertStudio(change.id, change.name, change.phone, change.archived)) {
                    studios.markSynced(change)
                    sent++
                } else {
                    all = false
                }
            }
            sent to all
        }
        // Only once every worker is there: a set naming a worker the server has not got
        // would be refused for good, and the edit lost. Left pending, it goes next time.
        rosterWrites += step(SyncStep.SESSION_WORKERS) {
            var sent = 0
            var all = true
            if (rosterEnabled && rosterAllSent) {
                for (pending in workers.pendingSessions()) {
                    if (client.replaceSessionWorkers(pending.sessionId, workers.workersOf(pending.sessionId))) {
                        workers.clearPending(pending)
                        sent++
                    } else {
                        all = false
                    }
                }
            } else if (rosterEnabled) {
                all = workers.pendingSessions().isEmpty()
            }
            sent to all
        }
        Pushed(
            deletes = deletes, reviews = reviews, names = names, rosterWrites = rosterWrites,
            failed = failed.toList(),
        )
    }

    /**
     * Sends the evaluator reviews this phone is still holding, returning how many went.
     *
     * Callable on its own so that finishing a questionnaire can push it immediately.
     * Until it was, the only flush points were the Reports screen and a deletion, so a
     * review sat on the handset until its author happened to open a list they had no
     * reason to open — an evaluator finishes an assessment and closes the app.
     *
     * Cheap and self-contained on purpose: no pull, no photo downloads, nothing that would
     * make answering five questions cost an evaluator a list refresh on a metered
     * connection. A failure leaves the row where it is for [run] to retry.
     */
    suspend fun pushReviews(): Int = withContext(io) {
        var sent = 0
        for (feedback in sessions.pendingTesterFeedback()) {
            if (client.submitTesterFeedback(feedback)) {
                sessions.clearTesterFeedback(feedback.sessionId)
                sent++
            }
        }
        sent
    }

    /**
     * Writes a photo to local storage, returning its path.
     *
     * A photo that will not download is skipped rather than failing the assessment: a
     * conversation with eight of nine photos is worth having, and the text of the verdict
     * is the part somebody acts on.
     */
    private suspend fun fetchPhoto(sessionId: String, sha256: String): String? {
        stopIfAsked()
        val bytes = client.blob(sha256)
        if (bytes == null) {
            Log.w(TAG, "Could not fetch a photo for $sessionId")
            return null
        }
        stopIfAsked()
        val file = runCatching { images.newImageFile(sessionId) }.getOrNull() ?: return null
        return runCatching {
            file.writeBytes(bytes)
            file.absolutePath
        }.getOrNull()
    }

    private companion object {
        const val TAG = "AssessmentSync"

        /** How often [stoppedWhile] looks for the lock, and cancels again, while a sync holds it. */
        const val STOP_POLL_MILLIS = 50L
    }
}

/** The steps of [AssessmentSync.push], named in [AssessmentSync.Pushed.failed] and the log. */
enum class SyncStep {
    DELETES, REVIEWS, REVIEW_ANSWERS, AI_REPORTS, PIECE_NAMES, PIECE_STUDIOS, STUDIO_DAYS,
    WORKERS, STUDIOS, SESSION_WORKERS, PULL,
}

/**
 * How the last sync went (v0.6.0, row 6), for the workers screen and the pieces list.
 * [failedAt] is when the most recent sync failed, or null once one has finished; [failed]
 * names what did not go. Kept in memory: a restarted app syncs again before it matters.
 */
data class SyncStatus(
    val failedAt: Long? = null,
    val failed: List<SyncStep> = emptyList(),
    /**
     * When a sync last reached the server in this process, or null (v0.7.1, row 56): Fundi
     * Bora's red box says the pieces shown are the phone's own from then. Kept through a
     * failure. In memory, so a restarted app has none until its first sync.
     */
    val lastSucceededAt: Long? = null,
)

/**
 * When Home says a sign-in's first download is still running (v0.7.2, row 81): "Getting your
 * pieces. More may appear." Apart from the screens, so both apps decide it the same way and a
 * test can hold it.
 */
object FirstDownload {
    /**
     * While the first download is [pending], unless the last sync could not read from the
     * server and no retry is running: the red "can't reach the server" box says that, and
     * nothing is being fetched to wait for. Never on an ordinary sync, when nothing is pending.
     */
    fun shows(pending: Boolean, status: SyncStatus, syncing: Boolean): Boolean =
        pending && !(!syncing && status.failedAt != null && SyncStep.PULL in status.failed)
}
