package com.ymtezo.redirectonly

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

class RuleImporterTest {

    @Test
    fun shippedPresetsAreDetectedAsPlain() {
        listOf("rules_loose", "default_block_rules", "rules_strict").forEach {
            val text = File("src/main/res/raw/$it.txt").readText()
            assertEquals(it, RuleImporter.Format.PLAIN, RuleImporter.detectFormat(text))
        }
    }

    @Test
    fun presetImportKeepsEveryRuleUnchanged() {
        val text = File("src/main/res/raw/default_block_rules.txt").readText()
        val r = RuleImporter.convert(text)
        val expected = text.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }.distinct()
        assertEquals(expected, r.blockRules)
        assertTrue(r.skipped.isEmpty())
        assertTrue(r.cosmeticRules.isEmpty())
    }

    @Test
    fun easyListStyleIsDetectedAsAbpAndConverted() {
        val text = """
            [Adblock Plus 2.0]
            ! Title: EasyList sample
            ||doubleclick.net^
            ||tracker.example.com^${'$'}third-party
            @@||allowed.example.org^
            example.com##.ad-banner
        """.trimIndent()
        assertEquals(RuleImporter.Format.ABP, RuleImporter.detectFormat(text))
        val r = RuleImporter.convert(text)
        assertEquals(listOf("doubleclick.net", "tracker.example.com", "@@allowed.example.org"), r.blockRules)
        assertEquals(listOf("example.com##.ad-banner"), r.cosmeticRules)
    }

    @Test
    fun abpListWithoutHeaderIsStillDetected() {
        val text = """
            ! comment
            ||ads.example.com^
            ||cdn.example.net/ads/*
        """.trimIndent()
        assertEquals(RuleImporter.Format.ABP, RuleImporter.detectFormat(text))
    }

    @Test
    fun hostsFileIsDetectedAsAbpAndCommentsAreIgnored() {
        val text = """
            # Title: StevenBlack hosts
            # Date: today
            0.0.0.0 ads.example.com
            0.0.0.0 tracker.example.com
            0.0.0.0 pixel.example.com
        """.trimIndent()
        assertEquals(RuleImporter.Format.ABP, RuleImporter.detectFormat(text))
        val r = RuleImporter.convert(text)
        assertEquals(listOf("ads.example.com", "tracker.example.com", "pixel.example.com"), r.blockRules)
        assertTrue(r.skipped.isEmpty())
    }

    @Test
    fun bareDomainListStaysPlainSoHostsBlockWholeSite() {
        val text = "# my list\nnews.example.com\nfeed.example.org\n"
        assertEquals(RuleImporter.Format.PLAIN, RuleImporter.detectFormat(text))
        val blocker = UrlBlocker(RuleImporter.convert(text).blockRules)
        assertTrue(blocker.isBlocked("https://news.example.com/top"))
        assertTrue(blocker.isBlocked("https://m.feed.example.org/"))
    }

    @Test
    fun plainRulesWithExceptionsAndRegexWork() {
        val text = """
            # custom
            *://*.video.example/*
            @@*://*.video.example/watch*
            /^https?://re\.example/.*$/
        """.trimIndent()
        val r = RuleImporter.convert(text)
        assertEquals(RuleImporter.Format.PLAIN, r.format)
        val blocker = UrlBlocker(r.blockRules)
        assertTrue(blocker.isBlocked("https://www.video.example/home"))
        assertFalse(blocker.isBlocked("https://www.video.example/watch?v=1"))
        assertTrue(blocker.isBlocked("https://re.example/x"))
    }

    @Test
    fun mergeAppendsSectionAfterHandEdits() {
        val existing = "# my rules\nmine.example.com"
        val merged = RuleImporter.mergeSection(existing, "https://l.example/a.txt", listOf("a.example.com", "b.example.com"))
        assertEquals(
            """
            # my rules
            mine.example.com

            # --- imported: https://l.example/a.txt ---
            a.example.com
            b.example.com
            # --- end imported: https://l.example/a.txt ---
            """.trimIndent(),
            merged
        )
        // the merged text is still a valid rule list
        val blocker = UrlBlocker(merged.lines())
        assertTrue(blocker.isBlocked("https://mine.example.com/"))
        assertTrue(blocker.isBlocked("https://a.example.com/"))
    }

    @Test
    fun reimportingSameSourceReplacesItsSectionOnly() {
        val src = "https://l.example/a.txt"
        val first = RuleImporter.mergeSection("mine.example.com", src, listOf("old.example.com"))
        val handEdited = "$first\nlater.example.com"
        val second = RuleImporter.mergeSection(handEdited, src, listOf("new.example.com"))
        assertFalse(second.contains("old.example.com"))
        assertTrue(second.contains("new.example.com"))
        assertTrue(second.contains("mine.example.com"))
        assertTrue(second.contains("later.example.com"))
        assertEquals(1, Regex("# --- imported: ").findAll(second).count())
    }

    @Test
    fun reimportWithNoRulesForCategoryDropsStaleSection() {
        val src = "https://l.example/a.txt"
        val first = RuleImporter.mergeSection("mine.example.com##.x", src, listOf("example.com##.stale"))
        val second = RuleImporter.mergeSection(first, src, emptyList())
        assertEquals("mine.example.com##.x", second)
    }

    @Test
    fun mergeSkipsRulesAlreadyPresentOutsideSection() {
        val merged = RuleImporter.mergeSection("dup.example.com", "src", listOf("dup.example.com", "new.example.com"))
        assertEquals(1, Regex("dup\\.example\\.com").findAll(merged).count())
        assertTrue(merged.contains("new.example.com"))
        assertEquals("dup.example.com", RuleImporter.mergeSection("dup.example.com", "src", listOf("dup.example.com")))
    }

    @Test
    fun onlyHttpsUrlsAreAllowed() {
        assertTrue(RuleImporter.isAllowedUrl("https://easylist.to/easylist/easylist.txt"))
        assertFalse(RuleImporter.isAllowedUrl("http://easylist.to/easylist/easylist.txt"))
        assertFalse(RuleImporter.isAllowedUrl("file:///sdcard/list.txt"))
        assertFalse(RuleImporter.isAllowedUrl("javascript:alert(1)"))
        assertFalse(RuleImporter.isAllowedUrl("not a url"))
    }

    @Test
    fun readCappedStripsBomAndRejectsOversizedInput() {
        val bom = "\uFEFF||a.example.com^".toByteArray(Charsets.UTF_8)
        assertEquals("||a.example.com^", RuleImporter.readCapped(ByteArrayInputStream(bom)))
        val huge = ByteArray(RuleImporter.MAX_IMPORT_BYTES + 1)
        try {
            RuleImporter.readCapped(ByteArrayInputStream(huge))
            throw AssertionError("expected IOException")
        } catch (_: IOException) {
        }
    }
}
