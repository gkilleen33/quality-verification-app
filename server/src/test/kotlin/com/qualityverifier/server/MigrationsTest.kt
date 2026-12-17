package com.qualityverifier.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The migration files themselves.
 *
 * apply.sh decides what to skip by reading schema_migrations, so a migration that does not
 * insert its own version is never marked applied. V7 and V8 both shipped without one, and
 * nothing caught it: the test suite never looked at these files, and the failure only shows
 * up on the *second* apply, by which point the first has already succeeded and the script
 * exits non-zero for what looks like no reason.
 */
class MigrationsTest {

    private val files: List<File> =
        File("db/migrations").listFiles { f -> f.name.endsWith(".sql") }
            // By version number, not by name. Sorting lexicographically puts V10 before V2,
            // which is what this test did until there were ten migrations. apply.sh uses
            // `sort -V` and has always been right; the test was the thing that was wrong.
            ?.sortedBy { versionOf(it) }
            ?: error("no migrations found; expected server/db/migrations relative to the module")

    private fun versionOf(file: File): Int =
        file.name.substringAfter("V").substringBefore("__").toInt()

    @Test
    fun `there are migrations to check`() {
        // Guards the test itself: a wrong path would otherwise make everything below pass
        // by looking at nothing.
        assertTrue("expected several migrations, found ${files.size}", files.size >= 8)
    }

    @Test
    fun `every migration records its own version`() {
        files.forEach { file ->
            val version = file.name.removeSuffix(".sql")
            val text = file.readText()
            assertTrue(
                "${file.name} never inserts '$version' into schema_migrations, so apply.sh " +
                    "will run it again on the next deploy",
                text.contains("VALUES ('$version')"),
            )
        }
    }

    @Test
    fun `every migration is one transaction`() {
        // Half an applied migration is the worst outcome: the next run skips it if the
        // version row landed, and repeats it if not.
        files.forEach { file ->
            val text = file.readText()
            assertTrue("${file.name} has no BEGIN", text.contains("BEGIN;"))
            assertTrue("${file.name} has no COMMIT", text.contains("COMMIT;"))
            assertTrue(
                "${file.name} records its version outside the transaction",
                text.indexOf("VALUES ('") < text.lastIndexOf("COMMIT;"),
            )
        }
    }

    @Test
    fun `anonymise_user clears every phone column`() {
        // anonymise_user is redefined whole each time it changes, so the latest definition is
        // the one that runs. A column added later that holds a number (V21's
        // phone_as_entered was the first) and is missing from it would survive deletion,
        // which is the one thing V11 promises cannot happen.
        val phoneColumns = files
            // IF NOT EXISTS too: half the migrations since V13 add columns that way.
            .flatMap {
                Regex("""(?i)ADD COLUMN\s+(?:IF NOT EXISTS\s+)?(\w*phone\w*)""")
                    .findAll(it.readText()).toList()
            }
            .map { it.groupValues[1] }
            .toSet()
        assertTrue("expected at least users.phone, found none", "phone" in phoneColumns)

        val latest = files.last { it.readText().contains("FUNCTION anonymise_user") }
        val body = latest.readText().substringAfter("FUNCTION anonymise_user")
        phoneColumns.forEach { column ->
            assertTrue(
                "${latest.name} defines anonymise_user without clearing $column, so a deleted " +
                    "account keeps that number",
                Regex("""\b$column\s*=\s*NULL""").containsMatchIn(body),
            )
        }
    }

    /**
     * Every column that holds something personal and is not a phone number, by name.
     * The phone test above finds its columns by pattern; these have no pattern, so each
     * PR that adds one adds it here, and a later rewrite of anonymise_user that forgets
     * it fails here rather than on a deleted account.
     */
    private val personalColumns = listOf(
        "users" to "display_name",
        "users" to "business_name",
        "users" to "business_location",
        "sessions" to "location",
        // V22: the maker's name for a piece, often the customer's name.
        "pieces" to "label",
        // V23: a worker's nickname.
        "workers" to "name",
        // V30: a worker's number. Found by the phone test above too; named here so the
        // UPDATE on workers is checked as a statement, not only as a column somewhere.
        "workers" to "phone",
        // V31: a studio's name and its owner's number, on the worker's own list. Made with
        // CREATE TABLE, which the phone-column pattern does not see.
        "worker_studios" to "name",
        "worker_studios" to "phone",
        // V25: a photo's GPS point, serial numbers, and owner and artist names.
        "attachments" to "photo_meta",
        // V32: the worker names and the maker's name a report printed.
        "reports" to "printed_names",
        // V35: where each bench photo was taken, which is the fundi's workshop.
        "bench_photos" to "location",
        "bench_photos" to "location_accuracy_m",
        "bench_photos" to "location_at",
        // V37: Claude's detail answers about the fundi's pieces, and the improvement's title.
        "fundi_detail_answers" to "finding_title",
        "fundi_detail_answers" to "answer_text",
        // V41: a reply's translation into the other language (row 29).
        "message_translations" to "translated_text",
        // V48: the note on an AI reply report, free text a person typed (row 102).
        "ai_reply_reports" to "note",
    )

