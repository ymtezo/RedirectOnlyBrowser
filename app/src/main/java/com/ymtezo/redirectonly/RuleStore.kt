package com.ymtezo.redirectonly

import android.content.Context
import android.content.SharedPreferences

/** Persists user editable rules and toggles. */
class RuleStore(private val context: Context) {

    /** How aggressive the shipped rule set is. */
    enum class Strictness(val key: String, val rawRes: Int) {
        LOOSE("loose", R.raw.rules_loose),
        STANDARD("standard", R.raw.default_block_rules),
        STRICT("strict", R.raw.rules_strict);

        companion object {
            fun fromKey(key: String?): Strictness =
                entries.firstOrNull { it.key == key } ?: STANDARD
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences("redirectonly_prefs", Context.MODE_PRIVATE)

    /**
     * Selected preset. STANDARD by default: search engines and recommendation
     * feeds (YouTube home included) are blocked, single pieces of content such
     * as a YouTube watch page stay reachable.
     */
    var strictness: Strictness
        get() = Strictness.fromKey(prefs.getString(KEY_STRICTNESS, null))
        set(value) = prefs.edit().putString(KEY_STRICTNESS, value.key).apply()

    /** True when the rules were hand edited and no longer follow the preset. */
    val isCustomRules: Boolean
        get() = prefs.getString(KEY_BLOCK_RULES, null) != null

    var blockRulesText: String
        get() = prefs.getString(KEY_BLOCK_RULES, null) ?: presetRules(strictness)
        set(value) {
            // Storing rules identical to the preset keeps us on the preset,
            // so a later preset change is not silently ignored.
            if (value.trim() == presetRules(strictness).trim()) {
                prefs.edit().remove(KEY_BLOCK_RULES).apply()
            } else {
                prefs.edit().putString(KEY_BLOCK_RULES, value).apply()
            }
        }

    var cosmeticRulesText: String
        get() = prefs.getString(KEY_COSMETIC_RULES, null) ?: defaultCosmeticRules()
        set(value) = prefs.edit().putString(KEY_COSMETIC_RULES, value).apply()

    var javaScriptEnabled: Boolean
        get() = prefs.getBoolean(KEY_JS, true)
        set(value) = prefs.edit().putBoolean(KEY_JS, value).apply()

    var cosmeticEnabled: Boolean
        get() = prefs.getBoolean(KEY_COSMETIC, true)
        set(value) = prefs.edit().putBoolean(KEY_COSMETIC, value).apply()

    /** Try https first for plain http links, fall back to http on failure. */
    var upgradeHttp: Boolean
        get() = prefs.getBoolean(KEY_UPGRADE_HTTP, true)
        set(value) = prefs.edit().putBoolean(KEY_UPGRADE_HTTP, value).apply()

    /** Allow file:// and content:// URLs (off by default: local file exfiltration risk). */
    var allowLocalSchemes: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_SCHEMES, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCAL_SCHEMES, value).apply()

    /** Force-dark rendering for pages that do not ship their own dark theme. */
    var forceDark: Boolean
        get() = prefs.getBoolean(KEY_FORCE_DARK, true)
        set(value) = prefs.edit().putBoolean(KEY_FORCE_DARK, value).apply()

    /** Drop hand edits and go back to the current preset. */
    fun resetBlockRules() = prefs.edit().remove(KEY_BLOCK_RULES).apply()
    fun resetCosmeticRules() = prefs.edit().remove(KEY_COSMETIC_RULES).apply()

    fun blocker(): UrlBlocker = UrlBlocker(blockRulesText.lines())
    fun cosmetics(): CosmeticFilters = CosmeticFilters(cosmeticRulesText.lines())

    fun presetRules(strictness: Strictness): String = readRaw(strictness.rawRes)
    fun defaultCosmeticRules(): String = readRaw(R.raw.default_cosmetic_rules)

    private fun readRaw(resId: Int): String =
        context.resources.openRawResource(resId).bufferedReader().use { it.readText() }

    companion object {
        private const val KEY_STRICTNESS = "strictness"
        private const val KEY_BLOCK_RULES = "block_rules"
        private const val KEY_COSMETIC_RULES = "cosmetic_rules"
        private const val KEY_JS = "javascript_enabled"
        private const val KEY_COSMETIC = "cosmetic_enabled"
        private const val KEY_UPGRADE_HTTP = "upgrade_http"
        private const val KEY_LOCAL_SCHEMES = "allow_local_schemes"
        private const val KEY_FORCE_DARK = "force_dark"
    }
}
