package com.ymtezo.redirectonly

/**
 * Imports AdBlock Plus / uBlock Origin style filter lists by converting them
 * into this app's native rule syntax (see UrlBlocker / CosmeticFilters).
 *
 * Supported:
 *   ||domain^ ||domain^/path*  |https://x/y  plain substring  /regex/
 *   @@<any of the above>   host##css   ##global-css   hosts-file lines
 *
 * Approximations (documented, counted as warnings):
 *   - $script / $image / $third-party ... resource-type modifiers are not
 *     expressible: the converted rule blocks that URL pattern for *every*
 *     request type instead of only that type.
 *   - $domain= / $denyallow= on block rules: the domain restriction is
 *     dropped, so the rule applies on every site (wider blocking).
 *   - '^' separators are approximated by '*'.
 *
 * Rejected (skipped, not converted):
 *   - $badfilter, $redirect(-rule), $csp, $removeparam, $replace, $header,
 *     $method, $permissions, $referrerpolicy  — cannot be implemented.
 *   - exceptions (@@) carrying $domain=/resource-type restrictions — a
 *     widened exception would punch bigger holes than the list intended.
 *   - cosmetic exceptions (#@#), procedural/scriptlet filters
 *     (#?# / #$# / #%#, :has-text(), :xpath() ...), exclusion hosts (~host).
 */
object AbpConverter {

    data class Result(
        val blockRules: List<String>,
        val cosmeticRules: List<String>,
        /** lines that could not be represented at all */
        val skipped: List<String>,
        /** human readable notes about widened/approximated rules */
        val warnings: List<String>,
    )

    /** Modifiers that only narrow *which* request types match. We ignore them:
     * the converted rule matches every request type (wider, never narrower). */
    private val WIDENING_MODIFIERS = setOf(
        "third-party", "1p", "3p", "first-party", "script", "image",
        "stylesheet", "css", "media", "font", "xmlhttprequest", "xhr",
        "subdocument", "subdoc", "frame", "sub_frame", "websocket", "ping",
        "beacon", "other", "object", "object-subrequest", "document", "doc",
        "main_frame", "elemhide", "ehide", "generichide", "ghide",
        "genericblock", "specifichide", "shide", "popup", "popunder",
        "webrtc", "inline-script", "inline-font", "preload", "prefetch",
        "match-case", "important", "all", "urlblock", "jsinject",
        "cookie", "network", "empty", "noop", "mp4", "1x1", "strict3p",
    )

    /** Modifiers we cannot implement at all -> skip the line. */
    private val UNSUPPORTED_MODIFIER_PREFIXES = listOf(
        "redirect", "redirect-rule", "csp", "removeparam", "replace",
        "header", "method", "permissions", "referrerpolicy", "badfilter",
        "sitekey", "to", "from", "denyallow", "app", "protobuf",
    )

    /** uBlock-only procedural cosmetic operators we cannot express as CSS. */
    private val PROCEDURAL_SELECTOR_TOKENS = listOf(
        "has-text", "contains", "matches-css", "min-text-length",
        "watch-attr", "upward", ":xpath", ":remove", ":style(",
        ":if(", ":if-not(", ":others", "script:has", "script:contains",
    )

    private val COSMETIC_MARKERS = listOf("#@#", "#?#", "#$#", "#%#", "##")

    fun convert(input: String): Result = convert(input.lines())

    fun convert(lines: List<String>): Result {
        val block = LinkedHashSet<String>()
        val cosmetic = LinkedHashSet<String>()
        val skipped = mutableListOf<String>()
        val warnings = LinkedHashSet<String>()

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue
            // "# ..." comments (hosts files, hagezi) — but not "##css" / "#@#" etc.
            if (line.startsWith("#") && COSMETIC_MARKERS.none { line.startsWith(it) }) continue

            // --- cosmetic / element rules ---
            val cosmeticMarker = COSMETIC_MARKERS
                .firstOrNull { line.contains(it) }
            if (cosmeticMarker != null) {
                if (cosmeticMarker != "##") { skipped += line; continue }
                convertCosmetic(line, cosmetic, skipped)
                continue
            }

            // --- hosts-file style lines (hagezi / StevenBlack style) ---
            if (looksLikeHostsLine(line)) {
                hostsEntryHost(line)?.let { block += it }
                continue
            }

            // --- network rules ---
            var rule = line
            val isException = rule.startsWith("@@")
            if (isException) rule = rule.removePrefix("@@")

            // split off $modifiers
            var modifiers: List<String> = emptyList()
            val dollar = rule.indexOf('$')
            if (dollar >= 0) {
                modifiers = rule.substring(dollar + 1).split(',').map { it.trim().lowercase() }
                rule = rule.substring(0, dollar)
            }
            if (rule.isEmpty()) { skipped += line; continue }

            val names = modifiers.map { it.substringBefore('=') }
            if (names.any { n -> UNSUPPORTED_MODIFIER_PREFIXES.any { n == it || n.startsWith("$it=") } }) {
                skipped += line
                continue
            }
            val hasDomainRestriction = modifiers.any { it.startsWith("domain=") || it.startsWith("denyallow=") }
            val unknown = names.filter { it.isNotEmpty() && it !in WIDENING_MODIFIERS && !it.startsWith("domain") }
            if (isException && (hasDomainRestriction || modifiers.isNotEmpty())) {
                // Widening an exception weakens blocking -> skip rather than
                // punch a bigger hole than the list author intended.
                skipped += line
                continue
            }
            if (unknown.isNotEmpty()) { skipped += line; continue }
            if (hasDomainRestriction) {
                warnings += "\$domain=/denyallow restriction dropped -> applies on all sites"
            }
            if (modifiers.isNotEmpty() && !hasDomainRestriction) {
                warnings += "request-type modifiers (\$script, \$image...) dropped -> matches all request types"
            }

            when (val converted = convertNetworkPattern(rule)) {
                null -> skipped += line
                else -> block += (if (isException) "@@" else "") + converted
            }
        }

