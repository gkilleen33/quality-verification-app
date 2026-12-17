package com.qualityverifier.server.admin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.time.Duration
import com.qualityverifier.domain.Audience
import com.qualityverifier.domain.QualityRecord
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** An admin as the login flow needs them. */
data class AdminCredentials(
    val id: String,
    val email: String,
    val name: String,
    val passwordHash: String,
    val totpSecret: String?,
    val totpConfirmed: Boolean,
    val lockedUntil: Instant?,
    val disabled: Boolean,
)

data class AdminRow(
    val id: String,
    val email: String,
    val name: String,
    val createdAt: Instant,
    val createdByEmail: String?,
    val lastSignInAt: Instant?,
    val disabled: Boolean,
    val twoFactorReady: Boolean,
)

data class InviteRow(
    val code: String,
    val label: String?,
    val createdAt: Instant,
    val revokedAt: Instant?,
    val timesUsed: Int,
    /** Whoever redeems this becomes one of our evaluators rather than a customer. */
    val grantsTester: Boolean,
    /**
     * Which app the account will be for. Independent of [grantsTester]: one of our own
     * evaluators can be testing either half.
     */
    val audience: Audience,
    /**
     * Whoever redeems this registers Kagua on a shop's tablet (V39, row 12). Kagua codes only;
     * the route and V39's CHECK both refuse it on a Fundi Bora code.
     */
    val grantsShopMode: Boolean = false,
)

data class UserRow(
    val id: String,
    /**
     * Null once the account has been deleted.
     *
     * `anonymise_user` sets it to NULL rather than to a placeholder, because the unique
     * index on phone is partial and nulls do not collide — so every closed account has
     * one. Declared non-null, this would have thrown in the constructor the first time
     * an account was closed and taken the whole page down. Latent rather than hit: the
     * page was already failing earlier, in qualityRecords, for a different reason.
     */
    val phone: String?,
    val name: String?,
    val accountType: String?,
    val businessName: String?,
    val createdAt: Instant,
    val assessments: Int,
    val deleted: Boolean,
    val isTester: Boolean,
    /**
     * Which app this account is for, fixed at registration by its invite code (`V16`).
     *
     * On the row rather than derived, because separating the two apps is the first thing
     * any analysis has to do: a fundi assessing their own bench all morning and a buyer
     * checking one table are different populations, and a mean over both is a number
     * about nothing.
     */
    val audience: Audience = Audience.BUYER,
    /** A Kagua account on a shop's tablet (V39, row 12), fixed by its invite code. */
    val shopMode: Boolean = false,
    /**
     * For a Kagua shop opened with Fundi Bora details (V43, row 53): the Fundi Bora account it
     * belongs to, and that account's number, which the shop account does not have itself.
     */
    val shopOfUserId: String? = null,
    val shopOfPhone: String? = null,
)

/**
 * One account as the portal's two Delete pages need it (rows 73 and 89): the row the Users
 * list shows, plus what a deletion would take with it.
 */
data class AccountForDeletion(
    val user: UserRow,
    /**
     * A Fundi Bora account's Kagua shop account (V43, row 53) that is not anonymised yet.
     * anonymise_user deletes it with the account, so the page has to say so first.
     */
    val hasLiveShop: Boolean,
    /**
     * ExpenseLog's payments and daily counts the server holds for the account (V33). Read
     * for every account, and always zero for a Kagua one: ExpenseLog signs in with Fundi
     * Bora accounts only.
     */
    val expenseLogPayments: Int,
    val expenseLogDailyCounts: Int,
)

/** What [AdminStore.deleteAccount] did. */
data class AccountDeleted(
    /** anonymise_user's own answer: false when the account was already anonymised. */
    val anonymised: Boolean,
    /** A linked Kagua shop account not yet anonymised went with it (V43). */
    val linkedShopDeleted: Boolean,
)

data class AuditRow(
    val adminEmail: String,
    val action: String,
    val target: String?,
    val detail: String?,
    val ip: String?,
    val createdAt: Instant,
)


data class AdminSessionRow(
    val id: String,
    val itemTypeId: String,
    val userPhone: String?,
    val userName: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
    val messageCount: Int,
    val verdictLevelId: String?,
    val photoCount: Int,
    val clientDeleted: Boolean,
    /** The account is one of our evaluators, so this is a staff run and not a pilot record. */
    val byTester: Boolean = false,
    /** A critique of this assessment exists. */
    val hasTesterFeedback: Boolean = false,
    /**
     * Which app this assessment was conducted in (`V14`).
     *
     * The session's own, not the account's. They cannot differ today — an account keeps
     * one audience for life — but the assessment is the research record, and a record
     * that has to join to a profile to say what it was is a worse record.
     */
    val audience: Audience = Audience.BUYER,
    /**
     * Where the assessment was made, when the customer had recording on and a fix
     * arrived. Null is the common case and means "not captured" — never "no shop".
     */
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationAccuracyM: Double? = null,
)

data class AdminMessageRow(
    val role: String,
    val text: String,
    val createdAt: Instant,
    val photoHashes: List<String>,
)

/** A browser an admin asked to be remembered. The token itself is never stored. */
data class TrustedDevice(
    val id: String,
    val adminId: String,
    val label: String?,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
    val expiresAt: Instant,
)

/** One page of results plus whether there is another. */
data class Page<T>(val items: List<T>, val hasMore: Boolean)