    /**
     * A report's snapshot holds the names it printed beside the verdict text (V32), and is
     * NOT NULL, so it is emptied rather than nulled; the personal-column test above cannot
     * see that, so it is pinned here.
     */
    @Test
    fun `anonymise_user empties the snapshot of the account's reports`() {
        val latest = files.last { it.readText().contains("FUNCTION anonymise_user") }
        val body = latest.readText().substringAfter("FUNCTION anonymise_user")
            .lines().joinToString(" ") { it.substringBefore("--") }
            .replace(Regex("""\s+"""), " ")
        assertTrue(
            "${latest.name} defines anonymise_user without emptying reports.defect_snapshot",
            Regex("""(?i)UPDATE reports SET defect_snapshot = '\{\}'::jsonb, printed_names = NULL WHERE user_id = target;""")
                .containsMatchIn(body),
        )
    }

    @Test
    fun `anonymise_user clears every named personal column`() {
        val latest = files.last { it.readText().contains("FUNCTION anonymise_user") }
        val body = latest.readText().substringAfter("FUNCTION anonymise_user")
            // Comments out, so a WHERE in one cannot end a SET list early.
            .lines().joinToString("\n") { it.substringBefore("--") }
        personalColumns.forEach { (table, column) ->
            // An UPDATE on that table whose SET list, up to its WHERE, nulls the column.
            val statements = Regex("""(?is)UPDATE\s+$table\s+SET\b(.*?)\bWHERE\b""")
                .findAll(body).map { it.groupValues[1] }.toList()
            assertTrue(
                "${latest.name} defines anonymise_user without an UPDATE on $table",
                statements.isNotEmpty(),
            )
            assertTrue(
                "${latest.name} defines anonymise_user without clearing $table.$column",
                statements.any { Regex("""\b$column\s*=\s*NULL""").containsMatchIn(it) },
            )
        }
    }

    /**
     * Tables whose rows anonymise_user deletes whole rather than blanking column by column.
     * Each PR that adds one adds it here.
     */
    private val deletedTables = listOf(
        // V29: a fundi's M-Pesa transactions, with free-text comments, and unread counts.
        "mpesa_transactions",
        "mpesa_unread_counts",
        // V33: the same for PesaLog's.
        "tracker_transactions",
        "tracker_unread_counts",
    )

    @Test
    fun `anonymise_user deletes the account's rows from every table it empties`() {
        val latest = files.last { it.readText().contains("FUNCTION anonymise_user") }
        val body = latest.readText().substringAfter("FUNCTION anonymise_user")
            .lines().joinToString(" ") { it.substringBefore("--") }
            .replace(Regex("""\s+"""), " ")
        deletedTables.forEach { table ->
            assertTrue(
                "${latest.name} defines anonymise_user without deleting the account's rows from $table",
                Regex("""(?i)DELETE FROM $table WHERE user_id = target;""").containsMatchIn(body),
            )
        }
    }

    /**
     * Each redefinition of anonymise_user keeps everything the one before it did.
     *
     * The function is replaced whole every time it changes, so the only way to lose a
     * clause is to retype the body and miss one. Compared as assignments rather than as
     * statements, so a definition may add a column to an existing UPDATE, as V21 added
     * phone_as_entered to the users statement.
     */
    @Test
    fun `anonymise_user keeps every clause of the previous definition`() {
        val definitions = files
            .filter { it.readText().contains("FUNCTION anonymise_user") }
            .map { it.name to clausesOf(it.readText().substringAfter("FUNCTION anonymise_user")) }
        assertTrue("expected V11, V13, V21 and V22 at least", definitions.size >= 4)
        definitions.zipWithNext().forEach { (earlier, later) ->
            val lost = earlier.second - later.second
            assertTrue(
                "${later.first} drops these clauses that ${earlier.first} had: $lost",
                lost.isEmpty(),
            )
        }
    }

