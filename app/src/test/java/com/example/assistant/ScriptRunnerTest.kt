package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptRunnerTest {

    @Test
    fun validNamesAreAccepted() {
        assertTrue(ScriptRunner.isValidName("check_disk.sh"))
        assertTrue(ScriptRunner.isValidName("test-1.py"))
    }

    @Test
    fun pathLikeAndHiddenNamesAreRejected() {
        assertFalse(ScriptRunner.isValidName("../evil.sh"))
        assertFalse(ScriptRunner.isValidName("sub/evil.sh"))
        assertFalse(ScriptRunner.isValidName(".hidden.sh"))
        assertFalse(ScriptRunner.isValidName("a..b.sh"))
        assertFalse(ScriptRunner.isValidName("space name.sh"))
        assertFalse(ScriptRunner.isValidName(""))
    }

    @Test
    fun onlyShellAndPythonExtensionsAreAllowed() {
        assertEquals("sh", ScriptRunner.allowedExtension("run.sh"))
        assertEquals("py", ScriptRunner.allowedExtension("RUN.PY"))
        assertNull(ScriptRunner.allowedExtension("app.apk"))
        assertNull(ScriptRunner.allowedExtension("notes.txt"))
        assertNull(ScriptRunner.allowedExtension("noextension"))
        assertNull(ScriptRunner.allowedExtension(".sh"))
    }

    @Test
    fun sha256IsStableAndChangesWithContent() {
        val a = ScriptRunner.sha256("echo hi".toByteArray())
        assertEquals(a, ScriptRunner.sha256("echo hi".toByteArray()))
        assertFalse(a == ScriptRunner.sha256("echo bye".toByteArray()))
        assertEquals(64, a.length)
    }

    @Test
    fun shellInterpreterIsSystemShell() {
        assertEquals("/system/bin/sh", ScriptRunner.interpreterFor("sh"))
        assertNull(ScriptRunner.interpreterFor("exe"))
    }
}
