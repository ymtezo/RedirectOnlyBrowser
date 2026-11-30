package com.ymtezo.redirectonly

import android.net.Uri

/**
 * "Cosmetic" rules that hide recommendation widgets on pages that are otherwise
 * allowed (e.g. the related-videos rail on a YouTube watch page).
 *
 * Rule syntax: `<host-glob>##<css selector list>`
 */
class CosmeticFilters(rules: List<String>) {

    private data class Rule(val hostRegex: Regex, val selectors: String)

    private val parsed: List<Rule> = rules.mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) return@mapNotNull null
        val idx = trimmed.indexOf("##")
        if (idx <= 0) return@mapNotNull null
        val host = trimmed.substring(0, idx).trim()
        val selectors = trimmed.substring(idx + 2).trim()
        if (selectors.isEmpty()) return@mapNotNull null
        Rule(
            Regex("^" + UrlBlocker.globToRegex(host) + "$", RegexOption.IGNORE_CASE),
            selectors
        )
    }

    fun selectorsFor(url: String): List<String> {
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return emptyList()
        return parsed.filter { it.hostRegex.matches(host) }.map { it.selectors }
    }

    /** JS that hides every matching selector, also for content added later. */
    fun injectionScript(url: String): String? {
        val selectors = selectorsFor(url)
        if (selectors.isEmpty()) return null
        val css = selectors.joinToString(", ") { it } + " { display: none !important; }"
        val escaped = css.replace("\\", "\\\\").replace("'", "\\'")
        return "(function(){var id='__redirectonly_cosmetic__';" +
            "if(document.getElementById(id))return;" +
            "var s=document.createElement('style');s.id=id;s.textContent='" + escaped + "';" +
            "(document.head||document.documentElement).appendChild(s);})();"
    }
}
