package com.moostafia.pricefinder.engine.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.webkit.*
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONTokener

/**
 * A small pool of off-screen WebViews that render store pages on the device (JavaScript included),
 * like a normal mobile browser. Size is 3 by default and can be raised to 5.
 * Cookies are shared with the in-app store browser, so a branch the user picks there is reused here.
 */
class WebPagePool(context: Context, size: Int) {

    private val appContext = context.applicationContext
    val size: Int = size.coerceIn(1, 5)

    // Concurrency rules (these make it impossible to lose a WebView, even when searches are cancelled):
    //  - a Semaphore limits how many pages load at once; withPermit always gives the permit back
    //  - the idle list is only touched on the main thread, inside NonCancellable blocks
    //  - a WebView that timed out or errored is destroyed instead of reused
    private val slots = Semaphore(this.size)
    private val idle = ArrayDeque<WebView>()
    private val allViews = mutableListOf<WebView>()
    private val script: String by lazy {
        appContext.assets.open("pricefinder_extract.js").bufferedReader().use { it.readText() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(): WebView {
        val wv = WebView(appContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = false
            blockNetworkImage = true
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        // Give it a real phone-sized viewport so lazy-loaded tiles render.
        val w = 1080; val h = 2400
        wv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        wv.layout(0, 0, w, h)
        wv.onResume()
        wv.resumeTimers()
        allViews += wv
        return wv
    }

    /**
     * Load [url], wait for product tiles to appear (or a block / no-results page), and return what was seen.
     * Never takes longer than about [timeoutMs] + 10 s.
     */
    suspend fun fetch(url: String, timeoutMs: Long = 22_000): PageSnapshot {
        val first = fetchOnce(url, timeoutMs)
        // Phones drop connections now and then (network switch, DNS hiccup): retry once.
        if (first.loadError?.startsWith("net::") == true) {
            delay(1500)
            return fetchOnce(url, timeoutMs)
        }
        return first
    }

    private suspend fun fetchOnce(url: String, timeoutMs: Long): PageSnapshot = slots.withPermit {
        val wv = withContext(Dispatchers.Main + NonCancellable) { idle.removeFirstOrNull() ?: newWebView() }
        var reusable = false
        try {
            val snap = withTimeoutOrNull(timeoutMs + 10_000) {
                withContext(Dispatchers.Main) { loadAndExtract(wv, url, timeoutMs) }
            }
            reusable = snap != null
            snap ?: PageSnapshot.error(url, "Timed out")
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                try {
                    wv.stopLoading()
                    if (reusable) {
                        wv.webViewClient = WebViewClient()
                        wv.loadUrl("about:blank")
                        idle.addLast(wv)
                    } else {
                        allViews.remove(wv); wv.destroy()
                    }
                } catch (e: Exception) {
                    allViews.remove(wv)
                    Log.w(TAG, "WebView cleanup failed", e)
                }
            }
        }
    }

    private suspend fun loadAndExtract(wv: WebView, url: String, timeoutMs: Long): PageSnapshot {
        var mainFrameError: String? = null
        wv.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) mainFrameError = error.description?.toString() ?: "Load error"
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && response.statusCode >= 400) mainFrameError = "HTTP ${response.statusCode}"
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme ?: return true
                return s != "http" && s != "https" // block intent://, market:// etc.
            }
        }
        val start = System.currentTimeMillis()
        wv.loadUrl(url)

        // Don't wait for "page finished": big store sites keep loading ads/trackers for a long time
        // even though the products are already on screen. Read the page every ~1.2 s instead.
        var last: PageSnapshot? = null
        var stableRounds = 0
        delay(2000)
        while (System.currentTimeMillis() - start < timeoutMs) {
            val elapsed = System.currentTimeMillis() - start
            val err = mainFrameError
            if (err != null && err.startsWith("net::") && elapsed > 3000 && (last == null || last.itemCount == 0)) {
                return PageSnapshot.error(url, err)
            }
            val snap = evaluate(wv)
            if (snap != null) {
                if (snap.blocked || snap.loginWall) return snap
                if (snap.itemCount > 0) {
                    if (last != null && last.itemCount == snap.itemCount) stableRounds++ else stableRounds = 0
                    if (stableRounds >= 1) return snap
                } else if (snap.noResults && elapsed > 5000) {
                    return snap
                }
                last = snap
            }
            delay(1200)
        }
        val err = mainFrameError
        if (err != null && (last == null || last.itemCount == 0)) return PageSnapshot.error(url, err)
        return last ?: PageSnapshot.error(url, "Page could not be read")
    }

    private suspend fun evaluate(wv: WebView): PageSnapshot? {
        val raw = CompletableDeferred<String?>()
        wv.evaluateJavascript(script) { raw.complete(it) }
        val r = withTimeoutOrNull(5000) { raw.await() } ?: return null
        return try {
            val decoded = JSONTokener(r).nextValue() as? String ?: return null
            PageSnapshot.parse(decoded)
        } catch (e: Exception) { null }
    }

    /** Free all WebViews (call when the app is shutting down). */
    fun destroy() {
        CoroutineScope(Dispatchers.Main).launch {
            allViews.forEach { runCatching { it.destroy() } }
            allViews.clear()
            idle.clear()
        }
    }

    companion object { const val TAG = "PriceFinder" }
}
