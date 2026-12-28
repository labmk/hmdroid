package com.arzumani.hmdroid

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.*
import android.widget.EditText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.arzumani.hmdroid.sdk.AccessGrant
import com.arzumani.hmdroid.sdk.BrowserPolicy
import java.io.ByteArrayInputStream
import java.net.URI
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

@Composable internal fun WebScreen(model: SessionModel, accent: Color, dark: Boolean, modifier: Modifier, /** The bars around it, or the page's own, have the way back. */ bare: Boolean = false,
    bars: WebBars? = null, leave: () -> Unit = model::backFromWeb) {
    var host by remember { mutableStateOf<BrowserHost?>(null) }
    BackHandler { host?.back(leave) ?: leave() }
    Column(modifier.fillMaxWidth()) {
        if (!bare) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Action(stringResource(R.string.back), accent) { host?.back() }
            Action(stringResource(R.string.home), accent) { model.home() }
            Action(stringResource(R.string.retry_page), accent, !model.busy) { host?.retry() }
        }
        if (!bare) Action(stringResource(R.string.open_browser), accent, !model.busy) { host?.external() }
        AndroidView(factory = { context -> BrowserHost(context, model, dark, bars).also { host = it }.view },
            modifier = Modifier.fillMaxWidth().weight(1f), update = { host?.update(dark) })
    }
    DisposableEffect(Unit) { onDispose { host?.close() } }
}

