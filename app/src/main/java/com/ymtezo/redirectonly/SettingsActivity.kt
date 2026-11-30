package com.ymtezo.redirectonly

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Settings. Reachable from the browser overflow menu or over adb:
 *   adb shell am start -a android.intent.action.VIEW -d "redirectonly://settings"
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var store: RuleStore
    private lateinit var strictnessGroup: RadioGroup
    private lateinit var strictnessHint: TextView
    private lateinit var blockRules: EditText
    private lateinit var cosmeticRules: EditText
    private lateinit var jsToggle: CheckBox
    private lateinit var cosmeticToggle: CheckBox
    private lateinit var upgradeToggle: CheckBox
    private lateinit var localToggle: CheckBox
    private lateinit var darkToggle: CheckBox
    private val mainHandler = Handler(Looper.getMainLooper())

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFromFile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        store = RuleStore(this)

        strictnessGroup = findViewById(R.id.strictness_group)
        strictnessHint = findViewById(R.id.strictness_hint)
        blockRules = findViewById(R.id.block_rules)
        cosmeticRules = findViewById(R.id.cosmetic_rules)
        jsToggle = findViewById(R.id.toggle_js)
        cosmeticToggle = findViewById(R.id.toggle_cosmetic)
        upgradeToggle = findViewById(R.id.toggle_upgrade_http)
        localToggle = findViewById(R.id.toggle_local_schemes)
        darkToggle = findViewById(R.id.toggle_force_dark)

        strictnessGroup.check(radioIdFor(store.strictness))
        strictnessGroup.setOnCheckedChangeListener { _, id ->
            // Switching preset replaces the editor content with that preset.
            val selected = strictnessFor(id)
            blockRules.setText(store.presetRules(selected))
            updateHint(selected, customized = false)
        }

        blockRules.setText(store.blockRulesText)
        cosmeticRules.setText(store.cosmeticRulesText)
        jsToggle.isChecked = store.javaScriptEnabled
        cosmeticToggle.isChecked = store.cosmeticEnabled
        upgradeToggle.isChecked = store.upgradeHttp
        localToggle.isChecked = store.allowLocalSchemes
        darkToggle.isChecked = store.forceDark
        updateHint(store.strictness, store.isCustomRules)

        findViewById<Button>(R.id.button_import).setOnClickListener { importPasted() }
        findViewById<Button>(R.id.button_import_url).setOnClickListener { importFromUrl() }
        findViewById<Button>(R.id.button_import_file).setOnClickListener {
            pickFile.launch(arrayOf("text/*", "application/octet-stream"))
        }
        findViewById<Button>(R.id.button_save).setOnClickListener { save() }
        findViewById<Button>(R.id.button_reset).setOnClickListener {
            store.resetBlockRules()
            store.resetCosmeticRules()
            blockRules.setText(store.blockRulesText)
            cosmeticRules.setText(store.cosmeticRulesText)
            updateHint(store.strictness, customized = false)
            Toast.makeText(this, getString(R.string.rules_reset), Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.button_clear_data).setOnClickListener { confirmClearData() }
    }

    private fun importPasted() {
        val field = findViewById<EditText>(R.id.import_rules)
        val input = field.text.toString()
        if (input.isBlank()) return
        // Each paste is its own source, so a second paste does not replace the first.
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        if (applyImport(getString(R.string.import_source_pasted, stamp), input)) field.setText("")
    }

    private fun importFromUrl() {
        val field = findViewById<EditText>(R.id.import_url)
        val url = field.text.toString().trim()
        if (!RuleImporter.isAllowedUrl(url)) {
            toast(getString(R.string.import_bad_url))
            return
        }
        toast(getString(R.string.import_downloading, url))
        Thread {
            val text = runCatching { RuleImporter.download(url) }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                text.onSuccess { applyImport(url, it) }
                    .onFailure { toast(getString(R.string.import_failed, it.message ?: it.javaClass.simpleName)) }
            }
        }.start()
    }

    private fun importFromFile(uri: Uri) {
        // The display name is stable; the document id in the URI is not
        // (Downloads may hand out raw:/path first and msf:<id> later).
        val name = "file: " + (displayName(uri) ?: uri.lastPathSegment ?: uri.toString())
        Thread {
            val text = runCatching {
                contentResolver.openInputStream(uri)?.use { RuleImporter.readCapped(it) }
                    ?: throw java.io.IOException("cannot open file")
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                text.onSuccess { applyImport(name, it) }
                    .onFailure { toast(getString(R.string.import_failed, it.message ?: it.javaClass.simpleName)) }
            }
        }.start()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Detect the format, convert and merge into the editors. Returns false when nothing was usable. */
    private fun applyImport(source: String, text: String): Boolean {
        val result = RuleImporter.convert(text)
        if (result.blockRules.isEmpty() && result.cosmeticRules.isEmpty()) {
            toast(getString(R.string.import_nothing))
            return false
        }
        // Merge both editors even when one category is empty, so a re-import
        // also drops the stale section of rules the source no longer ships.
        val oldBlock = blockRules.text.toString()
        val newBlock = RuleImporter.mergeSection(oldBlock, source, result.blockRules)
        if (newBlock != oldBlock) {
            blockRules.setText(newBlock)
            updateHint(strictnessFor(strictnessGroup.checkedRadioButtonId), customized = true)
        }
        val oldCosmetic = cosmeticRules.text.toString()
        val newCosmetic = RuleImporter.mergeSection(oldCosmetic, source, result.cosmeticRules)
        if (newCosmetic != oldCosmetic) cosmeticRules.setText(newCosmetic)
        val format = getString(
            if (result.format == RuleImporter.Format.ABP) R.string.import_format_abp else R.string.import_format_plain
        )
        Toast.makeText(
            this,
            getString(R.string.import_done, format, result.blockRules.size, result.cosmeticRules.size, result.skipped.size),
            Toast.LENGTH_LONG
        ).show()
        return true
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun confirmClearData() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_data_title)
            .setMessage(R.string.clear_data_message)
            .setPositiveButton(R.string.clear) { _, _ -> clearBrowsingData() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun clearBrowsingData() {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.removeAllCookies(null)
        cookies.flush()
        WebStorage.getInstance().deleteAllData()
        // Cache/history/form data live on a WebView instance; a throwaway one
        // clears the shared stores and is then destroyed.
        WebView(this).apply {
            clearCache(true)
            clearHistory()
            clearFormData()
            destroy()
        }
        Toast.makeText(this, getString(R.string.data_cleared), Toast.LENGTH_SHORT).show()
    }

    private fun radioIdFor(strictness: RuleStore.Strictness): Int = when (strictness) {
        RuleStore.Strictness.LOOSE -> R.id.strictness_loose
        RuleStore.Strictness.STANDARD -> R.id.strictness_standard
        RuleStore.Strictness.STRICT -> R.id.strictness_strict
    }

    private fun strictnessFor(radioId: Int): RuleStore.Strictness = when (radioId) {
        R.id.strictness_loose -> RuleStore.Strictness.LOOSE
        R.id.strictness_strict -> RuleStore.Strictness.STRICT
        else -> RuleStore.Strictness.STANDARD
    }

    private fun updateHint(strictness: RuleStore.Strictness, customized: Boolean) {
        val base = when (strictness) {
            RuleStore.Strictness.LOOSE -> getString(R.string.strictness_loose_hint)
            RuleStore.Strictness.STANDARD -> getString(R.string.strictness_standard_hint)
            RuleStore.Strictness.STRICT -> getString(R.string.strictness_strict_hint)
        }
        strictnessHint.text = if (customized) getString(R.string.strictness_customized, base) else base
    }

    private fun save() {
        // Order matters: the preset defines what counts as a hand edit.
        store.strictness = strictnessFor(strictnessGroup.checkedRadioButtonId)
        store.blockRulesText = blockRules.text.toString()
        store.cosmeticRulesText = cosmeticRules.text.toString()
        store.javaScriptEnabled = jsToggle.isChecked
        store.cosmeticEnabled = cosmeticToggle.isChecked
        store.upgradeHttp = upgradeToggle.isChecked
        store.allowLocalSchemes = localToggle.isChecked
        store.forceDark = darkToggle.isChecked

        val ruleCount = UrlBlocker(store.blockRulesText.lines()).rules.size
        Toast.makeText(this, getString(R.string.rules_saved, ruleCount), Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
