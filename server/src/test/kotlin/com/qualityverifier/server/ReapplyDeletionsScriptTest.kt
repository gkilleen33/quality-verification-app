package com.qualityverifier.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * tools/reapply-deletions.sh, which repeats deletions after a restore (row 93), read from its
 * source. It sends a command to the production server, so no test runs it.
 */
class ReapplyDeletionsScriptTest {

    private val script = File("../tools/reapply-deletions.sh").readText()

    @Test
    fun `row 93 - the restore step checks every id against the shape of a uuid before using it`() {
        assertEquals(
            "UUID_SHAPE='^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\$'",
            Regex("""^UUID_SHAPE=.*$""", RegexOption.MULTILINE).find(script)?.value,
        )
        assertTrue(script.contains("[[ \"\$id\" =~ \$UUID_SHAPE ]]"))
        // Any refused line, or SQL too large to send, stops before anything is asked or sent.
        val refused = script.indexOf("line(s) refused; nothing was sent")
        val sql = script.indexOf("echo \"BEGIN;\"")
        val tooLarge = script.indexOf("too large for one SSM command")
        val ask = script.indexOf("</dev/tty")
        val send = script.indexOf("aws ssm send-command")
        assertTrue(refused in 1 until sql)
        assertTrue(sql in 1 until tooLarge)
        assertTrue(tooLarge in 1 until ask)
        assertTrue(ask in 1 until send)
    }

    @Test
    fun `row 93 - the restore step reads the record's header and apps, and repeats ExpenseLog deletions from the backup's second`() {
        assertTrue(script.contains("[ \"\$line\" = \"account_id,app,deleted_at\" ]"))
        assertTrue(script.contains("kagua|fundi_bora)"))
        assertTrue(script.contains("expenselog_records)"))
        // Compared to the second, and repeated unless strictly earlier than the backup.
        assertTrue(script.contains("to_second() { local t=\${1%Z}; echo \"\${t%%.*}Z\"; }"))
        assertTrue(script.contains("if [[ \"\$(to_second \"\$at\")\" < \"\$BACKUP_S\" ]]; then"))
        // Each deletion is the server's own function, for accounts the restored database holds,
        // and ExpenseLog's for Fundi Bora accounts only, with the account's own audience.
        assertTrue(
            script.contains(
                "delete_tracker_records(u.id, u.audience, NULL) d WHERE u.id = ANY(\$(uuid_array \$EXPENSELOG)) AND u.audience = 'fundi';",
            ),
        )
        assertTrue(script.contains("anonymise_user(u.id) AS anonymised FROM users u WHERE u.id = ANY(\$(uuid_array \$ACCOUNTS));"))
    }

    @Test
    fun `row 93 - the restore step runs as postgres in one transaction, with the service stopped, after asking`() {
        // Stopped means inactive or failed: "activating", between restarts, is not stopped.
        assertTrue(script.contains("(inactive|failed) ;;"))
        // The remote script is written by a function, never inside $( … ): bash 3.2 ends a
        // command substitution at a case pattern's ")". No case pattern without its "(".
        assertTrue(script.contains("SCRIPT=\$(remote_script)"))
        assertTrue(!Regex("""(?m)^\s*\*\)""").containsMatchIn(script.substringAfter("remote_script() {")))
        // A database restored from before V47 is refused before the transaction.
        assertTrue(script.contains("select to_regprocedure('delete_tracker_records(uuid,text,integer)') is not null"))
        assertTrue(script.contains("sudo -u postgres psql -X -d kagua -v ON_ERROR_STOP=1"))
        assertTrue(script.contains("echo \"BEGIN;\""))
        assertTrue(script.contains("echo \"COMMIT;\""))
        assertTrue(script.contains("read -r -p \"Send this to the server, to run as postgres in one transaction? [y/N] \" answer </dev/tty"))
    }
}
