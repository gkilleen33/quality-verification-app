package com.qualityverifier.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The daily removal of pre-deploy dumps older than 2 days (release scope row 92), read from its
 * unit files and from tools/deploy.sh, which installs them. Nothing here runs on a server; what
 * the timer does there is checked after the deploy, from the step's own output.
 */
class DumpPruneTimerTest {

    private val service = File("deploy/systemd/kagua-prune-dumps.service").readText()
    private val timer = File("deploy/systemd/kagua-prune-dumps.timer").readText()
    private val deployScript = File("../tools/deploy.sh").readText()

    private fun setting(unit: String, key: String): String? =
        Regex("""^$key=(.*)$""", RegexOption.MULTILINE).find(unit)?.groupValues?.get(1)

    @Test
    fun `row 92 - the timer deletes only pre-deploy dumps more than 2 days old`() {
        assertEquals(
            "/usr/bin/find /var/backups/kagua -maxdepth 1 -type f -name \"pre-deploy-*.dump\" -mmin +2880 -print -delete",
            setting(service, "ExecStart"),
        )
        // The folder's owner, as for kagua-purge: no secret, no root.
        assertEquals("postgres", setting(service, "User"))
        // find's -mtime +2 counts whole days and would keep a dump until it is 3 days old.
        assertFalse(service.lines().any { !it.startsWith("#") && it.contains("-mtime") })
    }

    @Test
    fun `row 92 - the name pattern matches the dumps deploy_sh writes and nothing saved beside them`() {
        // tools/deploy.sh names the dump, the jar and the versions file from one run id.
        assertTrue(deployScript.contains("pg_dump -Fc -f \$BACKUPS/pre-deploy-\$RUN_ID.dump kagua"))
        assertTrue(deployScript.contains("cp /opt/kagua/kagua.jar \$BACKUPS/kagua-pre-deploy-\$RUN_ID.jar"))
        assertTrue(deployScript.contains("\$BACKUPS/app-versions-pre-deploy-\$RUN_ID.conf"))
        // find -name matches the whole file name; * is any run of characters.
        val pattern = Regex("pre-deploy-.*\\.dump")
        assertTrue(pattern.matches("pre-deploy-20261216-001500.dump"))
        assertFalse(pattern.matches("kagua-pre-deploy-20261216-001500.jar"))
        assertFalse(pattern.matches("app-versions-pre-deploy-20261216-001500.conf"))
    }

    @Test
    fun `row 92 - the timer runs daily and catches a run missed while the server was off`() {
        assertEquals("daily", setting(timer, "OnCalendar"))
        assertEquals("true", setting(timer, "Persistent"))
        assertEquals("timers.target", setting(timer, "WantedBy"))
    }
}
