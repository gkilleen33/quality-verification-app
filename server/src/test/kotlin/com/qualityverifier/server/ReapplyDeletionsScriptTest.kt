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
        // Any refused line stops the whole file before the SQL is written or anything is sent.
        val refused = script.indexOf("line(s) refused; nothing was sent")
        val sql = script.indexOf("echo \"BEGIN;\"")
        val send = script.indexOf("aws ssm send-command")
        assertTrue(refused in 1 until sql)
        assertTrue(sql in 1 until send)
    }

    @Test
    fun `row 93 - the restore step reads the record's header and apps, and repeats only later ExpenseLog deletions`() {
        assertTrue(script.contains("[ \"\$line\" = \"account_id,app,deleted_at\" ]"))
        assertTrue(script.contains("kagua|fundi_bora)"))
        assertTrue(script.contains("expenselog_records)"))
        assertTrue(script.contains("if [[ \"\$at\" > \"\$BACKUP\" ]]; then"))
        // Each deletion is the server's own function, for an account the restored database holds.
        assertTrue(script.contains("delete_tracker_records(u.id, 'fundi', NULL) d WHERE u.id = '\$id'::uuid;"))
        assertTrue(script.contains("anonymise_user(u.id) AS anonymised FROM users u WHERE u.id = '\$id'::uuid;"))
    }

    @Test
    fun `row 93 - the restore step runs as postgres in one transaction, with the service stopped, after asking`() {
        assertTrue(script.contains("if systemctl is-active --quiet kagua; then"))
        assertTrue(script.contains("sudo -u postgres psql -d kagua -v ON_ERROR_STOP=1"))
        assertTrue(script.contains("echo \"BEGIN;\""))
        assertTrue(script.contains("echo \"COMMIT;\""))
        assertTrue(script.contains("read -r -p \"Send this to the server, to run as postgres in one transaction? [y/N] \" answer </dev/tty"))
        assertTrue(script.indexOf("</dev/tty") < script.indexOf("aws ssm send-command"))
    }
}
