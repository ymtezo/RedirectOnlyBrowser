package com.ymtezo.redirectonly

// Pattern based URL blocker.
//
// Rule syntax (one rule per line, "#" starts a comment):
//   *://*.google.com/search*    glob over the whole URL ("*" = any characters)
//   example.com                 bare host, expands to a whole-site rule
//   @@<pattern>                 exception (allow) rule, wins over block rules
//   /regex/                     raw regular expression over the whole URL
//
// Matching is case insensitive and applied to the full URL, so the same rules
// work for http://, https://, ftp:// and any other scheme.
//
// NOTE: block comments are avoided in this file on purpose, because Kotlin
// nests block comments and rule examples contain "/*" sequences.
class UrlBlocker(rules: List<String>) {

    data class Rule(val source: String, val regex: Regex, val isException: Boolean)

    val rules: List<Rule> = rules.mapNotNull { parse(it) }

    private val blockRules = this.rules.filter { !it.isException }
    private val exceptionRules = this.rules.filter { it.isException }

    /** Returns the matching block rule, or null when the url is allowed. */
    fun matchingRule(url: String): Rule? {
        if (url.isBlank()) return null
        if (exceptionRules.any { it.regex.containsMatchIn(url) }) return null
        return blockRules.firstOrNull { it.regex.containsMatchIn(url) }
    }

    fun isBlocked(url: String): Boolean = matchingRule(url) != null

    companion object {
        fun parse(rawLine: String): Rule? {
            var line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) return null

            val isException = line.startsWith("@@")
            if (isException) line = line.removePrefix("@@").trim()
            if (line.isEmpty()) return null

            val regex = if (line.length > 2 && line.startsWith("/") && line.endsWith("/")) {
                runCatching { Regex(line.substring(1, line.length - 1), RegexOption.IGNORE_CASE) }
                    .getOrNull() ?: return null
            } else {
                val pattern = if (looksLikeBareHost(line)) "*://*." + line + "/*" else line
                Regex("^" + globToRegex(pattern) + "$", RegexOption.IGNORE_CASE)
            }
            return Rule(rawLine.trim(), regex, isException)
        }

        private fun looksLikeBareHost(line: String): Boolean =
            !line.contains("*") && !line.contains("/") && !line.contains(":") && line.contains(".")

        /**
         * Glob -> regex. `*` matches any run of characters. Everything else is
         * quoted. A trailing slash-star also matches the bare origin
         * and a host starting with `*.` also matches the apex domain.
         */
        internal fun globToRegex(glob: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < glob.length) {
                val c = glob[i]
                when {
                    // "://*." also matches the apex domain (no subdomain)
                    glob.startsWith("://*.", i) -> {
                        sb.append(Regex.escape("://")).append("(?:[^/]*\\.)?")
                        i += 5
                        continue
                    }
                    // trailing "/*" makes the path optional
                    c == '/' && i == glob.length - 2 && glob[i + 1] == '*' -> {
                        sb.append("(?:/.*)?")
                        i += 2
                        continue
                    }
                    // trailing "/" also matches the origin without it
                    c == '/' && i == glob.length - 1 -> {
                        sb.append("/?")
                        i++
                        continue
                    }
                    c == '*' -> sb.append(".*")
                    else -> sb.append(Regex.escape(c.toString()))
                }
                i++
            }
            return sb.toString()
        }
    }
}
