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
    private val roots = listOf("/sdcard/Download")
    private fun d(cmd: String, ips: Set<String>? = null) = SecurityManager.decideWithRoots(cmd, roots, ips)

    @Test fun confirmCommandsStayBlockedUntilSeparatelyVerified() {
        val cmd = "mkdir /sdcard/Download/test_${System.nanoTime()}"
        // Re-asking the same command repeatedly, with no verification at all, must keep returning CONFIRM --
        // there is no boolean a caller can pass to skip this.
        assertEquals(SecurityManager.Level.CONFIRM, d(cmd).level)
        assertEquals(SecurityManager.Level.CONFIRM, d(cmd).level)
        // Only after the equivalent of a real, separate UI "Yes" tap does it proceed past CONFIRM.
        SecurityManager.verifyConfirmation(cmd)
        assertEquals(SecurityManager.Level.SAFE, d(cmd).level)
        // The verified approval is single-use: asking again afterwards needs a fresh verification.
        assertEquals(SecurityManager.Level.CONFIRM, d(cmd).level)
    }

    @Test fun cpMvPathsOutsideRootsAreBlockedEvenAfterYes() {
        listOf("cp /sdcard/Download/a.txt /data/local/tmp/a.txt", "mv /data/data/x /sdcard/Download/x", "mkdir /data/local/tmp/x").forEach {
            SecurityManager.verifyConfirmation(it)
            assertEquals("$it must be blocked", SecurityManager.Level.BLOCKED, d(it).level)
        }
        assertEquals(SecurityManager.Level.CONFIRM, d("cp /sdcard/Download/a.txt /sdcard/Download/b_${System.nanoTime()}.txt").level)
    }

    @Test fun blockedCommandsNeverAskForYesFirst() {
        // Must be BLOCKED on the first call -- not CONFIRM followed by BLOCKED after the tap.
        assertEquals(SecurityManager.Level.BLOCKED, d("mv -rf /system /sdcard/Download/x").level)
        assertEquals(SecurityManager.Level.BLOCKED, d("cp /etc/hosts /sdcard/Download/h").level)
    }

    @Test fun pingGetsAFiniteCount() {
        val plain = d("ping 127.0.0.1")
        assertEquals(SecurityManager.Level.SAFE, plain.level)
        assertTrue(plain.command.containsAll(listOf("-c", "4")))
        assertEquals(listOf("ping", "-W", "2", "-c", "2", "127.0.0.1"), d("ping -c 2 127.0.0.1").command)
        assertEquals(SecurityManager.Level.BLOCKED, d("ping -c 1000 127.0.0.1").level)
        assertEquals(SecurityManager.Level.BLOCKED, d("ping -f 127.0.0.1").level)
    }

    @Test fun hexLookingWordsAreNotTreatedAsIps() {
        listOf("ping cafe", "ping dead", "ping beef", "ping 999.1.1.1", "ping localhost").forEach {
            assertEquals("$it must be blocked", SecurityManager.Level.BLOCKED, d(it).level)
        }
        assertEquals(SecurityManager.Level.SAFE, d("ping 192.168.1.5", setOf("127.0.0.1", "192.168.1.5")).level)
        assertEquals(SecurityManager.Level.SAFE, d("ping ::1").level)
    }
}
