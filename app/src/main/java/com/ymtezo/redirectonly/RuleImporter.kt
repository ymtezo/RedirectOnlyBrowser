package com.ymtezo.redirectonly

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// Imports an external rule list (pasted text, a picked file or an https URL)
// into the block / hide rule editors.
//
// Two input formats are recognised automatically:
//   PLAIN  - this app's own rule syntax, same as rules_*.txt (# comments,
//            globs, bare hosts, @@exceptions, /regex/)
//   ABP    - Adblock Plus / uBlock filter lists (EasyList, AdGuard, hosts
//            files...), converted with AbpConverter
//
// Imported rules go into a marked section of the editor text. Importing the
// same source again replaces that section instead of stacking duplicates, and
// hand edits outside the section are left untouched. Saving the editor then
// stores the text as custom rules, exactly like a manual edit.
object RuleImporter {

    enum class Format { PLAIN, ABP }

    data class Result(
        val format: Format,
        val blockRules: List<String>,
        val cosmeticRules: List<String>,
        val skipped: List<String>,
        val warnings: List<String>,
    )

    /** Hard cap for downloaded / picked lists, so a huge file cannot freeze the editor. */
    const val MAX_IMPORT_BYTES = 4 * 1024 * 1024

    private val COSMETIC_MARKERS = listOf("##", "#@#", "#?#", "#$#", "#%#")
    private val HOSTS_PREFIXES = listOf("0.0.0.0 ", "127.0.0.1 ", ":: ", "::1 ", "0.0.0.0\t", "127.0.0.1\t")

    fun detectFormat(text: String): Format {
        var abp = 0
        var plain = 0
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("[Adblock", ignoreCase = true) ||
                    line.startsWith("[uBlock", ignoreCase = true) ||
                    line.startsWith("[AdGuard", ignoreCase = true) -> return Format.ABP
                line.startsWith("!") -> abp++
                COSMETIC_MARKERS.any { line.contains(it) } -> abp++
                line.startsWith("#") -> plain++
                line.startsWith("||") || line.startsWith("@@||") || line.startsWith("|") -> abp++
                HOSTS_PREFIXES.any { line.startsWith(it) } -> abp++
                line.contains("://*") || line.startsWith("*://") || line.startsWith("@@*") -> plain++
                isAbpModifierLine(line) -> abp++
                line.contains('^') && !isRegex(line) -> abp++
            }
        }
        // Lines valid in both syntaxes (bare hosts, /regex/) count for neither;
        // a pure domain list therefore stays PLAIN, where a bare host means
        // "the whole site" -- which is what domain lists intend.
        return if (abp > plain) Format.ABP else Format.PLAIN
    }

    fun convert(text: String): Result = when (detectFormat(text)) {
        Format.ABP -> AbpConverter.convert(text).let {
            Result(Format.ABP, it.blockRules, it.cosmeticRules, it.skipped, it.warnings)
        }
        Format.PLAIN -> convertPlain(text)
    }

    private fun convertPlain(text: String): Result {
        val block = LinkedHashSet<String>()
        val skipped = mutableListOf<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            if (UrlBlocker.parse(line) != null) block += line else skipped += line
        }
        return Result(Format.PLAIN, block.toList(), emptyList(), skipped, emptyList())
    }

    /**
     * Writes [rules] into [existing] as the section for [source]. A previous
     * section for the same source is replaced in place; rules that already
     * exist elsewhere in the text are not repeated.
     */
    fun mergeSection(existing: String, source: String, rules: List<String>): String {
        val begin = "# --- imported: $source ---"
        val end = "# --- end imported: $source ---"
        val lines = existing.lines()
        val start = lines.indexOfFirst { it.trim() == begin }
        val stop = if (start >= 0) lines.drop(start + 1).indexOfFirst { it.trim() == end }
            .let { if (it >= 0) start + 1 + it else -1 } else -1
        val before: List<String>
        val after: List<String>
        if (start >= 0 && stop >= 0) {
            before = lines.subList(0, start)
            after = lines.subList(stop + 1, lines.size)
        } else {
            before = lines
            after = emptyList()
        }
        val outside = (before + after).map { it.trim() }.toSet()
        val fresh = rules.map { it.trim() }.filter { it.isNotEmpty() && it !in outside }.distinct()
        if (fresh.isEmpty()) return (before + after).joinToString("\n").trimEnd()
        val section = listOf(begin) + fresh + end
        val head = before.joinToString("\n").trimEnd()
        val tail = after.joinToString("\n").trim()
        return buildString {
            if (head.isNotEmpty()) append(head).append("\n\n")
            append(section.joinToString("\n"))
            if (tail.isNotEmpty()) append("\n\n").append(tail)
        }
    }

    /** Only plain https downloads are accepted: no http, file:, content: or javascript:. */
    fun isAllowedUrl(url: String): Boolean {
        val u = runCatching { URL(url.trim()) }.getOrNull() ?: return false
        return u.protocol.equals("https", ignoreCase = true) && !u.host.isNullOrEmpty()
    }

    /** Blocking download; call off the main thread. */
    @Throws(IOException::class)
    fun download(url: String): String {
        require(isAllowedUrl(url)) { "only https:// URLs can be imported" }
        val conn = URL(url.trim()).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "text/plain, */*")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            // HttpURLConnection does not follow https -> http redirects, but
            // check the final URL anyway.
            if (!conn.url.protocol.equals("https", ignoreCase = true)) {
                throw IOException("redirected away from https")
            }
            return conn.inputStream.use { readCapped(it) }
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    fun readCapped(input: java.io.InputStream): String {
        val bytes = input.readNBytesCompat(MAX_IMPORT_BYTES + 1)
        if (bytes.size > MAX_IMPORT_BYTES) throw IOException("list is larger than ${MAX_IMPORT_BYTES / 1024 / 1024} MB")
        return bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun isRegex(line: String): Boolean {
        val l = line.removePrefix("@@")
        return l.length > 2 && l.startsWith("/") && l.endsWith("/")
    }

    private fun isAbpModifierLine(line: String): Boolean {
        if (isRegex(line)) return false
        val dollar = line.lastIndexOf('$')
        if (dollar <= 0 || dollar == line.length - 1) return false
        val mods = line.substring(dollar + 1)
        return mods.all { it.isLetterOrDigit() || it in "-_,=|~.*:" }
    }
}