        return Result(block.toList(), cosmetic.toList(), skipped, warnings.toList())
    }

    // ---------------------------------------------------------------------

    private fun convertCosmetic(
        line: String,
        out: MutableSet<String>,
        skipped: MutableList<String>,
    ) {
        val idx = line.indexOf("##")
        val hostsPart = line.substring(0, idx).trim()
        val selector = line.substring(idx + 2).trim()
        if (selector.isEmpty()) { skipped += line; return }
        if (PROCEDURAL_SELECTOR_TOKENS.any { selector.contains(it) }) {
            skipped += line
            return
        }
        val hosts = if (hostsPart.isEmpty()) listOf("*")
        else hostsPart.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (hosts.any { it.startsWith("~") }) {
            // exclusion hosts cannot be expressed; hiding everywhere would
            // over-hide on the excluded sites.
            skipped += line
            return
        }
        hosts.forEach { out += "$it##$selector" }
    }

    /** True for `0.0.0.0 host`, `127.0.0.1 host`, `:: host` style lines. */
    private fun looksLikeHostsLine(line: String): Boolean {
        if (!line.contains(' ') && !line.contains('\t')) return false
        val first = line.substringBefore(' ').substringBefore('\t')
        return first == "0.0.0.0" || first == "127.0.0.1" || first == "::" ||
            first == "255.255.255.255" || first == "::1" || first == "fe80::1%lo0"
    }

    private fun hostsEntryHost(line: String): String? {
        val host = line.split(' ', '\t').filter { it.isNotEmpty() }.getOrNull(1)
            ?.substringBefore('#')?.trim()?.lowercase() ?: return null
        if (host.isEmpty() || host == "localhost" || host == "broadcasthost" ||
            host == "local" || host == "localhost.localdomain" ||
            host.endsWith(".lan") || !host.contains('.')
        ) return null
        return host
    }

    /**
     * ABP network pattern -> UrlBlocker glob/regex/host rule.
     * Returns null when the pattern cannot be represented safely.
     */
    private fun convertNetworkPattern(pattern: String): String? {
        var p = pattern
        if (p.isEmpty()) return null

        // raw regex: /expr/ (ABP regex filters) or /expr/$modifiers already cut
        if (p.length > 2 && p.startsWith("/") && p.endsWith("/")) return p

        // leading | = start anchor (our globs are anchored anyway) -> drop it;
        // || = domain anchor handled below.
        val domainAnchored = p.startsWith("||")
        val startAnchored = !domainAnchored && p.startsWith("|")
        if (domainAnchored) p = p.substring(2)
        else if (startAnchored) p = p.substring(1)

        // trailing | = end anchor -> our globs are end-anchored anyway.
        val endAnchored = p.endsWith("|")
        if (endAnchored) p = p.substring(0, p.length - 1)
        if (p.isEmpty() || p == "*") return null

        if (domainAnchored) {
            // p = host[^/rest...]   '^' is the ABP separator char
            val sep = p.indexOfFirst { it == '^' || it == '/' }
            val host = if (sep >= 0) p.substring(0, sep) else p
            var rest = if (sep >= 0) p.substring(sep) else ""
            if (rest.startsWith("^")) rest = rest.substring(1)
            rest = rest.replace("^", "*")
            if (host.isEmpty() || host == "*") return null
            return if (rest.isEmpty()) host           // bare host -> whole-site rule
            else "*://*.$host$rest${if (!endAnchored && !rest.endsWith("*")) "*" else ""}"
        }

        // plain substring / glob-ish pattern -> wrap so it matches anywhere;
        // a leading "|" keeps the match start-anchored instead.
        val any = p.replace("^", "*")
        if (startAnchored) {
            return if (endAnchored) any.trimEnd('*')
            else any.trim('*') + "*"
        }
        return if (endAnchored) "*" + any.trimEnd('*')
        else "*" + any.trim('*') + "*"
    }
}