    /**
     * A deleted account's tester invite code cannot register a second account (V26, D6).
     *
     * The unique index on users.invite_code is what makes a code single use, and
     * anonymise_user blanks that column. So the function revokes the code, and does it
     * before the UPDATE on users, while users.invite_code still names it. Revoked the other
     * way round, the subquery finds NULL and nothing is revoked, with no error.
     *
     * Read from the migration because the server tests have no database; AuthTest holds
     * register() to refusing a revoked code.
     */
    @Test
    fun `anonymise_user revokes the account's invite code before blanking it`() {
        val latest = files.last { it.readText().contains("FUNCTION anonymise_user") }
        val body = latest.readText().substringAfter("FUNCTION anonymise_user")
            .lines().joinToString(" ") { it.substringBefore("--") }
            .replace(Regex("""\s+"""), " ")

        val revoke = Regex("""(?i)UPDATE invite_codes SET revoked_at = now\(\) WHERE (.*?);""")
            .find(body)
        assertTrue(
            "${latest.name} defines anonymise_user without revoking the account's invite code, " +
                "so the code registers a new account once the account is deleted",
            revoke != null,
        )
        val where = revoke!!.groupValues[1]
        assertTrue(
            "${latest.name} revokes invite codes without picking the target's own: $where",
            Regex("""(?i)\binvite_code FROM users\b.*\bid = target\b""").containsMatchIn(where),
        )
        assertTrue(
            "${latest.name} overwrites the date an admin already revoked the code on",
            Regex("""(?i)\brevoked_at IS NULL\b""").containsMatchIn(where),
        )

        val blank = Regex("""(?i)UPDATE users SET\b""").find(body)
        assertTrue("${latest.name} defines anonymise_user without an UPDATE on users", blank != null)
        assertTrue(
            "${latest.name} revokes the invite code after blanking users.invite_code, so the " +
                "subquery finds nothing to revoke",
            revoke.range.first < blank!!.range.first,
        )
    }

    /** Every (table, column, value, where) of each UPDATE, and every DELETE whole. */
    private fun clausesOf(body: String): Set<String> {
        val text = body.lines().joinToString(" ") { it.substringBefore("--") }
            .replace(Regex("""\s+"""), " ")
        val updates = Regex("""(?i)UPDATE (\w+) SET (.*?) WHERE (.*?);""").findAll(text).flatMap { m ->
            val (table, assignments, where) = m.destructured
            splitAssignments(assignments).map { assignment ->
                val (column, value) = assignment.split("=", limit = 2).map { it.trim() }
                "$table.$column = $value where ${where.trim()}"
            }.asSequence()
        }
        val deletes = Regex("""(?i)DELETE FROM .*?;""").findAll(text).map { it.value.trim() }
        return (updates + deletes).toSet()
    }

    /** Splits a SET list on the commas between assignments, not those inside a call. */
    private fun splitAssignments(list: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        val current = StringBuilder()
        list.forEach { c ->
            when {
                c == '(' -> { depth++; current.append(c) }
                c == ')' -> { depth--; current.append(c) }
                c == ',' && depth == 0 -> { out += current.toString(); current.clear() }
                else -> current.append(c)
            }
        }
        if (current.isNotBlank()) out += current.toString()
        return out
    }

    /**
     * Tables whose rows are a record and must never change, by the migration that makes them.
     * Each PR that adds one adds it here.
     */
    private val appendOnlyTables = listOf(
        // V27: who changed a setting, when, and why.
        "V27__app_settings.sql" to "app_settings_history",
        // V28: each agreement to the terms, and each withdrawal.
        "V28__consents.sql" to "consents",
        // V31: each link's start and end.
        "V31__worker_studios.sql" to "worker_link_events",
        // V33: each deletion a person asked for from PesaLog.
        "V33__tracker.sql" to "tracker_deletions",
        // V34: a piece's first studio label after creation, and its one correction.
        "V34__pieces_studios.sql" to "piece_studio_changes",
    )

