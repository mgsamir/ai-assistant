package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMemoryTest {

    @Test
    fun emptyNoteLeavesMemoryUnchanged() {
        assertEquals("abc", ChatMemory.appendNote("abc", "   "))
    }

    @Test
    fun notesAreAppendedOnOwnLinesWithoutNewlines() {
        val once = ChatMemory.appendNote("", "He asked: hi\nthere")
        assertEquals("- He asked: hi there", once)
        assertEquals("- He asked: hi there\n- second", ChatMemory.appendNote(once, "second"))
    }

    @Test
    fun longNoteIsCappedAndMemoryKeepsNewestText() {
        val big = "x".repeat(ChatMemory.MAX_NOTE_CHARS + 500)
        val note = ChatMemory.appendNote("", big)
        assertEquals(ChatMemory.MAX_NOTE_CHARS + 2, note.length)
        val many = (1..200).fold("") { acc, i -> ChatMemory.appendNote(acc, "note $i " + "y".repeat(100)) }
        assertTrue(many.length <= ChatMemory.MAX_CHARS)
        assertTrue(many.contains("note 200"))
    }
}
