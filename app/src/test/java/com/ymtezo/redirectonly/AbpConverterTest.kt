package com.ymtezo.redirectonly

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AbpConverterTest {

    private fun convert(text: String) = AbpConverter.convert(text.trimIndent().lines())

    @Test
    fun domainAnchorBecomesWholeSiteRule() {
        val r = convert("||ads.example.com^")
        assertEquals(listOf("ads.example.com"), r.blockRules)
    }

    @Test
    fun domainAnchorWithPathKeepsPath() {
        val r = convert("||cdn.example.com/lib/ads.js*")
        assertEquals(listOf("*://*.cdn.example.com/lib/ads.js*"), r.blockRules)
    }

    @Test
    fun resourceTypeModifiersAreDroppedWithWarning() {
        val r = convert("||tracker.example.com^\$script")
        assertEquals(listOf("tracker.example.com"), r.blockRules)
        assertTrue(r.warnings.isNotEmpty())
    }

    @Test
    fun domainRestrictionOnBlockRuleIsDroppedWithWarning() {
        val r = convert("||ads.example.com^\$domain=foo.com|bar.com")
        assertEquals(listOf("ads.example.com"), r.blockRules)
        assertTrue(r.warnings.any { it.contains("domain") })
    }

    @Test
    fun exceptionWithRestrictionsIsSkipped() {
        // Widening an exception would weaken blocking beyond the list's intent.
        val r = convert("@@||tracker.example.com^\$domain=foo.com")
        assertTrue(r.blockRules.isEmpty())
        assertTrue(r.skipped.any { it.contains("tracker.example.com") })
    }

    @Test
    fun plainExceptionConverts() {
        val r = convert("@@||good.example.com^")
        assertEquals(listOf("@@good.example.com"), r.blockRules)
    }

    @Test
    fun unsupportedModifiersAreSkipped() {
        val r = convert(
            """
            ||a.example.com^${'$'}redirect=noopjs
            ||b.example.com^${'$'}csp=script-src 'none'
            ||c.example.com^${'$'}removeparam=utm_source
            ||d.example.com^${'$'}badfilter
            """
        )
        assertTrue(r.blockRules.isEmpty())
        assertEquals(4, r.skipped.size)
    }

    @Test
    fun genericCosmeticRuleGetsGlobalHost() {
        val r = convert("##.ad-banner")
        assertEquals(listOf("*##.ad-banner"), r.cosmeticRules)
    }

    @Test
    fun domainCosmeticRulePassesThrough() {
        val r = convert("example.com##.sponsor")
        assertEquals(listOf("example.com##.sponsor"), r.cosmeticRules)
    }

    @Test
    fun multiDomainCosmeticRuleSplits() {
        val r = convert("a.com,b.com##.ad")
        assertEquals(listOf("a.com##.ad", "b.com##.ad"), r.cosmeticRules)
    }

    @Test
    fun cosmeticExceptionsAndProceduralsAreSkipped() {
        val r = convert(
            """
            example.com#@#.ad
            example.com#?#div:-abp-has(.ad)
            example.com##div:has-text(Sponsored)
            example.com##div:xpath(//a)
            a.com,~b.a.com##.ad
            """
        )
        assertTrue(r.cosmeticRules.isEmpty())
        assertEquals(5, r.skipped.size)
    }

    @Test
    fun commentsAndHeadersAreIgnored() {
        val r = convert(
            """
            ! EasyList comment
            [Adblock Plus 2.0]
            ||ok.example.com^
            """
        )
        assertEquals(listOf("ok.example.com"), r.blockRules)
        assertTrue(r.skipped.isEmpty())
    }

    @Test
    fun hashCommentsAreIgnoredButCosmeticRulesAreNot() {
        val r = convert(
            """
            # hosts file comment
            #comment without space
            ##.global-ad
            0.0.0.0 ads.example.com
            """
        )
        assertEquals(listOf("ads.example.com"), r.blockRules)
        assertEquals(listOf("*##.global-ad"), r.cosmeticRules)
        assertTrue(r.skipped.isEmpty())
    }

    @Test
    fun hostsFileLinesBecomeHostRules() {
        val r = convert(
            """
            0.0.0.0 ads.example.com
            127.0.0.1 tracker.example.com
            0.0.0.0 localhost
            :: badhost.example.com
            """
        )
        assertEquals(
            listOf("ads.example.com", "tracker.example.com", "badhost.example.com"),
            r.blockRules
        )
    }

    @Test
    fun substringAndStartAnchorPatternsWrap() {
        val r = convert(
            """
            /banner_ad/
            |https://example.com/track|
            """
        )
        assertTrue(r.blockRules.any { it.contains("banner_ad") })
        assertEquals("https://example.com/track", r.blockRules.last())
    }

    @Test
    fun separatorCharApproximatesToWildcard() {
        val r = convert("||example.com^*.php")
        assertEquals(listOf("*://*.example.com*.php*"), r.blockRules)
    }

    @Test
    fun convertedRulesActuallyBlock() {
        val r = convert(
            """
            ||doubleclick.net^
            ||connect.facebook.net^
            @@||allowed.example.org^
            """
        )
        val blocker = UrlBlocker(r.blockRules)
        assertTrue(blocker.isBlocked("https://ad.doubleclick.net/ddm/track.js"))
        assertTrue(blocker.isBlocked("https://connect.facebook.net/en_US/fbevents.js"))
        assertFalse(blocker.isBlocked("https://allowed.example.org/page"))
        assertFalse(blocker.isBlocked("https://notads.example.com/"))
    }

    @Test
    fun duplicateLinesDeduplicate() {
        val r = convert(
            """
            ||dup.example.com^
            ||dup.example.com^
            """
        )
        assertEquals(1, r.blockRules.size)
    }
}