    /**
     * The match (V31) is a view, never a stored copy that can go stale, and nothing
     * computes it by trigger: the record of starts and ends is written by a function the
     * store calls in each write's transaction, and anonymise_user calls after clearing the
     * numbers. Read from the file, as the other migration rules are.
     */
    @Test
    fun `the worker match is a view, recorded by a function and not by a trigger`() {
        val text = files.first { it.name == "V31__worker_studios.sql" }.readText()
            .lines().joinToString(" ") { it.substringBefore("--") }.replace(Regex("""\s+"""), " ")
        assertTrue("V31 has no worker_links view", Regex("""(?i)CREATE VIEW worker_links AS""").containsMatchIn(text))
        assertTrue("V31 stores the match", !Regex("""(?i)CREATE TABLE worker_links\b""").containsMatchIn(text))
        val triggers = Regex("""(?i)CREATE TRIGGER \w+ (BEFORE|AFTER) ([\w ]+?) ON (\w+)""").findAll(text)
            .map { it.groupValues[3] to it.groupValues[2].trim() }.toList()
        assertEquals(
            "the only triggers are the append-only guards on the record",
            listOf("worker_link_events" to "UPDATE OR DELETE", "worker_link_events" to "TRUNCATE"),
            triggers,
        )
        val anonymise = text.substringAfter("FUNCTION anonymise_user")
        assertTrue(
            "anonymise_user must record the links that deletion ends",
            Regex("""(?i)PERFORM sync_worker_link_events\(\);""").containsMatchIn(anonymise),
        )
    }

    /**
     * Each append-only table refuses UPDATE and DELETE row by row and TRUNCATE by statement.
     *
     * Row triggers do not fire on TRUNCATE, so a table with only the first is emptied by one
     * statement. Read from the file because the tests have no database; the migration's own
     * self-test proves the triggers fire, in the deploy rehearsal.
     */
    @Test
    fun `append-only tables refuse update, delete and truncate`() {
        appendOnlyTables.forEach { (name, table) ->
            val file = files.firstOrNull { it.name == name } ?: error("no migration $name")
            val text = file.readText().replace(Regex("""\s+"""), " ")
            assertTrue(
                "$name has no trigger refusing UPDATE and DELETE on $table",
                Regex("""(?i)BEFORE UPDATE OR DELETE ON $table FOR EACH ROW EXECUTE FUNCTION refuse_row_change\(\)""")
                    .containsMatchIn(text),
            )
            assertTrue(
                "$name has no trigger refusing TRUNCATE on $table",
                Regex("""(?i)BEFORE TRUNCATE ON $table FOR EACH STATEMENT EXECUTE FUNCTION refuse_row_change\(\)""")
                    .containsMatchIn(text),
            )
        }
    }

    /** A migration's text with comments out and whitespace collapsed. */
    private fun sqlOf(file: File): String =
        file.readText().lines().joinToString(" ") { it.substringBefore("--") }
            .replace(Regex("""\s+"""), " ")

    /**
     * One number holds at most one account per app (row 30, V38): the unique index on users is
     * on (phone, audience), V5's index on phone alone is gone, and the store recognises the
     * new index's name when it turns a unique violation into phone_taken. The local PostgreSQL
     * run and V38's self-test prove the index refuses; this holds the names together.
     */
    @Test
    fun `row 30 -one number holds one Kagua and one Fundi Bora account`() {
        val text = sqlOf(files.first { it.name == "V38__phone_per_audience.sql" })
        assertTrue(
            "V38 does not create the unique index on (phone, audience)",
            Regex("""(?i)CREATE UNIQUE INDEX users_phone_audience_key ON users \(phone, audience\) WHERE phone IS NOT NULL;""")
                .containsMatchIn(text),
        )
        assertTrue("V38 does not drop users_phone_key", Regex("""(?i)DROP INDEX users_phone_key;""").containsMatchIn(text))
        val later = files.filter { versionOf(it) > 38 }
            .filter { Regex("""(?i)INDEX \w+ ON users \(phone""").containsMatchIn(sqlOf(it)) }
        assertTrue("a migration after V38 changes the phone index: ${later.map { it.name }}", later.isEmpty())
        assertEquals(
            "PostgresAuthStore names the index V38 creates first",
            "users_phone_audience_key",
            com.qualityverifier.server.db.PostgresAuthStore.PHONE_INDEXES.first(),
        )
    }

