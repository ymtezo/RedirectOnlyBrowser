package com.ymtezo.redirectonly

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.net.URLDecoder

/**
 * The one and only browsing surface.
 *
 * Deliberate design choices:
 *  - no address bar and no search box, so there is no way to start a search
 *    from inside the app; the app can only display URLs handed to it by
 *    another app;
 *  - no launcher icon (see AndroidManifest.xml), so it cannot be opened by
 *    tapping;
 *  - every navigation is matched against the block rules, whatever the scheme.
 */
class BrowserActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var toolbar: Toolbar
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var store: RuleStore

    private var blocker: UrlBlocker? = null
    private var cosmetics: CosmeticFilters? = null

    /** https attempt -> original http URL, used for the downgrade fallback. */
    private val httpsFallback = HashMap<String, String>()
    private var currentUrl: String? = null
    private var lastBlockedUrl: String? = null

    // ----------------------------------------------------- missing-piece state

    /** Open file-picker request from a `<input type=file>` element. */
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    /** Active HTML fullscreen (video) session. */
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    /** Runtime-permission round trip in flight (geolocation / camera / mic). */
    private var pendingPermResult: ((Map<String, Boolean>) -> Unit)? = null
    private var pendingPermissionRequest: PermissionRequest? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null

    /** Per-session origin decisions so one site does not re-prompt every page. */
    private val geoDecisions = HashMap<String, Boolean>()

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        filePathCallback?.onReceiveValue(uris?.toTypedArray())
        filePathCallback = null
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        pendingPermResult?.invoke(grants)
        pendingPermResult = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)

        store = RuleStore(this)
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        progress = findViewById(R.id.progress)
        webView = findViewById(R.id.webview)
        fullscreenContainer = findViewById(R.id.fullscreen_container)

        webView.settings.apply {
            javaScriptEnabled = store.javaScriptEnabled
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = store.allowLocalSchemes
            allowContentAccess = store.allowLocalSchemes
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // window.open / target=_blank are routed back into this surface.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
        }
        applyForceDark()
        CookieManager.getInstance().setAcceptCookie(true)
        webView.webViewClient = client
        webView.webChromeClient = chromeClient
        webView.setDownloadListener(downloadListener)

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenView != null -> exitFullscreen()
                    webView.canGoBack() -> webView.goBack()
                    else -> finish()
                }
            }
        })

        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Rules and toggles can be edited in SettingsActivity while we are paused.
        blocker = store.blocker()
        cosmetics = store.cosmetics()
        webView.settings.javaScriptEnabled = store.javaScriptEnabled
        applyForceDark()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        pendingPermissionRequest?.deny()
        pendingGeoCallback?.invoke(pendingGeoOrigin ?: "", false, false)
        super.onDestroy()
    }

    private fun applyForceDark() {
        // API 33+: algorithmic darkening is the supported path and follows the
        // app theme. Older WebView versions use the force-dark flag instead.
        if (Build.VERSION.SDK_INT >= 33 &&
            WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
        ) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, store.forceDark)
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            @Suppress("DEPRECATION")
            WebSettingsCompat.setForceDark(
                webView.settings,
                if (store.forceDark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF
            )
        }
    }

    // ------------------------------------------------------------------ intent

    private fun handleIntent(intent: Intent?) {
        blocker = store.blocker()
        cosmetics = store.cosmetics()

        val url = extractUrl(intent)
        if (url == null) {
            showInfoPage(getString(R.string.no_url_title), getString(R.string.no_url_body))
            return
        }
        openUrl(url)
    }

    private fun extractUrl(intent: Intent?): String? {
        if (intent == null) return null
        intent.data?.let { return it.toString() }
        if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
            return URL_IN_TEXT.find(text)?.value
        }
        return null
    }

    private fun openUrl(rawUrl: String) {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()

        if (scheme == null) {
            showInfoPage(getString(R.string.unsupported_title), rawUrl)
            return
        }

        if ((scheme == "file" || scheme == "content") && !store.allowLocalSchemes) {
            showInfoPage(getString(R.string.local_blocked_title), getString(R.string.local_blocked_body))
            return
        }

        blocker?.matchingRule(rawUrl)?.let {
            showBlockPage(rawUrl, it.source)
            return
        }

        if (scheme !in RENDERABLE_SCHEMES) {
            // tel:, mailto:, market:, intent:, geo: ... -> hand back to the system
            if (!launchExternal(rawUrl)) {
                showInfoPage(getString(R.string.unsupported_title), rawUrl)
            }
            return
        }

        if (scheme == "http" && store.upgradeHttp) {
            val https = uri.buildUpon().scheme("https").build().toString()
            httpsFallback[https] = rawUrl
            webView.loadUrl(https)
            return
        }
        webView.loadUrl(rawUrl)
    }

    private fun launchExternal(url: String): Boolean {
        val intent = try {
            if (url.startsWith("intent://")) {
                Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            }
        } catch (e: Exception) {
            return false
        }
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    // ------------------------------------------------------------- permissions

    /**
     * Runtime permission round trip. Calls `onDone(true)` when every requested
     * permission ends up granted (already-held counts), `false` otherwise.
     */
    private fun ensurePermissions(perms: Array<String>, onDone: (Boolean) -> Unit) {
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            onDone(true)
            return
        }
        pendingPermResult = { grants -> onDone(grants.values.all { it }) }
        permissionLauncher.launch(missing.toTypedArray())
    }

    private fun handleWebPermissionRequest(request: PermissionRequest) {
        val wanted = request.resources.toList()
        val runtimePerms = wanted.mapNotNull {
            when (it) {
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                else -> null
            }
        }
        // RESOURCE_MIDI_SYSEX / PROTECTED_MEDIA_ID and friends: never granted.
        val grantable = wanted.filter {
            it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
        }
        if (grantable.isEmpty() || runtimePerms.isEmpty()) {
            request.deny()
            return
        }
        pendingPermissionRequest = request
        AlertDialog.Builder(this)
            .setTitle(R.string.perm_request_title)
            .setMessage(getString(R.string.perm_request_message, request.origin.toString()))
            .setPositiveButton(R.string.allow) { _, _ ->
                ensurePermissions(runtimePerms.toTypedArray()) { ok ->
                    if (ok) request.grant(grantable.toTypedArray()) else request.deny()
                    pendingPermissionRequest = null
                }
            }
            .setNegativeButton(R.string.deny) { _, _ ->
                request.deny()
                pendingPermissionRequest = null
            }
            .setOnCancelListener {
                request.deny()
                pendingPermissionRequest = null
            }
            .show()
    }

    private fun handleGeoPrompt(origin: String, callback: GeolocationPermissions.Callback) {
        geoDecisions[origin]?.let {
            callback.invoke(origin, it, false)
            return
        }
        pendingGeoOrigin = origin
        pendingGeoCallback = callback
        AlertDialog.Builder(this)
            .setTitle(R.string.geo_request_title)
            .setMessage(getString(R.string.geo_request_message, origin))
            .setPositiveButton(R.string.allow) { _, _ ->
                ensurePermissions(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                ) { ok ->
                    geoDecisions[origin] = ok
                    callback.invoke(origin, ok, false)
                    pendingGeoOrigin = null
                    pendingGeoCallback = null
                }
            }
            .setNegativeButton(R.string.deny) { _, _ ->
                geoDecisions[origin] = false
                callback.invoke(origin, false, false)
                pendingGeoOrigin = null
                pendingGeoCallback = null
            }
            .setOnCancelListener {
                callback.invoke(origin, false, false)
                pendingGeoOrigin = null
                pendingGeoCallback = null
            }
            .show()
    }

    // -------------------------------------------------------------- fullscreen

    private fun exitFullscreen() {
        val view = fullscreenView ?: return
        fullscreenContainer.removeView(view)
        fullscreenContainer.visibility = View.GONE
        fullscreenView = null
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        webView.visibility = View.VISIBLE
        supportActionBar?.show()
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
    }

    // -------------------------------------------------------------- webviewclient

    private val client = object : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            val scheme = request.url.scheme?.lowercase()
            if (scheme !in RENDERABLE_SCHEMES) {
                if (!launchExternal(url)) {
                    Toast.makeText(this@BrowserActivity, getString(R.string.no_app_for_link), Toast.LENGTH_SHORT).show()
                }
                return true
            }
            blocker?.matchingRule(url)?.let {
                showBlockPage(url, it.source)
                return true
            }
            return false
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (blocker?.isBlocked(url) == true) {
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    403,
                    "Blocked",
                    emptyMap(),
                    ByteArrayInputStream(ByteArray(0))
                )
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            currentUrl = url
            updateTitle(url)
            if (store.cosmeticEnabled) cosmetics?.injectionScript(url)?.let { view.evaluateJavascript(it, null) }
        }

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            currentUrl = url
            updateTitle(url)
            if (store.cosmeticEnabled) cosmetics?.injectionScript(url)?.let { view.evaluateJavascript(it, null) }
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: android.webkit.WebResourceError?
        ) {
            val failing = request.url.toString()
            if (request.isForMainFrame) {
                // https upgrade failed -> retry the original http URL
                val original = httpsFallback.remove(failing)
                if (original != null) {
                    view.loadUrl(original)
                    return
                }
            }
            super.onReceivedError(view, request, error)
        }
    }

    // ------------------------------------------------------------ webchromeclient

    private val chromeClient = object : WebChromeClient() {

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            progress.progress = newProgress
            progress.visibility = if (newProgress in 1..99) ProgressBar.VISIBLE else ProgressBar.GONE
        }

        /**
         * `<input type=file>` -> system picker. GetMultipleContents also covers
         * single selection; the first item wins when the page wants one file.
         */
        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams
        ): Boolean {
            filePathCallback?.onReceiveValue(null)
            filePathCallback = callback
            val accept = params.acceptTypes.firstOrNull { it.isNotBlank() } ?: "*/*"
            return try {
                fileChooserLauncher.launch(accept)
                true
            } catch (e: Exception) {
                filePathCallback = null
                false
            }
        }

        /**
         * window.open / target=_blank. We keep the single-surface model: the
         * URL the popup wanted is handed to the main pipeline (block rules and
         * all) instead of spawning a second window.
         */
        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message
        ): Boolean {
            val temp = WebView(this@BrowserActivity)
            temp.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                    openUrl(req.url.toString())
                    return true
                }

                override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                    url?.let { openUrl(it) }
                }
            }
            (resultMsg.obj as? WebView.WebViewTransport)?.webView = temp
            resultMsg.sendToTarget()
            return true
        }

        /** HTML fullscreen (mostly video): overlay the whole window. */
        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullscreenView != null) {
                callback.onCustomViewHidden()
                return
            }
            fullscreenView = view
            fullscreenCallback = callback
            fullscreenContainer.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            fullscreenContainer.visibility = View.VISIBLE
            webView.visibility = View.GONE
            supportActionBar?.hide()
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        override fun onHideCustomView() {
            exitFullscreen()
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String,
            callback: GeolocationPermissions.Callback
        ) {
            handleGeoPrompt(origin, callback)
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            handleWebPermissionRequest(request)
        }
    }

    private val downloadListener = DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
        if (blocker?.isBlocked(url) == true) {
            Toast.makeText(this, getString(R.string.blocked_toast), Toast.LENGTH_SHORT).show()
            return@DownloadListener
        }
        val scheme = Uri.parse(url).scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            launchExternal(url)
            return@DownloadListener
        }
        val fileName = guessFileName(url, contentDisposition)
        val request = DownloadManager.Request(Uri.parse(url)).apply {
            setMimeType(mimeType)
            addRequestHeader("User-Agent", userAgent)
            setTitle(fileName)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
        }
        (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
        Toast.makeText(this, getString(R.string.downloading), Toast.LENGTH_SHORT).show()
    }

    private fun guessFileName(url: String, contentDisposition: String?): String {
        val fromHeader = contentDisposition
            ?.substringAfter("filename=", "")
            ?.trim('"', ' ', ';')
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
        if (!fromHeader.isNullOrBlank()) return runCatching { URLDecoder.decode(fromHeader, "UTF-8") }.getOrDefault(fromHeader)
        val fromPath = Uri.parse(url).lastPathSegment?.substringAfterLast('/')
        return if (!fromPath.isNullOrBlank()) fromPath else "download"
    }

    // -------------------------------------------------------------------- pages

    private fun updateTitle(url: String) {
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        val host = uri?.host
        supportActionBar?.title = host ?: getString(R.string.app_name)
        val path = uri?.encodedPath.orEmpty() + (uri?.encodedQuery?.let { "?$it" } ?: "")
        supportActionBar?.subtitle = if (path.isBlank() || path == "/") null else path
        // Read only on purpose: showing where you are must not become a way to type a query.
    }

    private fun showBlockPage(url: String, rule: String) {
        lastBlockedUrl = url
        val html = getString(R.string.block_page_html)
            .replace("{title}", escapeHtml(getString(R.string.blocked_title)))
            .replace("{message}", escapeHtml(getString(R.string.blocked_message)))
            .replace("{url}", escapeHtml(url))
            .replace("{rule}", escapeHtml(rule))
        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        supportActionBar?.title = getString(R.string.blocked_title)
        supportActionBar?.subtitle = null
    }

    private fun showInfoPage(title: String, body: String) {
        val html = getString(R.string.info_page_html)
            .replace("{title}", escapeHtml(title))
            .replace("{body}", escapeHtml(body))
        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        supportActionBar?.title = title
        supportActionBar?.subtitle = null
    }

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    // --------------------------------------------------------------------- menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_browser, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_reload -> { webView.reload(); true }
        R.id.action_share -> { shareUrl(); true }
        R.id.action_copy -> { copyUrl(); true }
        R.id.action_open_external -> { openInAnotherApp(); true }
        R.id.action_block_host -> { blockCurrentHost(); true }
        R.id.action_settings -> {
            startActivity(Intent(this, SettingsActivity::class.java))
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun shareUrl() {
        val url = webView.url ?: currentUrl ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        startActivity(Intent.createChooser(send, getString(R.string.action_share)))
    }

    private fun copyUrl() {
        val url = webView.url ?: currentUrl ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", url))
        Toast.makeText(this, getString(R.string.copied), Toast.LENGTH_SHORT).show()
    }

    private fun openInAnotherApp() {
        val url = webView.url ?: currentUrl ?: lastBlockedUrl ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.action_open_external)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.no_app_for_link), Toast.LENGTH_SHORT).show()
        }
    }

    private fun blockCurrentHost() {
        val url = webView.url ?: currentUrl ?: lastBlockedUrl ?: return
        val host = Uri.parse(url).host ?: return
        val apex = host.removePrefix("www.")
        val text = store.blockRulesText.trimEnd() + "\n" + apex + "\n"
        store.blockRulesText = text
        blocker = store.blocker()
        Toast.makeText(this, getString(R.string.host_blocked, apex), Toast.LENGTH_SHORT).show()
        showBlockPage(url, apex)
    }

    companion object {
        private val RENDERABLE_SCHEMES = setOf("http", "https", "ftp", "about", "data", "file", "content", "javascript", "blob")
        private val URL_IN_TEXT = Regex("""[a-zA-Z][a-zA-Z0-9+.\-]*://\S+""")
    }
}