/** All browser requests stay at the native session's full origin. No JS bridge or refresh cookie. */
@SuppressLint("SetJavaScriptEnabled") // Managed app content needs JS; origin/file/mixed-content boundaries remain enforced.
private class BrowserHost(private val context: Context, private val model: SessionModel, dark: Boolean, private val bars: WebBars?) {
    // Inside native bars the page loads over the section's own background, not over black.
    val view = WebView(context).apply { if (bars?.hides == true) setBackgroundColor(android.graphics.Color.TRANSPARENT) }
    private val origin = model.origin
    private val policy = BrowserPolicy(origin)
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var rendererDead = false
    private var loaded = false
    private val visibility: (Boolean) -> Unit = { active ->
        if (active) resumeBrowser() else {
            main.removeCallbacks(renew); main.removeCallbacks(look)
            if (!closed) { view.onPause(); view.pauseTimers() }
        }
    }
    private var ready = false
    private var requestedToken: String? = null
    private var installedToken: String? = null
    private var sequence = 0L
    private val afterCookie = mutableListOf<() -> Unit>()
    private var externalTarget: URI? = null
    private var renewedPage: String? = null
    private val dialogs = mutableSetOf<AlertDialog>()
    private val windows = mutableSetOf<WebView>()
    private val start = (model.webDestination ?: origin.resolve(model.selected!!.base + "/")).toASCIIString()
    private var appearance = if (dark) "dark" else "light"
    private var themeScript: ScriptHandler? = null
    private var hideScript: ScriptHandler? = null
    private val look = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (closed || bars == null || !model.foreground) return
            if (ownPage()) view.evaluateJavascript(WebBars.READ) { if (!closed) bars.take(it) }
            main.postDelayed(this, 500)
        }
    }
    private fun ownPage() = view.url?.let { runCatching { policy.allows(URI(it)) }.getOrDefault(false) } == true
    private val renew = object : Runnable {
        override fun run() {
            if (closed || !model.foreground) return
            main.postDelayed(this, 5_000) // A failed/transient read still gets another attempt.
            model.renewWeb { syncCookie { scheduleRenewal() } }
        }
    }
    init {
        model.browserVisibility = visibility
        view.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = false; allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptCanOpenWindowsAutomatically = false; setSupportMultipleWindows(true)
            userAgentString += " HMobile/${BuildConfig.VERSION_NAME}"
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        registerTheme()
        if (bars != null) {
            if (bars.hides && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                hideScript = WebViewCompat.addDocumentStartJavaScript(view, WebBars.HIDE, setOf(origin.toASCIIString().removeSuffix("/")))
            bars.run = { script -> if (!closed && ownPage()) { view.evaluateJavascript(script, null); main.postDelayed(look, 50) } }
            val density = context.resources.displayMetrics.density
            view.setOnScrollChangeListener { _, _, y, _, _ -> bars.state.at(y / density) }
        }
        // This milestone has no independent offline worker/session or retained app-data mirror.
        ServiceWorkerController.getInstance().apply {
            serviceWorkerWebSettings.apply { allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true }
            setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse = blocked()
            })
        }
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(web: WebView, url: String) {
                super.onPageFinished(web, url)
                if (themeScript == null) applyThemeToLivePage()
                bars?.state?.atTop()
                if (bars?.hides == true && hideScript == null && ownPage()) web.evaluateJavascript(WebBars.HIDE, null)
                look.run()
            }
            override fun onRenderProcessGone(web: WebView, detail: RenderProcessGoneDetail): Boolean {
                rendererDead = true; close(); model.home(); model.notice(R.string.page_error); return true
            }
            override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean = navigate(request.url.toString(), request.hasGesture())
            override fun shouldInterceptRequest(web: WebView, request: WebResourceRequest): WebResourceResponse? {
                val target = runCatching { URI(request.url.toString()) }.getOrNull()
                return if (target == null || !policy.allows(target) || request.requestHeaders.any { it.key.equals("Service-Worker", true) }) blocked() else null
            }
            override fun onReceivedError(web: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) model.notice(R.string.page_error)
            }
            override fun onReceivedHttpError(web: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!request.isForMainFrame) return
                val url = request.url.toString()
                if (response.statusCode == 401 && renewedPage != url) {
                    renewedPage = url
                    model.renewWeb(force = true) { syncCookie { if (!closed) view.reload() } }
                } else if (response.statusCode >= 400) model.notice(R.string.page_error)
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(web: WebView, url: String, message: String, result: JsResult): Boolean = dialog(message, null, result)
            override fun onJsConfirm(web: WebView, url: String, message: String, result: JsResult): Boolean = dialog(message, false, result)
            override fun onJsPrompt(web: WebView, url: String, message: String, defaultValue: String, result: JsPromptResult): Boolean = dialog(message, defaultValue, result)
            override fun onCreateWindow(web: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (!isUserGesture || closed) return false
                val child = WebView(context)
                child.settings.apply { allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true }
                val routed = AtomicBoolean(false)
                fun route(raw: String) {
                    if (!routed.compareAndSet(false, true)) return
                    main.post {
                        if (!closed && !navigate(raw, true)) view.loadUrl(raw)
                        releaseChild(child)
                    }
                }
                windows += child
                CookieManager.getInstance().setAcceptThirdPartyCookies(child, false)
                child.webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(web: WebView, detail: RenderProcessGoneDetail): Boolean {
                        releaseChild(child); model.notice(R.string.page_error); return true
                    }
                    override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
                        route(request.url.toString()); return true
                    }
                    override fun shouldInterceptRequest(web: WebView, request: WebResourceRequest): WebResourceResponse {
                        if (request.isForMainFrame) route(request.url.toString())
                        return blocked()
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = child
                resultMsg.sendToTarget(); return true
            }
        }
        view.setDownloadListener { url, _, disposition, mime, _ -> download(url, disposition, mime) }
        model.prepareBrowser {
            if (!closed) {
                ready = true
                if (model.foreground) resumeBrowser()
            }
        }
    }
    private fun resumeBrowser() {
        if (closed || !ready || !model.foreground) return
        if (model.busy) { main.postDelayed({ resumeBrowser() }, 200); return }
        model.renewWeb {
            syncCookie {
                if (!closed && model.foreground) {
                    view.onResume(); view.resumeTimers(); look.run()
                    if (!loaded) { loaded = true; view.loadUrl(start) }
                    scheduleRenewal()
                }
            }
        }
    }
    private fun scheduleRenewal() {
        if (closed) return
        val remaining = (model.webGrant?.expiresAt ?: return) - Instant.now().epochSecond
        val seconds = if (remaining > 35) remaining - 30 else maxOf(1, remaining / 2)
        main.removeCallbacks(renew); main.postDelayed(renew, (seconds * 1000).coerceIn(500, 30_000))
    }
    fun update(dark: Boolean) {
        val next = if (dark) "dark" else "light"
        if (next != appearance) {
            appearance = next
            registerTheme()
            applyThemeToLivePage()
        }
        syncCookie {}
    }

    private fun registerTheme() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        themeScript?.remove()
        themeScript = WebViewCompat.addDocumentStartJavaScript(view, deviceThemeScript(),
            setOf(origin.toASCIIString().removeSuffix("/")))
    }

    private fun applyThemeToLivePage() {
        if (!closed && view.url?.let { runCatching { policy.allows(URI(it)) }.getOrDefault(false) } == true) {
            view.evaluateJavascript(deviceThemeScript(), null)
        }
    }

    // Auto follows the device. The mounted page can opt in to HMC’s explicit Tron palette.
    private fun deviceThemeScript() = """
        (function () {
            window.__hmcDeviceTheme = '$appearance';
            const apply = () => {
                const root = document.documentElement;
                const theme = window.__hmcDeviceTheme;
                if (!root || root.getAttribute('data-theme') === 'tron') return;
                if (root.getAttribute('data-theme') !== theme) root.setAttribute('data-theme', theme);
            };
            if (!window.__hmcDeviceThemeObserver) {
                const start = () => {
                    const root = document.documentElement;
                    if (!root) return;
                    observer.disconnect();
                    observer.observe(root, { attributes: true, attributeFilter: ['data-theme'] });
                    apply();
                };
                const observer = new MutationObserver(() => document.documentElement && start());
                window.__hmcDeviceThemeObserver = observer;
                if (document.documentElement) start();
                else observer.observe(document, { childList: true });
            }
            apply();
        })();
    """.trimIndent()
    private fun syncCookie(complete: () -> Unit) {
        if (closed) return
        afterCookie += complete
        if (!ready) return
        val grant: AccessGrant = model.webGrant ?: return
        if (installedToken == grant.token) {
            val tasks = afterCookie.toList(); afterCookie.clear(); tasks.forEach { it() }; return
        }
        if (requestedToken == grant.token) return
        if (!grant.token.matches(Regex("[A-Za-z0-9._~-]+"))) { model.notice(R.string.page_error); return }
        requestedToken = grant.token
        val current = ++sequence
        val seconds = (grant.expiresAt - Instant.now().epochSecond).coerceIn(0, 900)
        val value = "hm_access=${grant.token}; Path=/; HttpOnly; SameSite=Lax; Max-Age=$seconds" + if (origin.scheme == "https") "; Secure" else ""
        CookieManager.getInstance().setCookie(origin.toASCIIString(), value) { accepted ->
            if (closed || current != sequence) return@setCookie
            if (!accepted) { requestedToken = null; model.notice(R.string.page_error); return@setCookie }
            installedToken = grant.token
            val tasks = afterCookie.toList(); afterCookie.clear(); tasks.forEach { it() }
        }
    }
    private fun navigate(raw: String, gesture: Boolean): Boolean {
        val url = runCatching { URI(raw) }.getOrNull()
        // The mark on an app's own bars is the way to HMC, and that is this app.
        if (url != null && policy.allows(url) && bars?.page != null && model.selected != null && url.path in setOf("", "/")) { model.home(); return true }
        if (url != null && policy.allows(url)) { externalTarget = null; return false }
        if (url != null && !policy.sameOrigin(url) && url.scheme in listOf("https", "http") && url.userInfo == null) {
            externalTarget = url
            if (gesture) external() else model.notice(R.string.external_blocked)
        } else model.notice(R.string.page_error)
        return true
    }
    fun external() {
        val url = externalTarget ?: runCatching { URI(view.url ?: start) }.getOrNull() ?: return
        if (url.scheme !in listOf("https", "http") || url.userInfo != null) return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toASCIIString().toUri()).addCategory(Intent.CATEGORY_BROWSABLE)); externalTarget = null }
            .onFailure { model.notice(R.string.page_error) }
    }
    fun back(leave: () -> Unit = model::backFromWeb) { if (view.canGoBack()) view.goBack() else leave() }
    fun retry() { renewedPage = null; model.renewWeb { syncCookie { if (!closed) view.reload() } } }
    private fun dialog(message: String, prompt: Any?, result: JsResult): Boolean {
        val settled = AtomicBoolean(false)
        val input = if (prompt is String) EditText(context).apply { setText(prompt) } else null
        fun settle(accept: Boolean) {
            if (!settled.compareAndSet(false, true)) return
            if (!accept) result.cancel() else if (result is JsPromptResult) result.confirm(input?.text?.toString() ?: "") else result.confirm()
        }
        val builder = AlertDialog.Builder(context).setMessage(message).setPositiveButton(R.string.ok) { _, _ -> settle(true) }
        if (prompt != null) builder.setNegativeButton(R.string.cancel) { _, _ -> settle(false) }
        if (input != null) builder.setView(input)
        val dialog = builder.create()
        dialog.setOnCancelListener { settle(false) }
        dialog.setOnDismissListener { settle(false); dialogs.remove(dialog) }
        dialogs += dialog; dialog.show(); return true
    }
    private fun download(raw: String, disposition: String?, declaredMime: String?) {
        val url = runCatching { URI(raw) }.getOrNull()
        if (url == null || !policy.allows(url)) { model.notice(R.string.download_error); return }
        val mime = declaredMime?.takeIf { it.matches(Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")) } ?: "application/octet-stream"
        val name = URLUtil.guessFileName(raw, disposition, mime).map { if (it.isLetterOrDigit() || it in "._- ") it else '_' }.joinToString("").take(80).trim('.').ifEmpty { "download.bin" }
        model.download(url, name) { file ->
            runCatching {
                val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                intent.clipData = ClipData.newUri(context.contentResolver, name, uri)
                context.startActivity(Intent.createChooser(intent, context.getString(R.string.open_file)))
            }.onFailure { model.notice(R.string.download_error) }
        }
    }
    private fun releaseChild(child: WebView) {
        if (windows.remove(child)) { (child.parent as? ViewGroup)?.removeView(child); child.destroy() }
    }
    fun close() {
        if (closed) return
        closed = true; main.removeCallbacks(renew); main.removeCallbacks(look)
        bars?.run = null; hideScript?.remove(); hideScript = null
        themeScript?.remove(); themeScript = null
        if (model.browserVisibility === visibility) model.browserVisibility = null
        dialogs.toList().forEach { it.dismiss() }; windows.toList().forEach { releaseChild(it) }
        (view.parent as? ViewGroup)?.removeView(view)
        if (!rendererDead) { view.stopLoading(); view.webChromeClient = null }
        view.destroy()
    }
    companion object {
        private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }
}