    /**
     * The two-sided match (V31) and the manager of a piece (V34) join users on phone. A number
     * may hold a Kagua account beside its Fundi Bora account (V38), so the newest definition of
     * each view joins Fundi Bora accounts only: every `JOIN users` in it names the audience.
     */
    @Test
    fun `row 30 -the worker match and piece managers join Fundi Bora accounts only`() {
        listOf("worker_links", "piece_managers").forEach { view ->
            val definition = Regex("""(?i)VIEW $view AS (.*?);""")
            val latest = files.last { definition.containsMatchIn(sqlOf(it)) }
            val body = definition.find(sqlOf(latest))!!.groupValues[1]
            val joins = Regex("""(?i)JOIN users (\w+) ON (.*?)(?=\bJOIN\b|\bWHERE\b|\bORDER\b|$)""")
                .findAll(body).toList()
            assertTrue("${latest.name}'s $view joins no users", joins.isNotEmpty())
            joins.forEach { join ->
                val (alias, condition) = join.destructured
                assertTrue(
                    "${latest.name}'s $view joins users $alias without naming its audience: $condition",
                    Regex("""\b$alias\.audience = 'fundi'""").containsMatchIn(condition),
                )
            }
        }
    }

    /**
     * A fundi's Kagua shop (row 53, V43) is deleted with the Fundi Bora account: the newest
     * anonymise_user anonymises every account linked to the one it deletes, and V43's own
     * self-test, run in the deploy rehearsal, proves it on a database.
     */
    @Test
    fun `row 53 - deleting a Fundi Bora account deletes its Kagua shop account`() {
        val latest = files.last { it.readText().contains("FUNCTION anonymise_user") }
        val body = sqlOf(latest).substringAfter("FUNCTION anonymise_user")
        assertTrue(
            "${latest.name} defines anonymise_user without deleting the account's linked shop account",
            Regex("""(?i)PERFORM anonymise_user\(u\.id\) FROM users u WHERE u\.shop_of_user_id = target AND u\.anonymised_at IS NULL;""")
                .containsMatchIn(body),
        )
        val v43 = sqlOf(files.first { it.name == "V43__fundi_shop_sign_in.sql" })
        assertTrue(
            "V43 has no self-test that deletes a Fundi Bora account and checks its shop account",
            v43.contains("IF NOT anonymise_user(fundi) THEN") &&
                v43.contains("deleting the Fundi Bora account left its shop account"),
        )
    }

    /**
     * A linked shop account has no number and no password of its own (row 53): the CHECK holds
     * the row's shape, and a trigger holds that the account it names is a Fundi Bora account,
     * which a CHECK cannot read. V43's self-test proves both refuse on a database.
     */
    @Test
    fun `row 53 - a linked shop account has no number and no password of its own`() {
        val text = sqlOf(files.first { it.name == "V43__fundi_shop_sign_in.sql" })
        assertTrue(
            "V43's CHECK does not hold a linked row to a Kagua shop account with no number or password",
            Regex(
                """(?i)CHECK \( shop_of_user_id IS NULL OR \(audience = 'buyer' AND shop_mode AND phone IS NULL AND password_hash IS NULL AND shop_of_user_id <> id\) \)"""
            ).containsMatchIn(text),
        )
        assertTrue(
            "V43 has no trigger checking the linked account is a Fundi Bora account",
            Regex("""(?i)BEFORE INSERT OR UPDATE OF shop_of_user_id ON users FOR EACH ROW EXECUTE FUNCTION users_shop_of_user_is_fundi\(\)""")
                .containsMatchIn(text) &&
                Regex("""(?i)f\.id = NEW\.shop_of_user_id AND f\.audience = 'fundi'""").containsMatchIn(text),
        )
        assertTrue(
            "V43 does not keep one live shop account per Fundi Bora account",
            Regex("""(?i)CREATE UNIQUE INDEX users_shop_of_user_key ON users \(shop_of_user_id\) WHERE shop_of_user_id IS NOT NULL AND deleted_at IS NULL;""")
                .containsMatchIn(text),
        )
    }