/**
 * One report of a problem with a reply Claude wrote (V48, row 102), as the portal's "AI reply
 * reports" page lists it. [note] is free text a person typed; the page escapes it as it does
 * every user's text. [accountDeleted] when the account was deleted since the report (or its
 * row is gone), and then the page says "deleted" in place of the account's id.
 */
data class AiReportRow(
    val id: String,
    val createdAt: Instant,
    val audience: Audience,
    val reason: String,
    val shownLanguage: String,
    val note: String?,
    val userId: String?,
    val accountDeleted: Boolean,
    val sessionId: String,
    val messageId: String,
)

/**
 * Everything the portal reads and writes.
 *
 * An interface for the same reason AuthStore and ChatStore are: the decisions worth testing
 * are in the routes, and a portal whose security rules can only be exercised against a live
 * database is a portal whose security rules are not exercised.
 *
 * Separate from those two rather than bolted onto them: they serve the phone, and the
 * queries here are wider than anything a customer is ever allowed to run. Keeping them
 * apart means a mistake in a portal query cannot widen a customer endpoint.
 *
 * Every read is paginated with an explicit limit. Not for performance — for the box. A
 * portal query that streamed every session on a 3.7 GB instance shared with Postgres would
 * take the phone API down with it.
 */
interface AdminStore {
    suspend fun overview(): Overview
    suspend fun credentialsFor(email: String): AdminCredentials?
    /** Returns the new id and its TOTP secret, or null when the email is taken. */
    suspend fun createAdmin(email: String, name: String, passwordHash: String, createdBy: String?): Pair<String, String>?
    suspend fun confirmTotp(adminId: String)
    suspend fun recordSignIn(adminId: String)
    suspend fun recordFailure(adminId: String, lockFor: Duration, threshold: Int): Int
    suspend fun setPasswordHash(adminId: String, hash: String)

    /**
     * Replaces the TOTP secret and forces re-enrolment. For a lost authenticator.
     *
     * Deliberately not a "clear the secret" call: an account with no secret cannot sign in
     * at all, and the route that handles that case treats it as a fault. A fresh secret
     * with [confirmTotp] not yet called is the state the enrolment page already knows how
     * to drive.
     *
     * Returns the new secret so it can be shown once, and to whoever performed the reset
     * rather than to the account being reset — they are the ones who can hand it over in
     * person.
     */
    suspend fun resetTotp(adminId: String): String?

    /** Remembers a browser. [tokenHash] is SHA-256 of the cookie value. */
    suspend fun trustDevice(adminId: String, tokenHash: String, label: String?, expiresAt: Instant)

    /** The live, unexpired device for this hash, if any. */
    suspend fun trustedDevice(tokenHash: String): TrustedDevice?

    suspend fun touchTrustedDevice(id: String)

    suspend fun trustedDevices(adminId: String): List<TrustedDevice>

    /**
     * Forgets every remembered browser for this admin. Returns how many.
     *
     * Called on a password change and on a 2FA reset, not only from the button. A reset
     * that left a remembered browser in place would let the person who lost their
     * authenticator carry on signing in without ever enrolling the new secret — which
     * would make the reset look like it worked while leaving the account with no second
     * factor at all.
     */
    suspend fun revokeTrustedDevices(adminId: String): Int
    suspend fun setDisabled(adminId: String, disabled: Boolean)
    suspend fun admins(): List<AdminRow>
    /** How many admins can still sign in. Used to refuse disabling the last one. */
    suspend fun activeAdminCount(): Int
    suspend fun invites(): List<InviteRow>
    suspend fun createInvite(
        code: String,
        label: String?,
        grantsTester: Boolean,
        /**
         * Which app the account will be for. The only way a Fundi Bora account comes into
         * existence, because nothing else sets it: the register endpoint reads it off the
         * code and no client may name its own.
         */
        audience: Audience,
        /**
         * A shop-tablet code (V39, row 12): the only way a Kagua account comes to be in shop
         * mode. Kagua only; the caller refuses it with [Audience.FUNDI].
         */
        grantsShopMode: Boolean,
    ): Boolean

    /**
     * Marks an account as one of our evaluators, or stops it being one.
     *
     * Editable after the fact because somebody hired later should not need a new account,
     * and because a code handed out with the wrong box ticked would otherwise be
     * unfixable. Returns false when there is no such live account.
     */
    suspend fun setTester(userId: String, isTester: Boolean): Boolean

    /**
     * One account for a Delete page (rows 73 and 89), deleted or not. Null when no account
     * has this id.
     */
    suspend fun account(userId: String): AccountForDeletion?

