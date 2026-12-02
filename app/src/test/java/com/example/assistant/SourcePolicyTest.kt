package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourcePolicyTest {
    @get:Rule val tmp = TemporaryFolder()

    // developer.android.com is on the permanent trusted list, so these tests can focus purely on
    // the robots.txt / block-detection behavior without the pending-approval gate getting in the way.
    @Test fun disallowedPathIsSkipped() {
        val dir = tmp.newFolder()
        val robots = "User-agent: *\nDisallow: /private/\nDisallow: /search\n"
        val d = SourcePolicy.checkDir(dir, "https://developer.android.com/private/page") { robots }
        assertFalse(d.allowed)
        assertTrue(d.reason.contains("robots.txt"))
    }

    @Test fun allowedPathPassesWhenRobotsPermitsIt() {
        val dir = tmp.newFolder()
        val robots = "User-agent: *\nDisallow: /private/\n"
        val d = SourcePolicy.checkDir(dir, "https://developer.android.com/blog/post-1") { robots }
        assertTrue(d.allowed)
    }

    @Test fun robotsIsFetchedOnceAndCachedFor24Hours() {
        val dir = tmp.newFolder()
        var fetches = 0
        val fetch: (String) -> String? = { fetches++; "User-agent: *\nDisallow: /x\n" }
        SourcePolicy.checkDir(dir, "https://developer.android.com/a", fetch)
        SourcePolicy.checkDir(dir, "https://developer.android.com/b", fetch)
        SourcePolicy.checkDir(dir, "https://developer.android.com/c", fetch)
        assertEquals("robots.txt for the same host should only be fetched once within the cache window", 1, fetches)
    }

    @Test fun blockedSiteIsNeverRetried() {
        val dir = tmp.newFolder()
        val url = "https://developer.android.com/article"
        assertFalse(SourcePolicy.isManualCheckDir(dir, url))
        // Simulate a captcha page coming back from a real fetch.
        SourcePolicy.reportFetchResultDir(dir, url, 200, "<html><body>Please complete the CAPTCHA to continue</body></html>")
        assertTrue(SourcePolicy.isManualCheckDir(dir, url))
        // Even though robots.txt would otherwise allow it, it must stay skipped from now on.
        val d = SourcePolicy.checkDir(dir, url) { "User-agent: *\n" }
        assertFalse(d.allowed)
        assertTrue(d.reason.contains("not retried"))
    }

    @Test fun http403And429CountAsBlocked() {
        assertTrue(SourcePolicy.looksBlocked(403, null))
        assertTrue(SourcePolicy.looksBlocked(429, null))
        assertFalse(SourcePolicy.looksBlocked(200, "ordinary article text, nothing unusual here"))
    }

    @Test fun loginWallIsDetectedAsBlocked() {
        assertTrue(SourcePolicy.looksBlocked(200, "<html>Please sign in to continue reading this article</html>"))
    }

    @Test fun seedAllowlistDomainsAreRecognizedButStillSubjectToRobots() {
        assertTrue(SourcePolicy.isSeedTrusted("https://developer.android.com/guide/foo"))
        assertTrue(SourcePolicy.isSeedTrusted("https://www.nvd.nist.gov/vuln/1"))
        assertFalse(SourcePolicy.isSeedTrusted("https://some-random-blog.example"))

        val dir = tmp.newFolder()
        // Even a trusted-list domain is skipped if ITS OWN robots.txt disallows the path.
        val d = SourcePolicy.checkDir(dir, "https://developer.android.com/private-draft") { "User-agent: *\nDisallow: /private-draft\n" }
        assertFalse(d.allowed)
    }

    @Test fun rateLimiterEnforcesAtLeastTwoSecondsBetweenRequestsToTheSameHost() {
        var slept = 0L
        SourcePolicy.waitForSlotHost("rate-test-host") { slept += it } // first call: no prior request, no wait
        assertEquals(0L, slept)
        SourcePolicy.waitForSlotHost("rate-test-host") { slept += it } // immediately again: must wait close to 2s
        assertTrue("expected a wait close to 2000ms, got $slept", slept in 1900..2000)
    }

    @Test fun everyDecisionIsLogged() {
        val dir = tmp.newFolder()
        // Same host -> one shared robots.txt body for both paths (it's cached per host, not per call).
        val robots = "User-agent: *\nDisallow: /blocked-path\n"
        SourcePolicy.checkDir(dir, "https://developer.android.com/ok") { robots }
        SourcePolicy.checkDir(dir, "https://developer.android.com/blocked-path") { robots }
        val log = SourcePolicy.logFile(dir).readText()
        assertTrue(log.contains("ALLOW") && log.contains("https://developer.android.com/ok"))
        assertTrue(log.contains("SKIP") && log.contains("https://developer.android.com/blocked-path"))
    }

    @Test fun parseDisallowOnlyHonorsTheWildcardUserAgentGroup() {
        val robots = "User-agent: BadBot\nDisallow: /everything\n\nUser-agent: *\nDisallow: /only-this\n"
        val rules = SourcePolicy.parseDisallow(robots)
        assertTrue(rules.contains("/only-this"))
        assertFalse(rules.contains("/everything"))
    }

    // ---------- a domain NOT on the trusted list: pending approval, never auto-read ----------

    @Test fun unknownDomainIsSkippedAndQueuedAsPendingNotAutoRead() {
        val dir = tmp.newFolder()
        val url = "https://some-new-blog.example/article"
        assertTrue(SourcePolicy.pendingDomainsDir(dir).isEmpty())
        val d = SourcePolicy.checkDir(dir, url) { "User-agent: *\n" } // robots.txt would allow it, but that's not reached
        assertFalse(d.allowed)
        assertTrue(d.reason.contains("pending"))
        val pending = SourcePolicy.pendingDomainsDir(dir)
        assertEquals(1, pending.size)
        assertEquals("some-new-blog.example", pending[0].domain)
        assertEquals(url, pending[0].url)
    }

    @Test fun sameUnknownDomainIsOnlyQueuedOnceNotOncePerUrl() {
        val dir = tmp.newFolder()
        SourcePolicy.checkDir(dir, "https://some-new-blog.example/one") { "User-agent: *\n" }
        SourcePolicy.checkDir(dir, "https://some-new-blog.example/two") { "User-agent: *\n" }
        assertEquals(1, SourcePolicy.pendingDomainsDir(dir).size)
    }

    @Test fun approvingAPendingDomainLetsItBeReadAfterwards() {
        val dir = tmp.newFolder()
        val url = "https://some-new-blog.example/article"
        SourcePolicy.checkDir(dir, url) { "User-agent: *\n" } // first sight: queued as pending, not read
        SourcePolicy.approveDomainDir(dir, "some-new-blog.example")
        val d = SourcePolicy.checkDir(dir, url) { "User-agent: *\n" }
        assertTrue(d.allowed)
    }

    @Test fun deniedDomainIsNeverReReadOrReQueued() {
        val dir = tmp.newFolder()
        val url = "https://some-new-blog.example/article"
        SourcePolicy.checkDir(dir, url) { "User-agent: *\n" }
        SourcePolicy.denyDomainDir(dir, "some-new-blog.example")
        val d = SourcePolicy.checkDir(dir, url) { "User-agent: *\n" }
        assertFalse(d.allowed)
        assertTrue(d.reason.contains("denied"))
        // A denied domain must not still show up in the pending list waiting to be asked about again.
        assertTrue(SourcePolicy.pendingDomainsDir(dir).none { it.domain == "some-new-blog.example" })
    }

    @Test fun approvedDomainStillHonorsItsOwnRobotsTxt() {
        val dir = tmp.newFolder()
        SourcePolicy.approveDomainDir(dir, "some-new-blog.example")
        val d = SourcePolicy.checkDir(dir, "https://some-new-blog.example/private") { "User-agent: *\nDisallow: /private\n" }
        assertFalse(d.allowed)
        assertTrue(d.reason.contains("robots.txt"))
    }
}
