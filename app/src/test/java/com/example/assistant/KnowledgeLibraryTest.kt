package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * These tests use the plain-File internal layer of KnowledgeLibrary (no Android Context needed),
 * exercising exactly the logic that runs on the phone: saving a note, archiving the full text of
 * an aged note before it is condensed, and merging only on an exact URL match.
 */
class KnowledgeLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun entry(url: String, title: String = "Title", topic: String = "topic", summary: String = "Summary text", at: Long = System.currentTimeMillis(), kind: String = "") =
        KnowledgeLibrary.Entry(url, title, "source", topic, summary, at, kind)

    @Test fun savingANoteWorks() {
        val dir = tmp.newFolder()
        KnowledgeLibrary.addDir(dir, entry("https://example.com/a", title = "First note"))
        val all = KnowledgeLibrary.readAllDir(dir)
        assertEquals(1, all.size)
        assertEquals("https://example.com/a", all[0].url)
        assertEquals("First note", all[0].title)
    }

    @Test fun mergesOnlyOnExactSameUrl() {
        val dir = tmp.newFolder()
        // Same URL twice: the second call must replace/update the first, not add a second chapter.
        KnowledgeLibrary.addDir(dir, entry("https://example.com/a", title = "Version 1"))
        KnowledgeLibrary.addDir(dir, entry("https://example.com/a", title = "Version 2"))
        val sameUrl = KnowledgeLibrary.readAllDir(dir)
        assertEquals(1, sameUrl.size)
        assertEquals("Version 2", sameUrl[0].title)

        // Different URL, same topic/title-like content: must stay as two separate chapters.
        KnowledgeLibrary.addDir(dir, entry("https://example.com/b", title = "Version 2", topic = "topic"))
        val afterDifferentUrl = KnowledgeLibrary.readAllDir(dir)
        assertEquals(2, afterDifferentUrl.size)
        assertTrue(afterDifferentUrl.any { it.url == "https://example.com/a" })
        assertTrue(afterDifferentUrl.any { it.url == "https://example.com/b" })
    }

    @Test fun agedNoteIsArchivedBeforeBeingCondensed() {
        val dir = tmp.newFolder()
        val longText = "Full original step-by-step text. ".repeat(100) // well over the compaction target
        val oldAt = System.currentTimeMillis() - 400L * 86_400_000L // older than the 1-year stage
        KnowledgeLibrary.addDir(dir, entry("https://example.com/old", summary = longText, at = oldAt))

        // Before compaction, the archive has nothing for this URL yet.
        assertNull(KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/old"))

        KnowledgeLibrary.compressAgedDir(dir)

        // The active library copy is now shrunk...
        val active = KnowledgeLibrary.readAllDir(dir).first { it.url == "https://example.com/old" }
        assertTrue(active.summary.length < longText.length)
        assertTrue(active.summary.endsWith(" …[condensed]"))

        // ...but the full original text is preserved forever in the archive.
        val archived = KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/old")
        assertNotNull(archived)
        assertEquals(longText, archived!!.summary)
    }

    @Test fun recentNoteIsNotArchivedOrShrunk() {
        val dir = tmp.newFolder()
        val text = "Short recent note."
        KnowledgeLibrary.addDir(dir, entry("https://example.com/new", summary = text, at = System.currentTimeMillis()))
        KnowledgeLibrary.compressAgedDir(dir)
        val active = KnowledgeLibrary.readAllDir(dir).first { it.url == "https://example.com/new" }
        assertEquals(text, active.summary)
        assertNull(KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/new"))
    }

    @Test fun techniqueNotesAreNeverCondensedOrArchivedByAge() {
        val dir = tmp.newFolder()
        val technique = "Technique: Example\nHow it works: conceptually.\nDefend or detect: watch for X."
        val oldAt = System.currentTimeMillis() - 400L * 86_400_000L
        KnowledgeLibrary.addDir(dir, entry("https://example.com/tech", summary = technique, at = oldAt, kind = "technique"))
        KnowledgeLibrary.compressAgedDir(dir)
        val active = KnowledgeLibrary.readAllDir(dir).first { it.url == "https://example.com/tech" }
        assertEquals(technique, active.summary)
        assertNull(KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/tech"))
    }

    @Test fun deletingAChapterRemovesItFromTheActiveLibraryAndTheArchive() {
        val dir = tmp.newFolder()
        val longText = "Full original step-by-step text. ".repeat(100)
        val oldAt = System.currentTimeMillis() - 400L * 86_400_000L
        KnowledgeLibrary.addDir(dir, entry("https://example.com/keep", title = "Keep me"))
        KnowledgeLibrary.addDir(dir, entry("https://example.com/delete-me", summary = longText, at = oldAt))
        KnowledgeLibrary.compressAgedDir(dir) // archives the full original text before condensing it
        assertNotNull(KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/delete-me"))

        val removed = KnowledgeLibrary.deleteDir(dir, "https://example.com/delete-me")

        assertTrue(removed)
        val remaining = KnowledgeLibrary.readAllDir(dir)
        assertEquals(1, remaining.size)
        assertEquals("https://example.com/keep", remaining[0].url)
        assertNull(KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/delete-me")) // archive copy also gone
    }

    @Test fun deletingAUrlThatIsNotInTheLibraryIsANoOp() {
        val dir = tmp.newFolder()
        KnowledgeLibrary.addDir(dir, entry("https://example.com/keep"))
        val removed = KnowledgeLibrary.deleteDir(dir, "https://example.com/not-here")
        assertFalse(removed)
        assertEquals(1, KnowledgeLibrary.readAllDir(dir).size)
    }

    @Test fun archiveNeverLosesEarlierEntriesWhenMoreAreAppended() {
        val dir = tmp.newFolder()
        KnowledgeLibrary.archiveAppendDir(dir, entry("https://example.com/1", summary = "first"))
        KnowledgeLibrary.archiveAppendDir(dir, entry("https://example.com/2", summary = "second"))
        assertEquals("first", KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/1")?.summary)
        assertEquals("second", KnowledgeLibrary.fromArchiveDir(dir, "https://example.com/2")?.summary)
    }
}