    /**
     * Deletes an account from the portal (row 73), by the same database function the app's
     * own "Delete my account" runs.
     *
     * Not AuthStore.markAccountDeleted, which serves the phone and discards the function's
     * answer: the portal needs it to say "already deleted" and to write it in the audit line.
     * Deletion itself stays in anonymise_user, so which columns count as identifying is still
     * decided in one place, in a migration.
     */
    suspend fun deleteAccount(userId: String): AccountDeleted
    suspend fun revokeInvite(code: String): Boolean
    suspend fun users(
        limit: Int,
        offset: Int,
        search: String?,
        /** One app, or null for both. */
        audience: Audience? = null,
    ): Page<UserRow>
    suspend fun sessions(
        limit: Int,
        offset: Int,
        userId: String?,
        itemTypeId: String?,
        /** True to show only evaluators' assessments, which is how staff runs are excluded. */
        testersOnly: Boolean = false,
        /**
         * One app, or null for both.
         *
         * Separating them is the first thing any analysis has to do: a fundi working
         * through a morning's output and a buyer checking one table are different
         * populations, and a figure averaged over both describes neither.
         */
        audience: Audience? = null,
    ): Page<AdminSessionRow>
    /**
     * The pieces behind each account's two quality rates, oldest first.
     *
     * One call for a whole page of users rather than one per row: the portal shows both
     * rates in the users table, and a query per row is the kind of thing that is fine for
     * three people and embarrassing at thirty.
     *
     * Accounts with no evaluated pieces are simply absent from the map, which the caller
     * renders as "nothing assessed yet" rather than as a zero.
     */
    suspend fun qualityRecords(userIds: List<String>): Map<String, List<QualityRecord.Piece>>

    suspend fun sessionHeader(sessionId: String): AdminSessionRow?
    suspend fun conversation(sessionId: String): List<AdminMessageRow>
    suspend fun blobExists(sha: String): Boolean
    suspend fun audit(
        adminId: String?,
        adminEmail: String,
        action: String,
        target: String? = null,
        detail: String? = null,
        ip: String? = null,
    )
    suspend fun auditTrail(limit: Int, offset: Int): Page<AuditRow>

    /** AI reply reports (V48, row 102), newest first. */
    suspend fun aiReports(limit: Int, offset: Int): Page<AiReportRow>
}

class PostgresAdminStore(private val dataSource: DataSource) : AdminStore {

    private suspend fun <T> query(block: (Connection) -> T): T = withContext(Dispatchers.IO) {
        dataSource.connection.use(block)
    }

