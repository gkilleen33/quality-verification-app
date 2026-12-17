package com.qualityverifier.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * A report of a problem with a reply Claude wrote, made on this phone (v0.7.4, release scope
 * row 102; server V48). Kept until the server accepts it, and then kept with [sentAt] set, so
 * the control under the reply reads "Reported" for good. A report the server refuses is deleted,
 * and the control offers the sheet again.
 *
 * [id] is the report id the server deduplicates on, so a report sent again after a lost answer
 * records nothing new. [messageId] is this phone's id for the reply, which is the server's only
 * for a reply the phone downloaded; [replySha256] is the SHA-256 of the reply's original text
 * (ReplyTranslation.keyOf), by which the server finds the rest. One report per reply on this
 * phone, as the server keeps one per account per reply: keyed by the session and the hash, not
 * by [messageId], because a sync that finds the server's copy newer rewrites the conversation
 * under the server's ids, and the text, unlike the id, survives that.
 *
 * Never part of the conversation: nothing here writes a message, so a report cannot reach Claude.
 */
@Entity(
    tableName = "ai_reply_reports",
    indices = [Index(value = ["sessionId", "replySha256"], unique = true)],
)
data class AiReplyReportEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val messageId: String,
    val replySha256: String,
    /** AiReportReason's id: `offensive`, `wrong` or `other`. */
    val reason: String,
    /** The language the reply was shown in: `en` or `sw`. */
    val shownLanguage: String,
    val note: String?,
    val reportedAt: Long,
    /** When the server accepted it; null while it waits to be sent. */
    val sentAt: Long? = null,
)

@Dao
interface AiReportDao {
    /** IGNORE: one report per reply; a second is not stored. Answers -1 when ignored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(report: AiReplyReportEntity): Long

    /** The hashes of [sessionId]'s replies reported from this phone, sent or waiting. */
    @Query("SELECT replySha256 FROM ai_reply_reports WHERE sessionId = :sessionId")
    fun reportedIn(sessionId: String): Flow<List<String>>

    /** This phone's report on the reply of [sessionId] with text hash [replySha256], or null. */
    @Query("SELECT * FROM ai_reply_reports WHERE sessionId = :sessionId AND replySha256 = :replySha256")
    suspend fun findFor(sessionId: String, replySha256: String): AiReplyReportEntity?

    @Query("SELECT * FROM ai_reply_reports WHERE sentAt IS NULL ORDER BY reportedAt")
    suspend fun unsent(): List<AiReplyReportEntity>

    @Query("UPDATE ai_reply_reports SET sentAt = :sentAt WHERE id = :id")
    suspend fun markSent(id: String, sentAt: Long)

    @Query("DELETE FROM ai_reply_reports WHERE id = :id")
    suspend fun delete(id: String)
}
