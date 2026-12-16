package com.qualityverifier.server

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * tools/deploy.sh installs the daily removal of old pre-deploy dumps (release scope row 92),
 * from the release's own unit files, after the final check. Read from the script, which these
 * tests never run.
 */
class DeployDumpTimerStepTest {

    private val deployScript = File("../tools/deploy.sh").readText()

    @Test
    fun `row 92 - the deploy installs the timer after the final check, from the release's own files`() {
        val check = deployScript.indexOf("echo \"== check\"")
        val checked = deployScript.indexOf("DONE=\"\$DONE, checked\"")
        // The call that sends the step, not its heading.
        val install = deployScript.indexOf("if ! prune_timer_script | remote \"install dump removal timer\"; then")
        assertTrue("no install step for the timer", install > 0)
        // Never between the dump and the migrations, nor before the new jar is checked.
        assertTrue("the timer is installed before the check", check in 1 until install)
        assertTrue("the timer is installed before the check is recorded", checked in 1 until install)
        assertTrue(deployScript.contains("PRUNE_UNITS=\"kagua-prune-dumps.service kagua-prune-dumps.timer\""))
        assertTrue(deployScript.contains("git -C \"\$ROOT\" show \"\$SHA:server/deploy/systemd/\$u\""))
        assertTrue(deployScript.contains("install -m 0644 -o root -g root \$STAGE/\$u /etc/systemd/system/\$u"))
        assertTrue(deployScript.contains("systemctl enable --now kagua-prune-dumps.timer"))
    }

    @Test
    fun `row 92 - a release without the unit files skips the step`() {
        // An older tag redeployed has neither file; the step is not offered and not run.
        assertTrue(
            deployScript.contains(
                "if ! git -C \"\$ROOT\" cat-file -e \"\$SHA:server/deploy/systemd/\$u\" 2>/dev/null; then PRUNE_UNITS=\"\"; fi",
            ),
        )
        assertTrue(deployScript.contains("if [ -n \"\$PRUNE_UNITS\" ]; then"))
    }

    @Test
    fun `row 93 - the go-back text names the restore step`() {
        val finish = deployScript.substringAfter("finish() {").substringBefore("trap finish EXIT")
        assertTrue(finish.contains("bash tools/reapply-deletions.sh <record.csv> \${DUMP_UTC:-<dump time in UTC>}"))
        assertTrue(finish.contains("systemctl stop kagua"))
        assertTrue(finish.contains("systemctl start kagua"))
        // In UTC, on the server's clock, printed just before the dump begins; never the file
        // name's local time, nor the Mac's clock.
        val printed = deployScript.indexOf("echo \"dump begun \\\$(date -u +%Y-%m-%dT%H:%M:%SZ)\"")
        assertTrue("the dump's UTC time is not printed on the server", printed > 0)
        assertTrue(printed < deployScript.indexOf("pg_dump -Fc -f"))
        assertTrue(deployScript.contains("DUMP_UTC=\$(sed -n 's/^dump begun //p' <<<\"\$SNAPSHOT\")"))
    }

    @Test
    fun `row 92 - a stop after the check is not reported as a failed install`() {
        // The release is installed and checked; the trap must not offer to go back.
        val finish = deployScript.substringAfter("finish() {").substringBefore("trap finish EXIT")
        val checked = finish.indexOf("*\", checked\")")
        val installStarted = finish.indexOf("*\"install started\"*)")
        assertTrue("finish has no case for a stop after the check", checked > 0)
        assertTrue("the install case is tried first", checked < installStarted)
    }
}
