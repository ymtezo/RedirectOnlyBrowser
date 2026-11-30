package com.ymtezo.redirectonly

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlBlockerTest {

    private val blocker = UrlBlocker(
        """
        # comment
        *://*.google.*/search*
        example.com
        *://*.youtube.com/
        *://*.youtube.com/feed/*
        @@*://*.youtube.com/watch*
        /^https?://blocked\.test/.*$/
        """.trimIndent().lines()
    )

    @Test
    fun blocksSearchEnginePaths() {
        assertTrue(blocker.isBlocked("https://www.google.com/search?q=cats"))
        assertTrue(blocker.isBlocked("http://www.google.co.jp/search?q=cats"))
        assertTrue(blocker.isBlocked("https://google.com/search?q=cats"))
    }

    @Test
    fun allowsNonSearchPathsOnSameHost() {
        assertFalse(blocker.isBlocked("https://www.google.com/maps"))
    }

    @Test
    fun bareHostBlocksWholeSiteAnyScheme() {
        assertTrue(blocker.isBlocked("https://example.com"))
        assertTrue(blocker.isBlocked("https://www.example.com/page"))
        assertTrue(blocker.isBlocked("http://example.com/page?x=1"))
        assertTrue(blocker.isBlocked("ftp://example.com/file.txt"))
        assertFalse(blocker.isBlocked("https://notexample.org/"))
    }

    @Test
    fun exceptionRuleWinsOverBlockRule() {
        assertTrue(blocker.isBlocked("https://www.youtube.com/"))
        assertTrue(blocker.isBlocked("https://m.youtube.com/feed/trending"))
        assertFalse(blocker.isBlocked("https://www.youtube.com/watch?v=abc123"))
    }

    @Test
    fun regexRulesAreSupported() {
        assertTrue(blocker.isBlocked("https://blocked.test/anything"))
        assertFalse(blocker.isBlocked("https://allowed.test/anything"))
    }

    @Test
    fun reportsMatchingRuleSource() {
        assertEquals("example.com", blocker.matchingRule("https://example.com/x")?.source)
    }

    @Test
    fun commentsAndBlankLinesAreIgnored() {
        assertEquals(6, blocker.rules.size)
    }
}