    /** The store makes the shop account with the statement V43's self-test runs twice (row 53). */
    @Test
    fun `row 53 - the store makes the shop account by the statement V43 tests`() {
        val text = sqlOf(files.first { it.name == "V43__fundi_shop_sign_in.sql" }).lowercase()
        val store = com.qualityverifier.server.db.PostgresAuthStore.CREATE_SHOP_ACCOUNT
            .replace("?::uuid", "fundi").replace(Regex("""\s+"""), " ").lowercase()
        assertTrue("V43's self-test does not run the store's statement: $store", text.contains("$store;"))
    }

    /**
     * Past Users searches lose their numbers (row 73, V45). The replacement and its self-test
     * must run one statement, or the self-test proves a rule the replacement does not apply;
     * and it must write the words the route writes for a new search. The rule itself is
     * isPhoneShaped's, which V45's self-test checks on a database in the deploy rehearsal.
     */
    @Test
    fun `row 73 - V45 replaces phone-shaped searches by the statement its self-test checks`() {
        val text = sqlOf(files.first { it.name == "V45__search_audit_without_numbers.sql" })
        val statement = Regex("""UPDATE admin_audit SET detail = '([^']*)' WHERE action = 'search-users' AND (.*?);""")
        val found = statement.findAll(text).toList()
        assertEquals("V45 runs its replacement once in the self-test and once for real", 2, found.size)
        assertEquals("the self-test and the replacement differ", found[0].value, found[1].value)
        assertEquals(
            "V45 writes other words than the route",
            com.qualityverifier.server.routes.SEARCHED_BY_PHONE,
            found[1].groupValues[1],
        )
        // Java's \s, named one by one, plus the brackets, the dot and the hyphen: the SQL below
        // is that pattern only while normalisePhone's is this one.
        assertEquals("""[\s().-]""", com.qualityverifier.server.routes.PHONE_SEPARATORS.pattern)
        assertTrue(
            "V45 removes other characters than normalisePhone: ${found[1].groupValues[2]}",
            found[1].groupValues[2].contains(
                "'[ ' || chr(9) || chr(10) || chr(11) || chr(12) || chr(13) || '().-]', '', 'g') ~ '^[+]?[0-9]+$'",
            ),
        )
    }

    /**
     * The portal's withdrawal of sending names no app version (row 89, V46), and nothing else
     * may go without one. The CHECK's first branch names IS NOT NULL because a CHECK passes when
     * its test is unknown; V46's self-test proves the four cases on a database.
     */
    @Test
    fun `row 89 - V46 allows an empty app version on a withdrawal of sending only`() {
        val text = sqlOf(files.first { it.name == "V46__portal_sending_withdrawal.sql" })
        assertTrue(
            "V46 does not make consents.app_version optional",
            text.contains("ALTER TABLE consents ALTER COLUMN app_version DROP NOT NULL;"),
        )
        assertTrue(
            "V46's CHECK is not the one plan v2 section 12 gives",
            text.contains(
                "ALTER TABLE consents ADD CONSTRAINT consents_app_version_positive CHECK ((app_version IS NOT NULL AND app_version > 0) " +
                    "OR (app_version IS NULL AND action = 'withdrawn' AND kind = 'tracker_send'));",
            ),
        )
        // A tripwire, not a ban: a later kind of sending withdrawal (plan v2 section 12) must widen
        // the CHECK, and then this test changes with it, keeping the IS NOT NULL branch.
        val later = files.filter { versionOf(it) > 46 && sqlOf(it).contains("consents_app_version_positive") }
        assertTrue(
            "${later.map { it.name }} changes V46's CHECK; if that is intended, update this test, and keep " +
                "(app_version IS NOT NULL AND app_version > 0) as its first branch",
            later.isEmpty(),
        )
    }

