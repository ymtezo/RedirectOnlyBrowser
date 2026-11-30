package com.ymtezo.redirectonly

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Each shipped preset must behave the way the settings screen advertises. */
class PresetRulesTest {

    private fun blocker(name: String) =
        UrlBlocker(File("src/main/res/raw/$name.txt").readLines())

    private val loose = blocker("rules_loose")
    private val standard = blocker("default_block_rules")
    private val strict = blocker("rules_strict")

    private val searchUrls = listOf(
        "https://www.google.com/search?q=test",
        "https://duckduckgo.com/?q=test",
        "https://www.youtube.com/results?search_query=test"
    )
    private val feedUrls = listOf(
        "https://www.youtube.com/",
        "https://www.youtube.com/shorts/abcdef",
        "https://x.com/home",
        "https://www.tiktok.com/foryou"
    )
    private val contentUrls = listOf(
        "https://www.youtube.com/watch?v=abc",
        "https://www.reddit.com/r/android/comments/abc/title/"
    )

    @Test
    fun everyPresetBlocksSearchEngines() {
        searchUrls.forEach {
            assertTrue("loose: $it", loose.isBlocked(it))
            assertTrue("standard: $it", standard.isBlocked(it))
            assertTrue("strict: $it", strict.isBlocked(it))
        }
    }

    @Test
    fun loosePresetLeavesFeedsAlone() {
        feedUrls.forEach { assertFalse(it, loose.isBlocked(it)) }
        contentUrls.forEach { assertFalse(it, loose.isBlocked(it)) }
    }

    @Test
    fun standardPresetBlocksFeedsButKeepsSingleContent() {
        feedUrls.forEach { assertTrue(it, standard.isBlocked(it)) }
        contentUrls.forEach { assertFalse(it, standard.isBlocked(it)) }
    }

    @Test
    fun strictPresetBlocksWholeSites() {
        (feedUrls + contentUrls).forEach { assertTrue(it, strict.isBlocked(it)) }
        assertTrue(strict.isBlocked("https://youtu.be/abc"))
        assertTrue(strict.isBlocked("https://www.instagram.com/p/abc/"))
    }

    @Test
    fun everyPresetKeepsOrdinaryLinksWorking() {
        listOf(
            "https://ja.wikipedia.org/wiki/Android",
            "https://github.com/ymtezo/RedirectOnlyBrowser",
            "http://neverssl.com/",
            "https://docs.google.com/document/d/123/edit",
            "https://maps.google.com/maps?q=osaka"
        ).forEach {
            assertFalse("loose: $it", loose.isBlocked(it))
            assertFalse("standard: $it", standard.isBlocked(it))
            assertFalse("strict: $it", strict.isBlocked(it))
        }
    }
}
