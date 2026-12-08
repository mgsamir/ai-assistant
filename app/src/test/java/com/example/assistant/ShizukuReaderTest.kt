package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuReaderTest {
    @Test
    fun onlyFixedIdsResolve() {
        assertNotNull(ShizukuReader.Check.fromId("battery"))
        assertNotNull(ShizukuReader.Check.fromId(" Storage "))
        assertNull(ShizukuReader.Check.fromId("sh -c rm -rf /"))
        assertNull(ShizukuReader.Check.fromId("pm grant"))
        assertNull(ShizukuReader.Check.fromId(""))
    }

    @Test
    fun everyCheckIsReadOnlyAndShellFree() {
        val writeWords = setOf("grant", "revoke", "put", "delete", "uninstall", "install", "appops", "settings", "reset", "enable", "disable", "clear", "sh", "su", "rm", "chmod", "chown", "mv", "cp")
        for (c in ShizukuReader.Check.values()) {
            assertTrue("empty argv for ${c.id}", c.argv.isNotEmpty())
            assertFalse("shell used in ${c.id}", c.argv[0] in setOf("sh", "su", "bash", "/system/bin/sh"))
            assertTrue("write-like word in ${c.id}", c.argv.none { it in writeWords })
        }
    }

    @Test
    fun idsAreUnique() {
        assertEquals(ShizukuReader.Check.values().size, ShizukuReader.ids().toSet().size)
    }

    @Test
    fun requestPermissionNeverCrashesOutsideAndroid() {
        // No Android framework or Shizuku binder is present in a JVM unit test, so this must stay
        // defensive the same way status() already is, and never throw.
        val msg = ShizukuReader.requestPermission()
        assertTrue("expected a plain-language message, got: $msg", msg.isNotBlank())
    }

    @Test
    fun lastRequestOutcomeIsNullUntilAnswered() {
        // Nothing has called the real Shizuku permission flow in this test process, so there is no
        // outcome to report yet.
        assertNull(ShizukuReader.lastRequestOutcome())
    }
}
