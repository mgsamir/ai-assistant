package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityManagerTest {
    @Test fun destructiveAndShellInputsAreBlocked() {
        listOf("rm -rf /", "sudo id", "mkfs.ext4 /dev/sda", "dd if=/dev/zero of=/dev/sda", "nmap 8.8.8.8", "cat /etc/shadow", "ls; rm x").forEach {
            assertEquals("$it must be blocked", SecurityManager.Level.BLOCKED, SecurityManager.decide(it).level)
        }
    }
    @Test fun safeReadOnlyCommandsAreAllowed() {
        assertEquals(SecurityManager.Level.SAFE, SecurityManager.decide("ss -tln").level)
        assertEquals(SecurityManager.Level.SAFE, SecurityManager.decide("uptime").level)
        assertEquals(SecurityManager.Level.SAFE, SecurityManager.decide("battery").level)
    }
    @Test fun localDownloadPathAllowedAndSensitivePathsRejected() {
        assertTrue(SecurityManager.isAllowedPath("/sdcard/Download", listOf("/sdcard/Download")))
        assertFalse(SecurityManager.isAllowedPath("/etc/shadow", listOf("/sdcard/Download")))
        assertFalse(SecurityManager.isAllowedPath("/home/user/.ssh/id_rsa", listOf("/home/user")))
    }
    @Test fun confirmCommandsStayBlockedUntilSeparatelyVerified() {
        val cmd = "mkdir /sdcard/Download/test_${System.nanoTime()}"
        // Re-asking the same command repeatedly, with no verification at all, must keep returning CONFIRM --
        // there is no boolean a caller can pass to skip this.
        assertEquals(SecurityManager.Level.CONFIRM, SecurityManager.decide(cmd).level)
        assertEquals(SecurityManager.Level.CONFIRM, SecurityManager.decide(cmd).level)
        // Only after the equivalent of a real, separate UI "Yes" tap does it proceed past CONFIRM.
        SecurityManager.verifyConfirmation(cmd)
        assertFalse(SecurityManager.Level.CONFIRM == SecurityManager.decide(cmd).level)
        // The verified approval is single-use: asking again afterwards needs a fresh verification.
        assertEquals(SecurityManager.Level.CONFIRM, SecurityManager.decide(cmd).level)
    }
}
