package com.qualityverifier.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The daily removal of pre-deploy dumps older than 2 days (release scope row 92), read from its
 * unit files, and its command run against a folder of its own. What the timer does on the
 * server is checked after the deploy, from the install step's own output.
 */
class DumpPruneTimerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val service = File("deploy/systemd/kagua-prune-dumps.service").readText()
    private val timer = File("deploy/systemd/kagua-prune-dumps.timer").readText()
    private val deployScript = File("../tools/deploy.sh").readText()

    private fun setting(unit: String, key: String): String? =
        Regex("""^$key=(.*)$""", RegexOption.MULTILINE).find(unit)?.groupValues?.get(1)

    /** ExecStart split as systemd splits it: on spaces, with a double-quoted word kept whole. */
    private fun execStart(): List<String> =
        Regex("\"([^\"]*)\"|(\\S+)").findAll(setting(service, "ExecStart")!!)
            .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            .toList()

    @Test
    fun `row 92 - the timer deletes only pre-deploy dumps more than 2 days old`() {
        assertEquals(
            "/usr/bin/find /var/backups/kagua -maxdepth 1 -type f -name \"pre-deploy-*.dump\" -mmin +2880 -delete -print",
            setting(service, "ExecStart"),
        )
        // The folder's owner, as for kagua-purge: no secret, no root.
        assertEquals("postgres", setting(service, "User"))
        // find's -mtime +2 counts whole days and would keep a dump until it is 3 days old.
        assertFalse(service.lines().any { !it.startsWith("#") && it.contains("-mtime") })
    }

    @Test
    fun `row 92 - the timer's own command removes an old dump and keeps everything else`() {
        val folder = temp.newFolder("kagua")
        val now = System.currentTimeMillis()
        fun file(name: String, minutesOld: Long): File = File(folder, name).also {
            it.parentFile.mkdirs()
            it.writeText("x")
            it.setLastModified(now - minutesOld * 60_000)
        }
        val old = file("pre-deploy-20261212-090000.dump", minutesOld = 2_890)
        val young = file("pre-deploy-20261214-090000.dump", minutesOld = 2_870)
        val kept = listOf(
            file("kagua-pre-deploy-20261201-090000.jar", minutesOld = 20_000),
            file("app-versions-pre-deploy-20261201-090000.conf", minutesOld = 20_000),
            file("sub/pre-deploy-20261201-090000.dump", minutesOld = 20_000),
        )

        // The unit's command, word for word, with this folder for the server's.
        val command = execStart().map { if (it == "/var/backups/kagua") folder.path else it }
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()

        assertEquals(output, 0, process.waitFor())
        assertFalse("the dump past 2 days is still there", old.exists())
        assertTrue("a dump under 2 days old went", young.exists())
        kept.forEach { assertTrue("${it.name} went", it.exists()) }
        // The journal names what was deleted, and only that.
        assertEquals(listOf(old.path), output.lines().filter { it.isNotBlank() })
    }

    @Test
    fun `row 92 - the name pattern matches the dumps the deploy writes and nothing saved beside them`() {
        // The deploy script names the dump, the jar and the versions file from one run id.
        assertTrue(deployScript.contains("pg_dump -Fc -f \$BACKUPS/pre-deploy-\$RUN_ID.dump kagua"))
        assertTrue(deployScript.contains("cp /opt/kagua/kagua.jar \$BACKUPS/kagua-pre-deploy-\$RUN_ID.jar"))
        assertTrue(deployScript.contains("\$BACKUPS/app-versions-pre-deploy-\$RUN_ID.conf"))
        // The unit's own -name pattern: find matches it against the whole file name.
        val glob = execStart().let { it[it.indexOf("-name") + 1] }
        val pattern = Regex(glob.split("*").joinToString(".*") { Regex.escape(it) })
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
