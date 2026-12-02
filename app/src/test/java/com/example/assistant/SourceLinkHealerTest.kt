package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceLinkHealerTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun resolvedUrlIsTheSourcesOwnUrlByDefault() {
        val dir = tmp.newFolder()
        assertEquals("https://example.com/feed", SourceLinkHealer.resolvedUrlDir(dir, "Some Source", "https://example.com/feed"))
    }

    @Test fun onlyRepeated404sCrossTheThreshold() {
        val dir = tmp.newFolder()
        assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", 404))
        assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", 404))
        assertTrue(SourceLinkHealer.noteResultDir(dir, "Some Source", 404)) // 3rd consecutive 404 -> try to heal
    }

    @Test fun aSuccessResetsTheFailCount() {
        val dir = tmp.newFolder()
        SourceLinkHealer.noteResultDir(dir, "Some Source", 404)
        SourceLinkHealer.noteResultDir(dir, "Some Source", 404)
        SourceLinkHealer.noteResultDir(dir, "Some Source", 200) // back to normal: counter clears
        assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", 404))
        assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", 404))
    }

    @Test fun otherStatusesLikeTimeoutsOrPolicySkipsDoNotCountAsGone() {
        val dir = tmp.newFolder()
        repeat(5) { assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", -1)) }  // network failure
        repeat(5) { assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", -2)) }  // policy refused
        repeat(5) { assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", 429)) } // rate-limited
    }

    @Test fun settingAnOverrideIsUsedAfterwardsAndClearsTheFailCount() {
        val dir = tmp.newFolder()
        SourceLinkHealer.noteResultDir(dir, "Some Source", 404)
        SourceLinkHealer.noteResultDir(dir, "Some Source", 404)
        SourceLinkHealer.setOverrideDir(dir, "Some Source", "https://new-feed.example/rss")
        assertEquals("https://new-feed.example/rss", SourceLinkHealer.resolvedUrlDir(dir, "Some Source", "https://old-feed.example/rss"))
        // the fail count was reset by the fix, so it takes 3 fresh 404s again before healing is tried
        assertFalse(SourceLinkHealer.noteResultDir(dir, "Some Source", 404))
    }

    @Test fun healLogRecordsBothAFixAndANotFoundOutcome() {
        val dir = tmp.newFolder()
        SourceLinkHealer.logHealDir(dir, "Some Source", "https://old.example/rss", "https://new.example/rss", "auto-healed")
        SourceLinkHealer.logHealDir(dir, "Other Source", "https://old2.example/rss", null, "no replacement found")
        val log = SourceLinkHealer.healLogFile(dir).readText()
        assertTrue(log.contains("Some Source") && log.contains("new.example"))
        assertTrue(log.contains("Other Source") && log.contains("(none found)"))
    }
}
