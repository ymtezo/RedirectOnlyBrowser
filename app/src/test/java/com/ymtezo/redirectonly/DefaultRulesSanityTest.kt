package com.ymtezo.redirectonly

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shipped default rules must block the obvious distraction surfaces while
 * leaving normal links from other apps working.
 */
class DefaultRulesSanityTest {

    private val blocker: UrlBlocker by lazy {
        val file = File("src/main/res/raw/default_block_rules.txt")
        UrlBlocker(file.readLines())
    }

    @Test
    fun blocksSearchEngines() {
        listOf(
            "https://www.google.com/search?q=test",
            "https://www.bing.com/search?q=test",
            "https://duckduckgo.com/?q=test",
            "https://search.yahoo.co.jp/search?p=test",
            "https://www.youtube.com/results?search_query=test"
        ).forEach { assertTrue(it, blocker.isBlocked(it)) }
    }

    @Test
    fun blocksRecommendationFeeds() {
        listOf(
            "https://www.youtube.com/",
            "https://m.youtube.com/feed/trending",
            "https://www.youtube.com/shorts/abcdef",
            "https://www.tiktok.com/foryou",
            "https://x.com/home",
            "https://www.instagram.com/explore/tags/cats/",
            "https://news.google.com/topstories"
        ).forEach { assertTrue(it, blocker.isBlocked(it)) }
    }

    @Test
    fun keepsSingleContentLinksWorking() {
        listOf(
            "https://www.youtube.com/watch?v=abc",
            "https://youtu.be/abc",
            "https://docs.google.com/document/d/123/edit",
            "https://maps.google.com/maps?q=osaka",
            "https://www.reddit.com/r/android/comments/abc/title/",
            "https://github.com/ymtezo/RedirectOnlyBrowser",
            "http://neverssl.com/",
            "https://ja.wikipedia.org/wiki/Android"
        ).forEach { assertFalse(it, blocker.isBlocked(it)) }
    }
}