    /**
     * [query] in one transaction, as PostgresAuthStore's. Only [deleteAccount] needs it: its
     * count of the shop accounts anonymise_user deleted reads now(), which is the same value
     * only inside the call's own transaction.
     */
    private suspend fun <T> tx(block: (Connection) -> T): T = withContext(Dispatchers.IO) {
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            try {
                val result = block(connection)
                connection.commit()
                result
            } catch (e: Throwable) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }
    }


    /**
     * The five numbers on the front page, in one round trip.
     *
     * A single query rather than five: they are all counts of small tables, and five
     * connections from the pool for one page view is five the phone API cannot have.
     */
    override suspend fun overview(): Overview = query { connection ->
        val counts = connection.prepareStatement(
            """
            select
              (select count(*)::int from users where deleted_at is null),
              (select count(*)::int from sessions),
              (select count(*)::int from sessions
                where (created_at at time zone 'Africa/Nairobi')::date
                    = (now() at time zone 'Africa/Nairobi')::date),
              (select count(distinct sha256)::int from attachments),
              (select count(*)::int from invite_codes i
                where i.revoked_at is null
                  and not exists (select 1 from users u where u.invite_code = i.code)),
              $AI_REPORTS_LAST_WEEK
            """.trimIndent()
        ).use { statement ->
            statement.executeQuery().use { rows ->
                rows.next()
                listOf(rows.getInt(1), rows.getInt(2), rows.getInt(3), rows.getInt(4), rows.getInt(5), rows.getInt(6))
            }
        }
        Overview(
            users = counts[0],
            sessions = counts[1],
            sessionsToday = counts[2],
            photos = counts[3],
            unusedInvites = counts[4],
            recentAudit = emptyList(),
            aiReportsLastWeek = counts[5],
        )
    }

    // ------------------------------------------------------------------ accounts

    override suspend fun credentialsFor(email: String): AdminCredentials? = query { connection ->
        connection.prepareStatement(
            """
            select id::text, email, name, password_hash, totp_secret,
                   (totp_confirmed_at is not null), locked_until, (disabled_at is not null)
            from admins where lower(email) = lower(?)
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, email)
            statement.executeQuery().use { rows ->
                if (!rows.next()) null else AdminCredentials(
                    id = rows.getString(1),
                    email = rows.getString(2),
                    name = rows.getString(3),
                    passwordHash = rows.getString(4),
                    totpSecret = rows.getString(5),
                    totpConfirmed = rows.getBoolean(6),
                    lockedUntil = rows.getTimestamp(7)?.toInstant(),
                    disabled = rows.getBoolean(8),
                )
            }
        }
    }

    /**
     * Creates an admin. Returns null when the email is taken.
     *
     * The TOTP secret is generated here and stored unconfirmed: the account cannot sign in
     * until whoever holds it has scanned the code and proved they can produce one.
     */
    override suspend fun createAdmin(
        email: String,
        name: String,
        passwordHash: String,
        createdBy: String?,
    ): Pair<String, String>? = query { connection ->
        val id = UUID.randomUUID().toString()
        val secret = Totp.newSecret()
        val inserted = connection.prepareStatement(
            """
            insert into admins (id, email, name, password_hash, totp_secret, created_by)
            values (?::uuid, ?, ?, ?, ?, ?::uuid)
            on conflict do nothing
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, id)
            statement.setString(2, email)
            statement.setString(3, name)
            statement.setString(4, passwordHash)
            statement.setString(5, secret)
            if (createdBy == null) statement.setNull(6, java.sql.Types.OTHER)
            else statement.setString(6, createdBy)
            statement.executeUpdate()
        }
        if (inserted == 0) null else id to secret
    }

    /** Marks the second factor proved, which is what makes the account usable. */
    override suspend fun confirmTotp(adminId: String) = query { connection ->
        connection.prepareStatement(
            "update admins set totp_confirmed_at = now() where id = ?::uuid"
        ).use { statement ->
            statement.setString(1, adminId)
            statement.executeUpdate()
        }
        Unit
    }

    override suspend fun recordSignIn(adminId: String) = query { connection ->
        connection.prepareStatement(
            """
            update admins set last_sign_in_at = now(), failed_sign_ins = 0, locked_until = null
            where id = ?::uuid
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, adminId)
            statement.executeUpdate()
        }
        Unit
    }

    /**
     * Counts a failure and locks at the threshold, in one statement.
     *
     * Same shape as the customer path, and for the same reason: two concurrent attempts
     * must not both read "4 failures" and both decide not to lock.
     */
    override suspend fun recordFailure(adminId: String, lockFor: Duration, threshold: Int): Int =
        query { connection ->
            connection.prepareStatement(
                """
                update admins
                set failed_sign_ins = failed_sign_ins + 1,
                    locked_until = case when failed_sign_ins + 1 >= ?
                                        then now() + (? || ' seconds')::interval
                                        else locked_until end
                where id = ?::uuid
                returning failed_sign_ins
                """.trimIndent()
            ).use { statement ->
                statement.setInt(1, threshold)
                statement.setString(2, lockFor.seconds.toString())
                statement.setString(3, adminId)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getInt(1) else 0 }
            }
        }

    override suspend fun resetTotp(adminId: String): String? = query { connection ->
        val secret = Totp.newSecret()
        val updated = connection.prepareStatement(
            """
            update admins
               set totp_secret = ?, totp_confirmed_at = null,
                   failed_sign_ins = 0, locked_until = null
             where id = ?::uuid and disabled_at is null
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, secret)
            statement.setString(2, adminId)
            statement.executeUpdate()
        }
        // Clearing the lockout too: somebody who has just lost their authenticator has
        // usually tried a few stale codes on the way to asking for help.
        if (updated == 1) secret else null
    }

    override suspend fun trustDevice(
        adminId: String,
        tokenHash: String,
        label: String?,
        expiresAt: Instant,
    ) = query { connection ->
        connection.prepareStatement(
            """
            insert into admin_trusted_devices (id, admin_id, token_hash, label, expires_at)
            values (gen_random_uuid(), ?::uuid, ?, ?, ?)
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, adminId)
            statement.setString(2, tokenHash)
            statement.setString(3, label)
            statement.setTimestamp(4, java.sql.Timestamp.from(expiresAt))
            statement.executeUpdate()
        }
        Unit
    }

    override suspend fun trustedDevice(tokenHash: String): TrustedDevice? = query { connection ->
        connection.prepareStatement(
            """
            select id::text, admin_id::text, label, created_at, last_used_at, expires_at
              from admin_trusted_devices
             where token_hash = ? and expires_at > now()
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, tokenHash)
            statement.executeQuery().use { rows ->
                if (rows.next()) rows.toTrustedDevice() else null
            }
        }
    }

    override suspend fun touchTrustedDevice(id: String) = query { connection ->
        connection.prepareStatement(
            "update admin_trusted_devices set last_used_at = now() where id = ?::uuid"
        ).use { statement ->
            statement.setString(1, id)
            statement.executeUpdate()
        }
        Unit
    }

    override suspend fun trustedDevices(adminId: String): List<TrustedDevice> = query { connection ->
        connection.prepareStatement(
            """
            select id::text, admin_id::text, label, created_at, last_used_at, expires_at
              from admin_trusted_devices
             where admin_id = ?::uuid and expires_at > now()
             order by created_at desc
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, adminId)
            statement.executeQuery().use { rows ->
                val out = mutableListOf<TrustedDevice>()
                while (rows.next()) out += rows.toTrustedDevice()
                out
            }
        }
    }

    override suspend fun revokeTrustedDevices(adminId: String): Int = query { connection ->
        connection.prepareStatement(
            "delete from admin_trusted_devices where admin_id = ?::uuid"
        ).use { statement ->
            statement.setString(1, adminId)
            statement.executeUpdate()
        }
    }

    private fun java.sql.ResultSet.toTrustedDevice() = TrustedDevice(
        id = getString(1),
        adminId = getString(2),
        label = getString(3),
        createdAt = getTimestamp(4).toInstant(),
        lastUsedAt = getTimestamp(5)?.toInstant(),
        expiresAt = getTimestamp(6).toInstant(),
    )

    override suspend fun setPasswordHash(adminId: String, hash: String) = query { connection ->
        connection.prepareStatement(
            "update admins set password_hash = ? where id = ?::uuid"
        ).use { statement ->
            statement.setString(1, hash)
            statement.setString(2, adminId)
            statement.executeUpdate()
        }
        Unit
    }

    override suspend fun setDisabled(adminId: String, disabled: Boolean) = query { connection ->
        connection.prepareStatement(
            "update admins set disabled_at = ${if (disabled) "now()" else "null"} where id = ?::uuid"
        ).use { statement ->
            statement.setString(1, adminId)
            statement.executeUpdate()
        }
        Unit
    }

    override suspend fun admins(): List<AdminRow> = query { connection ->
        connection.prepareStatement(
            """
            select a.id::text, a.email, a.name, a.created_at, c.email,
                   a.last_sign_in_at, (a.disabled_at is not null),
                   (a.totp_confirmed_at is not null)
            from admins a left join admins c on c.id = a.created_by
            order by a.created_at
            """.trimIndent()
        ).use { statement ->
            statement.executeQuery().use { rows ->
                val out = mutableListOf<AdminRow>()
                while (rows.next()) out += AdminRow(
                    id = rows.getString(1),
                    email = rows.getString(2),
                    name = rows.getString(3),
                    createdAt = rows.getTimestamp(4).toInstant(),
                    createdByEmail = rows.getString(5),
                    lastSignInAt = rows.getTimestamp(6)?.toInstant(),
                    disabled = rows.getBoolean(7),
                    twoFactorReady = rows.getBoolean(8),
                )
                out
            }
        }
    }

    /** How many admins can still sign in. Used to refuse disabling the last one. */
    override suspend fun activeAdminCount(): Int = query { connection ->
        connection.prepareStatement(
            "select count(*)::int from admins where disabled_at is null"
        ).use { statement ->
            statement.executeQuery().use { rows -> if (rows.next()) rows.getInt(1) else 0 }
        }
    }

    // ------------------------------------------------------------------ invites

    override suspend fun invites(): List<InviteRow> = query { connection ->
        connection.prepareStatement(
            """
            select i.code, i.label, i.created_at, i.revoked_at,
                   (select count(*)::int from users u where u.invite_code = i.code),
                   i.grants_tester, i.audience, i.grants_shop_mode
            from invite_codes i
            order by i.created_at desc
            """.trimIndent()
        ).use { statement ->
            statement.executeQuery().use { rows ->
                val out = mutableListOf<InviteRow>()
                while (rows.next()) out += InviteRow(
                    code = rows.getString(1),
                    label = rows.getString(2),
                    createdAt = rows.getTimestamp(3).toInstant(),
                    revokedAt = rows.getTimestamp(4)?.toInstant(),
                    timesUsed = rows.getInt(5),
                    grantsTester = rows.getBoolean(6),
                    audience = Audience.fromId(rows.getString(7).orEmpty()) ?: Audience.BUYER,
                    grantsShopMode = rows.getBoolean(8),
                )
                out
            }
        }
    }

    override suspend fun createInvite(
        code: String,
        label: String?,
        grantsTester: Boolean,
        audience: Audience,
        grantsShopMode: Boolean,
    ): Boolean = query { connection ->
        connection.prepareStatement(
            """
            insert into invite_codes (code, label, grants_tester, audience, grants_shop_mode)
            values (?, ?, ?, ?, ?) on conflict do nothing
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, code)
            statement.setString(2, label)
            statement.setBoolean(3, grantsTester)
            statement.setString(4, audience.id)
            // V39's CHECK refuses it on a Fundi Bora code; the route refuses that first.
            statement.setBoolean(5, grantsShopMode)
            statement.executeUpdate() > 0
        }
    }

    override suspend fun setTester(userId: String, isTester: Boolean): Boolean = query { connection ->
        connection.prepareStatement(
            "update users set is_tester = ? where id = ?::uuid and deleted_at is null"
        ).use { statement ->
            statement.setBoolean(1, isTester)
            statement.setString(2, userId)
            statement.executeUpdate() > 0
        }
    }

    override suspend fun account(userId: String): AccountForDeletion? = query { connection ->
        // The Users list's columns for one row, plus what deleting it would take with it.
        connection.prepareStatement(
            """
            select u.id::text, u.phone, u.display_name, u.account_type, u.business_name, u.created_at,
                   (select count(*)::int from sessions s where s.user_id = u.id),
                   (u.deleted_at is not null),
                   u.is_tester, u.audience, u.shop_mode,
                   u.shop_of_user_id::text, o.phone,
                   -- The test anonymise_user applies to the shop it deletes with the account (V43).
                   exists (select 1 from users l where l.shop_of_user_id = u.id and l.anonymised_at is null),
                   (select count(*)::int from tracker_transactions t where t.user_id = u.id),
                   (select count(*)::int from tracker_unread_counts c where c.user_id = u.id)
            from users u
            left join users o on o.id = u.shop_of_user_id
            where u.id = ?::uuid
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, userId)
            statement.executeQuery().use { rows ->
                if (!rows.next()) return@use null
                AccountForDeletion(
                    user = UserRow(
                        id = rows.getString(1),
                        phone = rows.getString(2),
                        name = rows.getString(3),
                        accountType = rows.getString(4),
                        businessName = rows.getString(5),
                        createdAt = rows.getTimestamp(6).toInstant(),
                        assessments = rows.getInt(7),
                        deleted = rows.getBoolean(8),
                        isTester = rows.getBoolean(9),
                        audience = Audience.fromId(rows.getString(10).orEmpty()) ?: Audience.BUYER,
                        shopMode = rows.getBoolean(11),
                        shopOfUserId = rows.getString(12),
                        shopOfPhone = rows.getString(13),
                    ),
                    hasLiveShop = rows.getBoolean(14),
                    expenseLogPayments = rows.getInt(15),
                    expenseLogDailyCounts = rows.getInt(16),
                )
            }
        }
    }

    override suspend fun deleteAccount(userId: String): AccountDeleted = tx { connection ->
        // The app's own statement (PostgresAuthStore.markAccountDeleted), with its answer kept.
        // No update or delete here: anonymise_user is the deletion.
        val anonymised = connection.prepareStatement("select anonymise_user(?::uuid)").use { statement ->
            statement.setString(1, userId)
            statement.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
        }
        // The shop accounts this call anonymised, counted after it: anonymise_user stamps
        // anonymised_at with now(), which is this transaction's start time. Counted before the
        // call, a shop that the person's own "Delete my account" anonymised a moment earlier
        // would be reported as deleted here too.
        val shopsDeleted = connection.prepareStatement(
            "select count(*)::int from users where shop_of_user_id = ?::uuid and anonymised_at = now()"
        ).use { statement ->
            statement.setString(1, userId)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getInt(1) else 0 }
        }
        AccountDeleted(anonymised = anonymised, linkedShopDeleted = shopsDeleted > 0)
    }

    override suspend fun revokeInvite(code: String): Boolean = query { connection ->
        connection.prepareStatement(
            "update invite_codes set revoked_at = now() where code = ? and revoked_at is null"
        ).use { statement ->
            statement.setString(1, code)
            statement.executeUpdate() > 0
        }
    }

    // ------------------------------------------------------------------ curated reads

    override suspend fun users(
        limit: Int,
        offset: Int,
        search: String?,
        audience: Audience?,
    ): Page<UserRow> = query { connection ->
        // Parameterised LIKE rather than string building. This is a text box on a page that
        // can read every conversation in the system; it is the last place to hand-roll SQL.
        // A Fundi Bora account's Kagua shop (V43, row 53) has no number of its own: the owner's
        // is read beside it, and searching that number finds the shop too.
        connection.prepareStatement(
            """
            select u.id::text, u.phone, u.display_name, u.account_type, u.business_name, u.created_at,
                   (select count(*)::int from sessions s where s.user_id = u.id),
                   (u.deleted_at is not null),
                   u.is_tester, u.audience, u.shop_mode,
                   u.shop_of_user_id::text, o.phone
            from users u
            left join users o on o.id = u.shop_of_user_id
            where (?::text is null
                   or u.phone ilike '%' || ? || '%'
                   or o.phone ilike '%' || ? || '%'
                   or u.display_name ilike '%' || ? || '%'
                   or u.business_name ilike '%' || ? || '%'
                   -- The account's own id, whole, as the AI reply reports page links it (row 102).
                   or u.id::text = lower(?))
              and (?::text is null or u.audience = ?)
            order by u.created_at desc
            limit ? offset ?
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, search)
            statement.setString(2, search ?: "")
            statement.setString(3, search ?: "")
            statement.setString(4, search ?: "")
            statement.setString(5, search ?: "")
            statement.setString(6, search ?: "")
            statement.setString(7, audience?.id)
            statement.setString(8, audience?.id)
            // One more than asked for, so "is there a next page" needs no count query.
            statement.setInt(9, limit + 1)
            statement.setInt(10, offset)
            statement.executeQuery().use { rows ->
                val out = mutableListOf<UserRow>()
                while (rows.next()) out += UserRow(
                    id = rows.getString(1),
                    phone = rows.getString(2),
                    name = rows.getString(3),
                    accountType = rows.getString(4),
                    businessName = rows.getString(5),
                    createdAt = rows.getTimestamp(6).toInstant(),
                    assessments = rows.getInt(7),
                    deleted = rows.getBoolean(8),
                    isTester = rows.getBoolean(9),
                    audience = Audience.fromId(rows.getString(10).orEmpty()) ?: Audience.BUYER,
                    shopMode = rows.getBoolean(11),
                    shopOfUserId = rows.getString(12),
                    shopOfPhone = rows.getString(13),
                )
                Page(out.take(limit), hasMore = out.size > limit)
            }
        }
    }


    // ------------------------------------------------------------------ assessments

    /**
     * Assessments across every account, newest first.
     *
     * Unscoped by user, which is the whole reason this lives here rather than on ChatStore:
     * that interface serves the phone, and a query without a user_id has no business being
     * one call-site away from a customer endpoint.
     */
    override suspend fun sessions(
        limit: Int,
        offset: Int,
        userId: String?,
        itemTypeId: String?,
        testersOnly: Boolean,
        audience: Audience?,
    ): Page<AdminSessionRow> = query { connection ->
        connection.prepareStatement(
            """
            select s.id::text, s.item_type_id, u.phone, u.display_name,
                   s.created_at, s.updated_at,
                   (select count(*)::int from messages m where m.session_id = s.id),
                   s.verdict_level_id,
                   (select count(*)::int from attachments a
                      join messages m2 on m2.id = a.message_id
                     where m2.session_id = s.id),
                   (s.client_deleted_at is not null),
                   coalesce(u.is_tester, false),
                   -- Whether a critique exists, so the list can say so without a second
                   -- query per row.
                   exists (select 1 from tester_feedback f where f.session_id = s.id),
                   s.audience
            from sessions s left join users u on u.id = s.user_id
            where (?::uuid is null or s.user_id = ?::uuid)
              and (?::text is null or s.item_type_id = ?)
              and (not ? or coalesce(u.is_tester, false))
              and (?::text is null or s.audience = ?)
            order by s.created_at desc
            limit ? offset ?
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, userId)
            statement.setString(2, userId)
            statement.setString(3, itemTypeId)
            statement.setString(4, itemTypeId)
            statement.setBoolean(5, testersOnly)
            statement.setString(6, audience?.id)
            statement.setString(7, audience?.id)
            statement.setInt(8, limit + 1)
            statement.setInt(9, offset)
            statement.executeQuery().use { rows ->
                val out = mutableListOf<AdminSessionRow>()
                while (rows.next()) out += AdminSessionRow(
                    id = rows.getString(1),
                    itemTypeId = rows.getString(2),
                    userPhone = rows.getString(3),
                    userName = rows.getString(4),
                    createdAt = rows.getTimestamp(5).toInstant(),
                    updatedAt = rows.getTimestamp(6).toInstant(),
                    messageCount = rows.getInt(7),
                    verdictLevelId = rows.getString(8),
                    photoCount = rows.getInt(9),
                    clientDeleted = rows.getBoolean(10),
                    byTester = rows.getBoolean(11),
                    hasTesterFeedback = rows.getBoolean(12),
                    audience = Audience.fromId(rows.getString(13).orEmpty()) ?: Audience.BUYER,
                )
                Page(out.take(limit), hasMore = out.size > limit)
            }
        }
    }

    override suspend fun qualityRecords(
        userIds: List<String>,
    ): Map<String, List<QualityRecord.Piece>> {
        if (userIds.isEmpty()) return emptyMap()
        return query { connection ->
            // Each placeholder cast, not just bound. user_id is uuid and JDBC sends a
            // string, and Postgres has no uuid = varchar operator — so the bare "?" this
            // used made the query fail for *any* non-empty list, which is every page view
            // with at least one account on it. Every other uuid comparison in this file
            // already casts; this one was written as a list and missed it.
            val placeholders = userIds.joinToString(",") { "?::uuid" }
            // Ordered by piece then assessment, because both rates depend on sequence:
            // "the first time" is the earliest verdict, and a repair is a later one.
            connection.prepareStatement(
                """
                select p.user_id::text, p.id::text, s.verdict_defect_count
                from pieces p
                join sessions s on s.piece_id = p.id
                where p.user_id in ($placeholders)
                order by p.user_id, p.created_at, s.created_at
                """.trimIndent()
            ).use { statement ->
                userIds.forEachIndexed { index, id -> statement.setString(index + 1, id) }
                statement.executeQuery().use { rows ->
                    // Accumulated in query order, so each user's list is oldest-first and
                    // each piece's counts are in assessment order — which is what
                    // QualityRecord's windowing assumes.
                    val byUser = linkedMapOf<String, MutableList<QualityRecord.Piece>>()
                    var currentPiece: String? = null
                    var counts = mutableListOf<Int?>()

                    fun flush(user: String) {
                        val piece = currentPiece ?: return
                        byUser.getOrPut(user) { mutableListOf() } +=
                            QualityRecord.Piece(piece, counts.toList())
                    }

                    var currentUser: String? = null
                    while (rows.next()) {
                        val user = rows.getString(1)
                        val piece = rows.getString(2)
                        // getInt returns 0 for SQL NULL, and 0 means "a verdict that
                        // found nothing" — the one value that must not be invented.
                        val count = rows.getInt(3).takeUnless { rows.wasNull() }

                        if (piece != currentPiece) {
                            currentUser?.let { flush(it) }
                            currentPiece = piece
                            counts = mutableListOf()
                        }
                        currentUser = user
                        counts += count
                    }
                    currentUser?.let { flush(it) }
                    byUser
                }
            }
        }
    }

    override suspend fun sessionHeader(sessionId: String): AdminSessionRow? = query { connection ->
        connection.prepareStatement(
            """
            select s.id::text, s.item_type_id, u.phone, u.display_name,
                   s.created_at, s.updated_at,
                   (select count(*)::int from messages m where m.session_id = s.id),
                   s.verdict_level_id, 0, (s.client_deleted_at is not null),
                   ST_Y(s.location::geometry), ST_X(s.location::geometry),
                   s.location_accuracy_m,
                   -- Shown beside the number: one number may hold an account in each app (V38).
                   s.audience
            from sessions s left join users u on u.id = s.user_id
            where s.id = ?::uuid
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, sessionId)
            statement.executeQuery().use { rows ->
                if (!rows.next()) null else AdminSessionRow(
                    id = rows.getString(1),
                    itemTypeId = rows.getString(2),
                    userPhone = rows.getString(3),
                    userName = rows.getString(4),
                    createdAt = rows.getTimestamp(5).toInstant(),
                    updatedAt = rows.getTimestamp(6).toInstant(),
                    messageCount = rows.getInt(7),
                    verdictLevelId = rows.getString(8),
                    photoCount = rows.getInt(9),
                    clientDeleted = rows.getBoolean(10),
                    // getDouble returns 0.0 for SQL NULL, and 0,0 is a real place in the
                    // Atlantic. wasNull is the only way to tell them apart.
                    latitude = rows.getDouble(11).takeUnless { rows.wasNull() },
                    longitude = rows.getDouble(12).takeUnless { rows.wasNull() },
                    locationAccuracyM = rows.getDouble(13).takeUnless { rows.wasNull() },
                    audience = Audience.fromId(rows.getString(14).orEmpty()) ?: Audience.BUYER,
                )
            }
        }
    }

    /** Every turn of one conversation, in order, with its photo hashes. */
    override suspend fun conversation(sessionId: String): List<AdminMessageRow> = query { connection ->
        val messages = connection.prepareStatement(
            """
            select id::text, role, text, created_at
            from messages where session_id = ?::uuid order by ordinal
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, sessionId)
            statement.executeQuery().use { rows ->
                val out = mutableListOf<Triple<String, AdminMessageRow, Unit>>()
                while (rows.next()) out += Triple(
                    rows.getString(1),
                    AdminMessageRow(
                        role = rows.getString(2),
                        text = rows.getString(3) ?: "",
                        createdAt = rows.getTimestamp(4).toInstant(),
                        photoHashes = emptyList(),
                    ),
                    Unit,
                )
                out
            }
        }
        if (messages.isEmpty()) return@query emptyList()

        // One query for every attachment in the conversation rather than one per turn.
        // Nine photos across four turns is five round trips either way on a fast local
        // socket, but the shape stops mattering the moment somebody opens a long session.
        val byMessage = connection.prepareStatement(
            """
            select a.message_id::text, a.sha256
            from attachments a join messages m on m.id = a.message_id
            where m.session_id = ?::uuid
            order by a.message_id, a.ordinal, a.id
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, sessionId)
            statement.executeQuery().use { rows ->
                val map = mutableMapOf<String, MutableList<String>>()
                while (rows.next()) {
                    map.getOrPut(rows.getString(1)) { mutableListOf() } += rows.getString(2)
                }
                map
            }
        }
        messages.map { (id, message, _) ->
            message.copy(photoHashes = byMessage[id].orEmpty())
        }
    }

    /** Whether this hash appears anywhere at all. The portal is not scoped to one user. */
    override suspend fun blobExists(sha: String): Boolean = query { connection ->
        connection.prepareStatement(
            "select exists (select 1 from attachments where sha256 = ?)"
        ).use { statement ->
            statement.setString(1, sha)
            statement.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
        }
    }

    // ------------------------------------------------------------------ audit


    /**
     * Writes an audit entry.
     *
     * Takes the email as well as the id so the trail still names who acted after that
     * admin's row is gone.
     */
    override suspend fun audit(
        adminId: String?,
        adminEmail: String,
        action: String,
        target: String?,
        detail: String?,
        ip: String?,
    ) = query { connection ->
        connection.prepareStatement(
            """
            insert into admin_audit (admin_id, admin_email, action, target, detail, ip)
            values (?::uuid, ?, ?, ?, ?, ?)
            """.trimIndent()
        ).use { statement ->
            if (adminId == null) statement.setNull(1, java.sql.Types.OTHER)
            else statement.setString(1, adminId)
            statement.setString(2, adminEmail)
            statement.setString(3, action)
            statement.setString(4, target)
            statement.setString(5, detail)
            statement.setString(6, ip)
            statement.executeUpdate()
        }
        Unit
    }

    override suspend fun auditTrail(limit: Int, offset: Int): Page<AuditRow> = query { connection ->
        connection.prepareStatement(
            """
            select admin_email, action, target, detail, ip, created_at
            from admin_audit order by created_at desc limit ? offset ?
            """.trimIndent()
        ).use { statement ->
            statement.setInt(1, limit + 1)
            statement.setInt(2, offset)
            statement.executeQuery().use { rows ->
                val out = mutableListOf<AuditRow>()
                while (rows.next()) out += AuditRow(
                    adminEmail = rows.getString(1),
                    action = rows.getString(2),
                    target = rows.getString(3),
                    detail = rows.getString(4),
                    ip = rows.getString(5),
                    createdAt = rows.getTimestamp(6).toInstant(),
                )
                Page(out.take(limit), hasMore = out.size > limit)
            }
        }
    }

    // ------------------------------------------------------------------ AI reply reports

    override suspend fun aiReports(limit: Int, offset: Int): Page<AiReportRow> = query { connection ->
        connection.prepareStatement(AI_REPORTS_PAGE).use { statement ->
            // One more than asked for, so "is there a next page" needs no count query.
            statement.setInt(1, limit + 1)
            statement.setInt(2, offset)
            statement.executeQuery().use { rows ->
                val out = mutableListOf<AiReportRow>()
                while (rows.next()) out += AiReportRow(
                    id = rows.getString(1),
                    createdAt = rows.getTimestamp(2).toInstant(),
                    audience = Audience.fromId(rows.getString(3).orEmpty()) ?: Audience.BUYER,
                    reason = rows.getString(4),
                    shownLanguage = rows.getString(5),
                    note = rows.getString(6),
                    userId = rows.getString(7),
                    accountDeleted = rows.getBoolean(8),
                    sessionId = rows.getString(9),
                    messageId = rows.getString(10),
                )
                Page(out.take(limit), hasMore = out.size > limit)
            }
        }
    }

    companion object {
        /**
         * The portal's page of AI reply reports (V48, row 102): newest first; the account
         * counts as deleted once anonymised or gone. Binds: limit, offset.
         */
        const val AI_REPORTS_PAGE = """select r.id::text, r.created_at, r.audience, r.reason, r.shown_language, r.note,
       r.user_id::text, (r.user_id is null or u.deleted_at is not null),
       r.session_id::text, r.message_id::text
  from ai_reply_reports r left join users u on u.id = r.user_id
 order by r.created_at desc, r.id
 limit ? offset ?"""

        /** The portal home's count: reports received in the last seven days (row 102). */
        const val AI_REPORTS_LAST_WEEK =
            "(select count(*)::int from ai_reply_reports where created_at > now() - interval '7 days')"
    }
}
