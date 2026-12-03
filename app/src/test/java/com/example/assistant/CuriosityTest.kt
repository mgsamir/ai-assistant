package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Curiosity.videoInfo() does real network I/O (fetches the watch page), so these tests target its
 * pure, network-free parsing helpers instead: parseVideoInfo (extracts channel id/name/description
 * from a watch page's embedded JSON) and unescapeYoutubeJsonString. No transcript/audio/video-frame
 * parsing exists anywhere here -- only the video's own published title/description text.
 */
class CuriosityTest {
    private fun watchPageHtml(channelId: String = "UCsBjURrPoezykLs9EqgamOA", ownerName: String = "Fireship",
                               shortDescription: String? = "Line one.\\nLine two with \\\"quotes\\\" and a slash\\/test \\u0026 more.") =
        "{\"videoDetails\":{\"channelId\":\"$channelId\"},\"microformat\":{\"playerMicroformatRenderer\":{" +
            "\"ownerChannelName\":\"$ownerName\"" +
            (if (shortDescription != null) ",\"shortDescription\":\"$shortDescription\"" else "") +
            "}}}"

    @Test fun parsesChannelIdNameAndDescriptionFromWatchPageJson() {
        val info = Curiosity.parseVideoInfo(watchPageHtml())
        assertEquals("UCsBjURrPoezykLs9EqgamOA", info.channelId)
        assertEquals("Fireship", info.channelName)
        assertEquals("Line one.\nLine two with \"quotes\" and a slash/test & more.", info.description)
    }

    @Test fun missingShortDescriptionGivesAnEmptyDescriptionNotACrash() {
        val info = Curiosity.parseVideoInfo(watchPageHtml(shortDescription = null))
        assertEquals("", info.description)
    }

    @Test fun missingChannelIdGivesNullIdAndADefaultChannelName() {
        val html = "{\"microformat\":{\"playerMicroformatRenderer\":{\"shortDescription\":\"hi\"}}}"
        val info = Curiosity.parseVideoInfo(html)
        assertNull(info.channelId)
        assertEquals("YouTube channel", info.channelName)
    }

    @Test fun unescapeHandlesNewlinesQuotesAmpersandsAndSlashes() {
        val raw = "a\\nb \\\"quoted\\\" c\\/d \\u0026 e"
        assertEquals("a\nb \"quoted\" c/d & e", Curiosity.unescapeYoutubeJsonString(raw))
    }

    @Test fun descriptionExtractionStopsAtTheFirstUnescapedClosingQuote() {
        val html = watchPageHtml(shortDescription = "Short desc.") + "\"nextField\":\"should not be included\""
        val info = Curiosity.parseVideoInfo(html)
        assertEquals("Short desc.", info.description)
        assertTrue(!info.description.contains("nextField"))
    }
}