    /**
     * One deletion of ExpenseLog records (row 93): the server's deleteAll and the restore step
     * both call V47's function, so a deletion repeated after a restore is the one the server made.
     * V47's self-test proves the function on a database in the deploy rehearsal.
     */
    @Test
    fun `row 93 - deleteAll and the restore step call V47's function`() {
        val text = sqlOf(files.first { it.name == "V47__delete_tracker_records.sql" })
        assertTrue(
            "V47 does not define the function the store calls",
            text.contains(
                "CREATE FUNCTION delete_tracker_records(target uuid, account_audience text, deleting_app_version integer) " +
                    "RETURNS TABLE (payments_deleted integer, daily_counts_deleted integer, sending_withdrawn boolean)",
            ),
        )
        assertEquals(
            "select payments_deleted, daily_counts_deleted, sending_withdrawn from delete_tracker_records(?::uuid, ?, ?)",
            com.qualityverifier.server.tracker.PostgresTrackerStore.DELETE_TRACKER_RECORDS,
        )
        val store = File("src/main/kotlin/com/qualityverifier/server/tracker/TrackerStore.kt").readText()
            .substringAfter("override suspend fun deleteAll").substringBefore("companion object")
        assertTrue("deleteAll does not call V47's function", store.contains("prepareStatement(DELETE_TRACKER_RECORDS)"))
        // Every step deleteAll took before, in its order, and the self-test's no-version call.
        listOf(
            "PERFORM pg_advisory_xact_lock(hashtextextended('tracker:' || target::text, 0));",
            "INSERT INTO consents (user_id, kind, action, audience, app_version) SELECT target, 'tracker_send', 'withdrawn', account_audience, deleting_app_version",
            "ORDER BY c.id DESC LIMIT 1) = 'agreed';",
            "DELETE FROM tracker_transactions WHERE user_id = target;",
            "DELETE FROM tracker_unread_counts WHERE user_id = target;",
            "INSERT INTO tracker_deletions (user_id, transactions_deleted, unread_days_deleted, app_version) VALUES (target, payments, days, deleting_app_version);",
            "delete_tracker_records(probe, 'fundi', NULL)",
        ).fold(-1) { after, step ->
            val at = text.indexOf(step)
            assertTrue("V47 lacks, or reorders, '$step'", at > after)
            at
        }
        val script = File("../tools/reapply-deletions.sh").readText()
        assertTrue("the restore step does not call V47's function", script.contains("delete_tracker_records("))
        assertTrue("the restore step does not call anonymise_user", script.contains("anonymise_user("))
    }

    /**
     * The store's insert carries the access checks (row 102): the account's own session, not
     * deleted on the phone, and a message Claude wrote. V48's self-test runs the same statement
     * in the deploy rehearsal, so the two are held together here, as row 53's are. The binds are
     * the self-test's variables, in the order the store sets them.
     */
    @Test
    fun `row 102 - the store reports by the statement V48 tests`() {
        val text = sqlOf(files.first { it.name == "V48__ai_reply_reports.sql" }).lowercase()
        val binds = ArrayDeque(
            listOf(
                "report_one", "'fundi'", "'wrong'", "'sw'", "'self-test note'",
                "phone_reply", "reply_sha", "phone_reply", "session", "fundi_user",
            ),
        )
        val store = com.qualityverifier.server.db.PostgresAiReportStore.INSERT_REPORT
            .replace(Regex("""\?""")) { binds.removeFirst() }
            .replace(Regex("""\s+"""), " ").lowercase()
        assertTrue("every bind has a value", binds.isEmpty())
        assertTrue("V48's self-test does not run the store's statement: $store", text.contains("$store;"))
    }

    /** V48 copies V43's anonymise_user and adds exactly one statement (row 102). */
    @Test
    fun `row 102 - V48's anonymise_user is V43's plus the one statement on the notes`() {
        fun definition(name: String) = files.first { it.name == name }.readText()
            .substringAfter("CREATE OR REPLACE FUNCTION anonymise_user").substringBefore("\n$$;")
        val v43 = definition("V43__fundi_shop_sign_in.sql")
        val v48 = definition("V48__ai_reply_reports.sql")
        val added = """
            |    -- The notes on the AI reply reports this account sent (V48): free text a person typed,
            |    -- which may name somebody. The rows stay, with their reason, language, reply and time.
            |    UPDATE ai_reply_reports SET
            |        note = NULL
            |    WHERE user_id = target;
            |
            |""".trimMargin()
        assertTrue("V48 lacks the statement on the notes", v48.contains(added))
        assertEquals("V48's anonymise_user differs from V43's by more than the one statement", v43, v48.replace(added, ""))
    }

    @Test
    fun `versions are sequential with no gaps or repeats`() {
        // A gap usually means a file was renamed and the old version is still recorded in
        // schema_migrations on a deployed box, which makes the two disagree silently.
        assertEquals((1..files.size).toList(), files.map(::versionOf))
    }
}
