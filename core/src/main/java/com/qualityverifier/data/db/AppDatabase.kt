package com.qualityverifier.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SessionEntity::class,
        MessageEntity::class,
        AttachmentEntity::class,
        PendingRemoteDeleteEntity::class,
        PendingTesterFeedbackEntity::class,
        DismissedSessionEntity::class,
        PieceEntity::class,
        WorkerEntity::class,
        SessionWorkerEntity::class,
        PendingSessionWorkersEntity::class,
        StudioEntity::class,
        StudioDayEntity::class,
        ReviewHelpfulEntity::class,
        AiReplyReportEntity::class,
    ],
    version = 20,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao

    /** Reports of a problem with a reply Claude wrote (v0.7.4, row 102). */
    abstract fun aiReportDao(): AiReportDao

    companion object {
        /**
         * Adds `sessions.verdictLevelId`, which the reports list reads to badge an
         * assessment without re-parsing its conversation.
         *
         * Written out rather than falling back to a destructive migration: assessments
         * are the one thing in this app the user cannot recreate, since the furniture
         * is back in a shop somewhere.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN verdictLevelId TEXT")
            }
        }

        /**
         * Adds `sessions.verdictLanguage`. The reports list badges a verdict in the
         * language it was written in, which is the language of the conversation rather
         * than of the handset.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN verdictLanguage TEXT")
            }
        }

        /**
         * Adds `sessions.previousSessionId` and `sessions.intakeAnswers`, which together
         * let one assessment lead into the next: the answers carry forward so the second
         * piece asks only for its price, and the link back makes the two comparable.
         *
         * Both are null for every row that already exists, which is the right answer —
         * an assessment recorded before this was a single piece on its own.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN previousSessionId TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN intakeAnswers TEXT")
            }
        }

        /**
         * Adds `pending_remote_deletes`.
         *
         * A deletion has to survive being made offline: the local row is gone
         * immediately, so the only record that the server still needs telling is this
         * table. Losing it would mean the server keeping a copy the customer believes was
         * deleted seven days later.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pending_remote_deletes (" +
                        "sessionId TEXT NOT NULL PRIMARY KEY, requestedAt INTEGER NOT NULL)"
                )
            }
        }

        /**
         * Adds `pending_tester_feedback`.
         *
         * An evaluator's review is written here before it is sent, so finishing an
         * assessment out of signal does not lose the measurement the walkthrough existed
         * to produce.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pending_tester_feedback (" +
                        "sessionId TEXT NOT NULL PRIMARY KEY, " +
                        "mistakes TEXT NOT NULL, " +
                        "mistakesDetail TEXT, " +
                        "adviceStars INTEGER NOT NULL, " +
                        "itemQuality INTEGER NOT NULL, " +
                        "extraFeedback TEXT, " +
                        "recordedAt INTEGER NOT NULL)"
                )
            }
        }

        /**
         * Adds `dismissed_sessions`.
         *
         * Deleting a report now offers to keep the server's copy. The phone has to remember
         * which ones it dropped, or the next sync downloads them again and the delete looks
         * like it failed.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS dismissed_sessions (" +
                        "sessionId TEXT NOT NULL PRIMARY KEY, " +
                        "dismissedAt INTEGER NOT NULL)"
                )
            }
        }

        /**
         * Adds `sessions.verdictUnverifiedCount`.
         *
         * The reports badge says "No faults found" rather than "Sound" when the verdict
         * left anything unchecked, and this is the bit it reads. Null on every existing
         * row, which the badge treats as nothing unchecked — so old rows keep the wording
         * they already had rather than gaining a caveat nobody derived.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN verdictUnverifiedCount INTEGER")
            }
        }

        /**
         * Adds the four `sessions` location columns.
         *
         * Null on every existing row, which is the honest answer: those assessments were
         * made before anybody was asked whether to record where they happened.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN latitude REAL")
                db.execSQL("ALTER TABLE sessions ADD COLUMN longitude REAL")
                db.execSQL("ALTER TABLE sessions ADD COLUMN locationAccuracyM REAL")
                db.execSQL("ALTER TABLE sessions ADD COLUMN locationAt INTEGER")
            }
        }

        /**
         * Adds `sessions.pieceId`, for Fundi Bora's re-assessments, and
         * `messages.composed`, which marks turns the app wrote on the maker's behalf.
         *
         * Both are additive and defaulted, so every existing row reads as it did: no
         * piece, and typed by a person. The default on `composed` has to be spelled here
         * and in the entity's ColumnInfo alike, or Room's schema check fails at startup.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN pieceId TEXT")
                db.execSQL(
                    "ALTER TABLE messages ADD COLUMN composed INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        /**
         * Adds `pieces`, which holds what the maker calls each piece.
         *
         * A new table rather than a column on `sessions`: one name per piece, across
         * every assessment of it. Empty for every existing piece, which reads as it
         * did: the card shows the item type until the maker names it.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pieces (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "label TEXT, " +
                        "labelUpdatedAt INTEGER, " +
                        "labelSyncedAt INTEGER)"
                )
            }
        }

        /**
         * Adds the roster: `workers`, `session_workers`, and the pending record for a
         * worker set the server has not heard about. All empty on an existing phone,
         * which reads as it did: nobody named on anything until the manager says so.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS workers (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT, " +
                        "archivedAt INTEGER, " +
                        "updatedAt INTEGER NOT NULL, " +
                        "syncedAt INTEGER)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS session_workers (" +
                        "id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, " +
                        "sessionId TEXT NOT NULL, " +
                        "workerId TEXT, " +
                        "part TEXT)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_session_workers_sessionId " +
                        "ON session_workers (sessionId)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pending_session_workers (" +
                        "sessionId TEXT NOT NULL PRIMARY KEY, requestedAt INTEGER NOT NULL)"
                )
            }
        }

        /**
         * Adds Fundi Bora's M-Pesa tables: the transactions read from messages received
         * after the fundi agreed, and the daily count of messages the parser could not
         * read. Both empty on an existing phone, which reads as it did: nothing is read
         * until the fundi says yes. Kagua's database gains the same two empty tables, since
         * the two apps share this class, and never writes to them.
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `mpesa_transactions` (" +
                        "`code` TEXT NOT NULL, `direction` TEXT NOT NULL, `type` TEXT NOT NULL, " +
                        "`amountKes` REAL NOT NULL, `feeKes` REAL, `balanceAfterKes` REAL, " +
                        "`occurredAt` INTEGER NOT NULL, `counterpartyName` TEXT, `counterpartyPhone` TEXT, " +
                        "`parserVersion` INTEGER NOT NULL, `storedAt` INTEGER NOT NULL, `uploadedAt` INTEGER, " +
                        "`category` TEXT, `pieceId` TEXT, `comment` TEXT, `annotatedAt` INTEGER, " +
                        "`annotationSyncedAt` INTEGER, PRIMARY KEY(`code`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mpesa_transactions_occurredAt` " +
                        "ON `mpesa_transactions` (`occurredAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mpesa_transactions_pieceId` " +
                        "ON `mpesa_transactions` (`pieceId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `mpesa_unread_days` (" +
                        "`day` TEXT NOT NULL, `unread` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "`syncedAt` INTEGER, PRIMARY KEY(`day`))"
                )
            }
        }

        /**
         * Adds `workers.phone` and `workers.employment` (server V30): a roster entry's
         * number, and whether the person is an employee or temporary.
         *
         * Null and 'employee' on every existing row, which reads as it did: a worker added
         * before this had no number and was the only kind the roster knew. The default on
         * `employment` has to be spelled here and in the entity's ColumnInfo alike, or
         * Room's schema check fails at startup.
         */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workers ADD COLUMN phone TEXT")
                db.execSQL(
                    "ALTER TABLE workers ADD COLUMN employment TEXT NOT NULL DEFAULT 'employee'"
                )
            }
        }

        /**
         * Adds `worker_studios`, the studios this account says it works at, and
         * `workers.linked` (server V31): the server's two-sided match, kept so the mark
         * shows offline. Empty and false on an existing phone, which reads as it did:
         * nothing is linked until the server says so. Kagua's database gains the same
         * empty table, since the two apps share this class, and never writes to it.
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workers ADD COLUMN linked INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `worker_studios` (" +
                        "`id` TEXT NOT NULL, `name` TEXT, `phone` TEXT, `archivedAt` INTEGER, " +
                        "`updatedAt` INTEGER NOT NULL, `syncedAt` INTEGER, " +
                        "`linked` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
                )
            }
        }

        /**
         * Fundi Bora v0.6.0 (server V34): each piece's studio label, whether its one
         * correction is used, a label change waiting to be sent, and whether the piece is
         * this account's own; each session's final flag; and the day's answer to "Which
         * studio are you at today?". Every existing piece reads as never asked and as its
         * own, and every session as not final, which is what they were.
         */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pieces ADD COLUMN studioId TEXT")
                db.execSQL("ALTER TABLE pieces ADD COLUMN studioChosen INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE pieces ADD COLUMN studioCorrected INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE pieces ADD COLUMN studioPendingAt INTEGER")
                db.execSQL("ALTER TABLE pieces ADD COLUMN mine INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE sessions ADD COLUMN isFinal INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `studio_days` (" +
                        "`day` TEXT NOT NULL, `studioId` TEXT, `answeredAt` INTEGER NOT NULL, " +
                        "`syncedAt` INTEGER, PRIMARY KEY(`day`))"
                )
            }
        }

        /**
         * Fundi Bora v0.6.0: a tester's "Was this review helpful?" answers (server V36), and
         * each synced photo's number in its conversation as the server counts it, so a
         * defect's photo is found even when the sync could not download an earlier one.
         * Existing photos have no number and are counted in order, as before.
         */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE attachments ADD COLUMN photoNumber INTEGER")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `review_helpful` (" +
                        "`sessionId` TEXT NOT NULL, `helpful` INTEGER NOT NULL, " +
                        "`answeredAt` INTEGER NOT NULL, `syncedAt` INTEGER, PRIMARY KEY(`sessionId`))"
                )
            }
        }

        /**
         * Drops Fundi Bora's two M-Pesa tables (v0.7.1, row 17): the app no longer reads SMS
         * messages, and nothing on the phone reads or sends the tables any more.
         *
         * The reading has been off since v0.6.0, and every sync since then pushed whatever
         * the tables still owed while sending was on, so a phone that synced once on v0.6.0
         * or later has sent its rows. Rows a fundi agreed to have read but not sent were
         * only ever on the phone, by their choice, and go with the tables. What the server
         * holds (V29) stays, for research and for older APKs. Kagua's copies of the tables
         * were always empty.
         */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `mpesa_transactions`")
                db.execSQL("DROP TABLE IF EXISTS `mpesa_unread_days`")
            }
        }

        /**
         * Fundi Bora v0.7.1 (server V44, row 55): each piece's stage as the maker last set it on
         * the server, and when (the server's clock and, for the Status row, the phone's). Null
         * on every existing piece, which reads as never answered:
         * the Status row then shows what the latest assessment implies.
         */
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pieces ADD COLUMN stage TEXT")
                db.execSQL("ALTER TABLE pieces ADD COLUMN stageSetAt INTEGER")
                db.execSQL("ALTER TABLE pieces ADD COLUMN stageSeenAt INTEGER")
            }
        }

        /**
         * Kagua and Fundi Bora v0.7.4 (server V48, row 102): the reports of a problem with a reply
         * Claude wrote, kept until the server accepts them, and the unique index that holds one
         * per reply, by session and text hash. Empty on an existing phone, which reads as it did:
         * nothing reported. Written as Room exports them (schema 20), so a migrated table and a
         * fresh one are the same.
         */
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ai_reply_reports` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL, " +
                        "`messageId` TEXT NOT NULL, `replySha256` TEXT NOT NULL, `reason` TEXT NOT NULL, " +
                        "`shownLanguage` TEXT NOT NULL, `note` TEXT, `reportedAt` INTEGER NOT NULL, `sentAt` INTEGER, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_ai_reply_reports_sessionId_replySha256` " +
                        "ON `ai_reply_reports` (`sessionId`, `replySha256`)"
                )
            }
        }

        val MIGRATIONS = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
            MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
            MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16,
            MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20,
        )
    }
}
