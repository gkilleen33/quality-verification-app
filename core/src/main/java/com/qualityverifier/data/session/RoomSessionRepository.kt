package com.qualityverifier.data.session

import com.qualityverifier.data.db.AttachmentEntity
import com.qualityverifier.data.db.ImageFileStore
import com.qualityverifier.data.db.MessageEntity
import com.qualityverifier.data.db.DismissedSessionEntity
import com.qualityverifier.data.db.MessageWithAttachments
import com.qualityverifier.data.db.PendingTesterFeedbackEntity
import com.qualityverifier.data.db.PieceEntity
import com.qualityverifier.data.db.SessionDao
import com.qualityverifier.data.db.SessionEntity
import com.qualityverifier.domain.AssessmentContext
import com.qualityverifier.domain.Attachment
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.ItemType
import com.qualityverifier.domain.LocationFix
import com.qualityverifier.domain.Role
import com.qualityverifier.domain.SessionStart
import com.qualityverifier.domain.SessionSummary
import com.qualityverifier.domain.VerdictLevel
import com.qualityverifier.domain.WorkPart
import com.qualityverifier.domain.WorkerSlot
import com.qualityverifier.text.decodeIntake
import com.qualityverifier.text.encodeIntake
import com.qualityverifier.text.markdownToPlainText
import com.qualityverifier.text.parseAssistantContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class RoomSessionRepository(
    private val dao: SessionDao,
    private val images: ImageFileStore,
    private val now: () -> Long = System::currentTimeMillis,
) : SessionRepository {

    override fun observeSummaries(): Flow<List<SessionSummary>> =
        dao.observeSummaries().map { rows ->
            rows.mapNotNull { row ->
                val itemType = ItemType.fromId(row.itemTypeId) ?: return@mapNotNull null
                SessionSummary(
                    id = row.id,
                    itemType = itemType,
                    createdAt = row.createdAt,
                    updatedAt = row.updatedAt,
                    preview = row.previewText,
                    messageCount = row.messageCount,
                    verdictLevel = row.verdictLevelId?.let(VerdictLevel::fromId),
                    verdictLanguage = row.verdictLanguage,
                    verdictUnverifiedCount = row.verdictUnverifiedCount,
                    pieceId = row.pieceId,
                    pieceLabel = row.pieceLabel,
                    pieceStudioId = row.pieceStudioId,
                    pieceStudioChosen = row.pieceStudioChosen,
                    pieceStudioCorrected = row.pieceStudioCorrected,
                    pieceMine = row.pieceMine,
                    isFinal = row.isFinal,
                    pieceStage = row.pieceStage,
                    pieceStageSetAt = row.pieceStageSetAt,
                    pieceStageSeenAt = row.pieceStageSeenAt,
                    previewByAssistant = row.lastRole == Role.ASSISTANT.name,
                )
            }
        }

    override suspend fun applyPieceStage(pieceId: String, stage: String, setAt: Long) =
        dao.applyPieceStage(pieceId, stage, setAt, seenAt = now())

    override fun observeMessages(sessionId: String): Flow<List<ChatMessage>> =
        dao.observeMessages(sessionId).map { rows -> rows.map { it.toDomain() } }

    override suspend fun messagesOnce(sessionId: String): List<ChatMessage> =
        dao.getMessages(sessionId).map { it.toDomain() }

    override suspend fun startOf(sessionId: String): SessionStart? =
        dao.findSession(sessionId)?.let { row ->
            val piece = dao.findPiece(row.pieceId ?: row.id)
            // A linked worker's piece is the worker's: its name and label are not sent as
            // this account's (the server would ignore them, being no turn's to create).
            val mine = piece?.mine ?: true
            SessionStart(
                itemType = ItemType.fromId(row.itemTypeId),
                previousSessionId = row.previousSessionId,
                intake = decodeIntake(row.intakeAnswers),
                location = row.locationFix(),
                pieceId = row.pieceId,
                // Read from the piece each time, so a rename reaches the next turn.
                pieceLabel = piece?.label?.takeIf { mine },
                workers = dao.sessionWorkerSlots(sessionId).map {
                    WorkerSlot(it.workerId, it.name, it.part?.let(WorkPart::fromId))
                },
                intakeCode = row.intakeAnswers,
                pieceStudioId = piece?.studioId?.takeIf { mine },
                pieceStudioChosen = mine && piece?.studioChosen == true,
                isFinal = row.isFinal,
            )
        }

    override suspend fun recordLocation(sessionId: String, fix: LocationFix) {
        // Guarded in SQL rather than here: two assessments started in quick succession
        // share nothing, but one assessment can outlive more than one fix arriving.
        dao.setLocation(
            sessionId = sessionId,
            latitude = fix.latitude,
            longitude = fix.longitude,
            accuracyM = fix.accuracyMetres,
            capturedAt = fix.capturedAt,
        )
    }

    override suspend fun sessionExists(sessionId: String): Boolean =
        dao.findSession(sessionId) != null

    override suspend fun createSession(
        sessionId: String,
        itemType: ItemType,
        previousSessionId: String?,
        intake: AssessmentContext?,
        pieceId: String?,
        intakeCode: String?,
        pieceLabel: String?,
        pieceStudio: PieceStudioChoice,
        pieceMine: Boolean,
        isFinal: Boolean,
    ) {
        val timestamp = now()
        if (pieceId != null) {
            when {
                // A linked worker's piece, assessed by its studio's manager: kept under the
                // worker's name and never renamed or relabelled from here.
                !pieceMine -> {
                    dao.insertPieceIfAbsent(
                        PieceEntity(pieceId, pieceLabel, labelSyncedAt = timestamp, mine = false),
                    )
                    dao.applySyncedStudio(pieceId, null, chosen = false, corrected = false, mine = false)
                }
                // A new piece: its first assessment uses its own id as the piece id. The
                // opening turn carries the name and the studio, so both are already as good
                // as sent. Decided from the ids, not from the row: a piece from before Room
                // 11 has no row and is still not new, and the server would ignore a label
                // sent for it.
                pieceId == sessionId -> dao.upsertPiece(
                    PieceEntity(
                        pieceId, pieceLabel, labelUpdatedAt = timestamp, labelSyncedAt = timestamp,
                        studioId = (pieceStudio as? PieceStudioChoice.Studio)?.studioId,
                        studioChosen = pieceStudio != PieceStudioChoice.NotAsked,
                    ),
                )
                // A returning piece given a different name at the intake. Null means the
                // maker skipped the question, never "clear it": clearing is the card's job.
                pieceLabel != null && dao.findPiece(pieceId)?.label != pieceLabel ->
                    setPieceLabel(pieceId, pieceLabel)
            }
        }
        dao.insertSession(
            SessionEntity(
                id = sessionId,
                itemTypeId = itemType.id,
                createdAt = timestamp,
                updatedAt = timestamp,
                previewText = "",
                previousSessionId = previousSessionId,
                // Null when the intake was not finished on the phone, which is exactly
                // when there is nothing whole to carry into the next piece.
                intakeAnswers = intakeCode ?: intake?.let(::encodeIntake),
                pieceId = pieceId,
                isFinal = isFinal,
            )
        )
    }

    override suspend fun appendUserMessage(
        sessionId: String,
        text: String,
        attachments: List<Attachment>,
        composed: Boolean,
    ): ChatMessage {
        val message = insert(sessionId, Role.USER, text, attachments, composed)
        val preview = text.ifBlank {
            if (attachments.isEmpty()) "" else "${attachments.size} photo(s)"
        }
        dao.touchSession(sessionId, message.createdAt, preview.take(PREVIEW_LIMIT))
        return message
    }

    override suspend fun appendAssistantMessage(sessionId: String, text: String): ChatMessage {
        val message = insert(sessionId, Role.ASSISTANT, text, emptyList())
        val content = parseAssistantContent(text)
        // A verdict turn is stored twice over: the level badges the reports row, and its
        // headline is a far better preview than the opening words of the prose.
        val preview = content.verdict?.headline?.ifBlank { null }
            // The list cannot show styling, so flatten the formatting rather than print it.
            // Flatten before truncating: cutting first can leave half a `**` pair behind.
            ?: markdownToPlainText(content.prose.ifBlank { text })
        dao.touchSession(sessionId, message.createdAt, preview.take(PREVIEW_LIMIT))
        content.verdict?.let {
            dao.setVerdict(sessionId, it.level.id, it.language, it.unverified.size)
        }
        return message
    }

    override suspend fun deleteMessage(messageId: String) = dao.deleteMessage(messageId)

    override suspend fun deleteSession(sessionId: String) {
        dao.deleteSession(sessionId)
        images.deleteSessionImages(sessionId)
    }

    override suspend fun pruneOrphanImages() {
        images.pruneOrphans(dao.allSessionIds().toSet())
    }

    override suspend fun knownSessions(): Map<String, Long> =
        dao.sessionStamps().associate { it.id to it.updatedAt }

    override suspend fun writeSynced(session: SyncedSession, messages: List<SyncedMessage>) {
        dao.upsertSession(
            SessionEntity(
                id = session.id,
                itemTypeId = session.itemType.id,
                createdAt = session.createdAt,
                updatedAt = session.updatedAt,
                previewText = session.preview.take(PREVIEW_LIMIT),
                verdictLevelId = session.verdictLevelId,
                verdictLanguage = session.verdictLanguage,
                // Read out of the conversation we have just been handed rather than out
                // of a new sync field. The verdict block is in these messages either way,
                // and parsing it here keeps the API unchanged and gives a report the same
                // badge whichever handset it was assessed on.
                verdictUnverifiedCount = unverifiedCountIn(messages),
                previousSessionId = session.previousSessionId,
                intakeAnswers = session.intakeAnswers,
                // From the server, which is what makes the grouping survive a reinstall:
                // without it every earlier assessment would read as its own piece and the
                // next re-assessment would start a new one.
                pieceId = session.pieceId,
                isFinal = session.isFinal,
            )
        )
        session.pieceId?.let { pieceId ->
            // The server's name wins unless this phone holds a rename it has not sent.
            // Two statements that each decide for themselves, so a rename made between
            // them is kept rather than overwritten. The studio label likewise (V34).
            val syncedAt = now()
            dao.insertPieceIfAbsent(
                PieceEntity(
                    pieceId, session.pieceLabel, labelSyncedAt = syncedAt,
                    studioId = session.pieceStudioId, studioChosen = session.pieceStudioChosen,
                    studioCorrected = session.pieceStudioCorrected, mine = session.pieceMine,
                ),
            )
            dao.applySyncedLabel(pieceId, session.pieceLabel, syncedAt)
            dao.applySyncedStudio(
                pieceId, session.pieceStudioId, session.pieceStudioChosen,
                session.pieceStudioCorrected, session.pieceMine,
            )
        }
        // Cleared and rewritten rather than merged. The server is authoritative for a
        // synced assessment, and merging two orderings of the same conversation is a
        // problem nobody needs to have.
        dao.deleteMessagesOf(session.id)
        dao.upsertMessages(
            messages.map { message ->
                MessageEntity(
                    id = message.id,
                    sessionId = session.id,
                    role = message.role.name,
                    text = message.text,
                    ordinal = message.ordinal,
                    createdAt = message.createdAt,
                    // Rewritten with the rest of the conversation, which happens in
                    // ordinary use whenever the server's copy looks newer. Dropped here, the
                    // intake turn would reappear word for word — see V18.
                    composed = message.composed,
                )
            }
        )
        messages.forEach { message ->
            if (message.attachmentPaths.isEmpty()) return@forEach
            dao.upsertAttachments(
                message.attachmentPaths.mapIndexed { index, path ->
                    AttachmentEntity(
                        id = UUID.randomUUID().toString(),
                        messageId = message.id,
                        relativePath = images.relativePathOf(java.io.File(path)),
                        mimeType = "image/jpeg",
                        photoNumber = message.attachmentNumbers.getOrNull(index),
                    )
                }
            )
        }
    }

    override suspend fun pendingRemoteDeletes(): List<String> = dao.pendingDeletes()

    override suspend fun recordPendingRemoteDelete(sessionId: String) =
        dao.addPendingDelete(
            com.qualityverifier.data.db.PendingRemoteDeleteEntity(sessionId, now())
        )

    override suspend fun recordTesterFeedback(feedback: LocalTesterFeedback) =
        dao.upsertTesterFeedback(
            PendingTesterFeedbackEntity(
                sessionId = feedback.sessionId,
                mistakes = feedback.mistakes,
                mistakesDetail = feedback.mistakesDetail,
                adviceStars = feedback.adviceStars,
                itemQuality = feedback.itemQuality,
                extraFeedback = feedback.extraFeedback,
                recordedAt = System.currentTimeMillis(),
            ),
        )

    override suspend fun pendingTesterFeedback(): List<LocalTesterFeedback> =
        dao.pendingTesterFeedback().map { row ->
            LocalTesterFeedback(
                sessionId = row.sessionId,
                mistakes = row.mistakes,
                mistakesDetail = row.mistakesDetail,
                adviceStars = row.adviceStars,
                itemQuality = row.itemQuality,
                extraFeedback = row.extraFeedback,
            )
        }

    override suspend fun hasPendingTesterFeedback(sessionId: String): Boolean =
        dao.countTesterFeedback(sessionId) > 0

    override suspend fun dismissLocally(sessionId: String) =
        dao.addDismissed(
            DismissedSessionEntity(sessionId, System.currentTimeMillis()),
        )

    override suspend fun dismissedSessions(): Set<String> = dao.dismissedSessions().toSet()

    override suspend fun clearTesterFeedback(sessionId: String) =
        dao.clearTesterFeedback(sessionId)

    override suspend fun clearPendingRemoteDelete(sessionId: String) =
        dao.clearPendingDelete(sessionId)

    override suspend fun pieceLabel(pieceId: String): String? = dao.findPiece(pieceId)?.label

    override suspend fun pieceIsForStudio(pieceId: String): Boolean = dao.findPiece(pieceId)?.studioId != null

    override suspend fun pieceStudioId(pieceId: String): String? = dao.findPiece(pieceId)?.studioId

    override suspend fun setPieceLabel(pieceId: String, label: String?) {
        // A row first, for a piece from before Room 11; then the rename as an update, so
        // the piece's studio label (V34) survives it.
        dao.insertPieceIfAbsent(PieceEntity(id = pieceId))
        dao.renamePiece(pieceId, label, now())
    }

    override suspend fun unsyncedPieceLabels(): List<PieceLabelChange> =
        dao.unsyncedPieces().map { PieceLabelChange(it.id, it.label, it.labelUpdatedAt) }

    override suspend fun markPieceLabelSynced(change: PieceLabelChange) =
        dao.markPieceSynced(change.pieceId, change.asOf, now())

    override suspend fun setPieceStudio(pieceId: String, studioId: String?) {
        dao.insertPieceIfAbsent(PieceEntity(id = pieceId))
        dao.setPieceStudio(pieceId, studioId, now())
    }

    override fun observeUnsentPieceIds(): Flow<Set<String>> = dao.observeUnsentPieceIds().map { it.toSet() }

    override suspend fun photoNumbers(sessionId: String): Map<String, Int> =
        dao.photoNumbers(sessionId).associate { images.resolve(it.relativePath).absolutePath to it.photoNumber }

    override suspend fun unsyncedPieceStudios(): List<PieceStudioChange> =
        dao.unsyncedPieceStudios().mapNotNull { piece ->
            piece.studioPendingAt?.let { PieceStudioChange(piece.id, piece.studioId, it) }
        }

    override suspend fun markPieceStudioSent(change: PieceStudioChange) =
        dao.markPieceStudioSent(change.pieceId, change.asOf)

    private suspend fun insert(
        sessionId: String,
        role: Role,
        text: String,
        attachments: List<Attachment>,
        composed: Boolean = false,
    ): ChatMessage {
        val id = UUID.randomUUID().toString()
        val timestamp = now()
        dao.insertMessage(
            MessageEntity(
                id = id,
                sessionId = sessionId,
                role = role.name,
                text = text,
                ordinal = dao.nextOrdinal(sessionId),
                createdAt = timestamp,
                composed = composed,
            )
        )
        if (attachments.isNotEmpty()) {
            dao.insertAttachments(
                attachments.map { attachment ->
                    AttachmentEntity(
                        id = attachment.id,
                        messageId = id,
                        relativePath = images.relativePathOf(java.io.File(attachment.path)),
                        mimeType = attachment.mimeType,
                    )
                }
            )
        }
        return ChatMessage(id, role, text, attachments, timestamp, composed)
    }

    /** All four columns or none, so a half-written row reads as absent rather than as (0, 0). */
    private fun SessionEntity.locationFix(): LocationFix? {
        val lat = latitude ?: return null
        val lon = longitude ?: return null
        val accuracy = locationAccuracyM ?: return null
        val at = locationAt ?: return null
        return LocationFix(lat, lon, accuracy, at)
    }

    private fun MessageWithAttachments.toDomain() = ChatMessage(
        id = message.id,
        role = runCatching { Role.valueOf(message.role) }.getOrDefault(Role.USER),
        text = message.text,
        attachments = attachments.map {
            Attachment(
                id = it.id,
                path = images.resolve(it.relativePath).absolutePath,
                mimeType = it.mimeType,
            )
        },
        createdAt = message.createdAt,
        composed = message.composed,
    )

    /**
     * How many things the assessment's verdict could not check, or null if it has none.
     *
     * Searched from the end: a conversation can carry more than one verdict once the
     * customer has asked a follow-up that produced a fresh one, and the badge is about
     * where the assessment ended up.
     */
    private fun unverifiedCountIn(messages: List<SyncedMessage>): Int? =
        messages.asReversed().asSequence()
            .filter { it.role == Role.ASSISTANT }
            .mapNotNull { parseAssistantContent(it.text).verdict }
            .firstOrNull()
            ?.unverified
            ?.size

    private companion object {
        const val PREVIEW_LIMIT = 160
    }
}
