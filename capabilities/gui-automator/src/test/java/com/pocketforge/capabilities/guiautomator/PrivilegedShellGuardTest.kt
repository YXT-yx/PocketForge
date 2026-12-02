package com.pocketforge.capabilities.guiautomator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PrivilegedShellGuardTest {

    @Test
    fun readOnlyDiagnosticsAreAllowedAsReadOnly() {
        val safeCommands = listOf(
            "id",
            "id && getprop ro.build.version.release",
            "pm list packages -3",
            "dumpsys display",
            "logcat -d -t 50",
            "wm size",
            "settings get global adb_wifi_enabled"
        )
        for (cmd in safeCommands) {
            val verdict = PrivilegedShellGuard.evaluate(cmd)
            assertTrue("Expected allowed for: $cmd", verdict.allowed)
            assertEquals("Expected READ_ONLY for: $cmd", ShellCommandRisk.READ_ONLY, verdict.risk)
        }
    }

    @Test
    fun mutatingCommandsAndRedirectionsAreModerate() {
        val moderateCommands = listOf(
            "am start --display 38 -W -n com.android.settings/.Settings",
            "am force-stop com.android.settings",
            "input -d 38 tap 360 720",
            "pm install -r /data/local/tmp/app.apk",
            "dumpsys display > /data/local/tmp/disp.txt"
        )
        for (cmd in moderateCommands) {
            val verdict = PrivilegedShellGuard.evaluate(cmd)
            assertTrue("Expected allowed for: $cmd", verdict.allowed)
            assertEquals("Expected MODERATE for: $cmd", ShellCommandRisk.MODERATE, verdict.risk)
        }
    }

    @Test
    fun destructiveAndSelfSabotageCommandsAreBlocked() {
        val blockedCommands = listOf(
            "",
            "   ",
            "rm -rf /",
            "rm -fr /data/data",
            "rm -rf /sdcard",
            "reboot",
            "id && reboot",
            "svc power shutdown",
            "dd if=/dev/zero of=/dev/block/sda",
            "mkfs.ext4 /dev/block/loop0",
            "settings delete global adb_wifi_enabled",
            "pm uninstall com.pocketforge.agent",
            "pm clear --user 0 com.pocketforge.agent",
            "pm disable-user com.pocketforge.agent"
        )
        for (cmd in blockedCommands) {
            val verdict = PrivilegedShellGuard.evaluate(cmd)
            assertFalse("Expected blocked for: $cmd", verdict.allowed)
            assertEquals("Expected BLOCKED for: $cmd", ShellCommandRisk.BLOCKED, verdict.risk)
        }
    }

    @Test
    fun auditLogWritesValidJsonLines() {
        val tempDir = Files.createTempDirectory("pf_shell_audit_test").toFile()
        try {
            val auditFile = File(tempDir, "audit/privileged_shell_audit.jsonl")
            val verdict = PrivilegedShellGuard.evaluate("id && getprop ro.build.version.release")
            PrivilegedShellGuard.recordAudit(
                auditFile = auditFile,
                sessionId = "sess_test_1",
                command = "id && getprop ro.build.version.release",
                verdict = verdict,
                exitCode = 0,
                durationMs = 42L
            )

            assertTrue(auditFile.exists())
            val lines = auditFile.readLines()
            assertEquals(1, lines.size)
            val line = lines.first()
            assertTrue(line.startsWith("{") && line.endsWith("}"))
            assertTrue(line.contains("\"sessionId\":\"sess_test_1\""))
            assertTrue(line.contains("\"risk\":\"READ_ONLY\""))
            assertTrue(line.contains("\"exitCode\":0"))
            assertTrue(line.contains("\"durationMs\":42"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
