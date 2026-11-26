package io.github.alexskuznetsov.xrspatial.samplebrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewRenderProcess
import android.webkit.WebViewRenderProcessClient
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * A real [WebView] that lives in the Activity's window but off-screen, plus a [mirror] view that copies the
 * page into a [io.github.alexskuznetsov.xrspatial.scene.SpatialPanel]'s texture.
 *
 * Why off-screen: a WebView only loads and renders while it is attached to a window, but the scene's panels are
 * detached views drawn into bitmaps. So the WebView is attached (moved far left of the screen, so the glasses
 * never show it flat over the XR view) and [mirror] draws it into the panel with a software canvas.
 *
 * Input goes in the other direction: taps become touch events at the pointer's pixel, typing becomes key events
 * (like a hardware keyboard), so the page behaves exactly as if it were touched and typed on.
 */
class OffscreenBrowser(
    private val activity: Activity,
    /** Size of the page in real pixels (the panel's texture has the same size). */
    override val widthPx: Int,
    override val heightPx: Int,
    private val listener: PageEngine.Listener,
) : PageEngine {
    private var surface: Surface? = null

    /** Replaced by a fresh one if the browser engine crashes or hangs (see [recreate]). */
    var webView = FrameWebView(activity)
        private set
    private var lastUrl = ""
    private var unresponsive = 0
    /** Give this to the SpatialPanel: drawing it draws the current page. */
    val mirror: View = MirrorView(activity)

    private val container = FrameLayout(activity)
    private val main = Handler(Looper.getMainLooper())
    private val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
    @Volatile private var dirty = true

    override var textZoom: Int
        get() = webView.settings.textZoom
        set(value) { webView.settings.textZoom = value.coerceIn(50, 250); markDirty() }

    override val url: String get() = webView.url ?: ""

    init { configure() }

    /** Puts the WebView into the Activity's window. Call after the window's content view is set. */
    override fun attach() {
        container.addView(webView, FrameLayout.LayoutParams(widthPx, heightPx))
        activity.addContentView(container, FrameLayout.LayoutParams(widthPx, heightPx))
        // Far left of the screen: laid out, attached and "visible" for Chromium, but never composited on the
        // glasses' flat display (that would show up head-locked on top of the 3D view).
        container.translationX = -(widthPx + OFFSCREEN_MARGIN_PX).toFloat()
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure() {
        webView.onInvalidated = { dirty = true }
        // The page is drawn by the GPU straight into the panel's surface (see drawTo). Keep rastering the whole page
        // although the WebView itself is off-screen, or parts would stay blank.
        webView.settings.offscreenPreRaster = true
        webView.setBackgroundColor(Color.WHITE)  // pages look as they normally do
        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(false)  // target=_blank links open in this view
            javaScriptCanOpenWindowsAutomatically = false
            // Voice replies (ChatGPT / Claude voice mode) play without an extra tap.
            mediaPlaybackRequiresUserGesture = false
        }
        darkPages(false)
        webView.addJavascriptInterface(Bridge(), "XrBridge")
        // Sign-ins (ChatGPT, Claude, ...) use cookies from their login domains: keep them, and keep them across runs.
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.webViewClient = object : WebViewClient() {
            // Only web pages: an intent://, market:// or tel: link would open another app, take the window's
            // focus and pause the XR session.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme?.lowercase()
                val blocked = scheme !in setOf("http", "https", "about", "data", "javascript", "blob")
                if (blocked) Log.i(TAG, "blocked link ${request.url}")
                return blocked
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                lastUrl = url
                listener.onUrlChanged(url)
                markDirty()
            }
            override fun onPageCommitVisible(view: WebView, url: String) { inject() }
            override fun onPageFinished(view: WebView, url: String) {
                inject()
                listener.onUrlChanged(url)
                markDirty()
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                lastUrl = url
                listener.onUrlChanged(url)
            }
            // The page's engine process crashed (or was stopped because it hung): start a fresh browser on the same
            // page instead of letting the whole app go down.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "browser engine gone (crashed=${detail.didCrash()}), starting a new one")
                if (view === webView) main.post { recreate() }
                return true
            }
        }
        // A page that stops responding for ~10 s (it happens with heavy sites on the glasses' old engine) is stopped,
        // which brings a fresh browser through onRenderProcessGone.
        if (Build.VERSION.SDK_INT >= 29) webView.setWebViewRenderProcessClient(object : WebViewRenderProcessClient() {
            override fun onRenderProcessUnresponsive(view: WebView, renderer: WebViewRenderProcess?) {
                Log.w(TAG, "page not responding (${++unresponsive})")
                if (unresponsive >= 2) renderer?.terminate()
            }
            override fun onRenderProcessResponsive(view: WebView, renderer: WebViewRenderProcess?) { unresponsive = 0 }
        })
        // Every system dialog would appear flat on the glasses and take focus from the XR session: answer them
        // here instead.
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                listener.onProgress(newProgress)
                markDirty()
            }
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                Log.i(TAG, "page alert: $message"); result.confirm(); return true
            }
            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                Log.i(TAG, "page confirm (cancelled): $message"); result.cancel(); return true
            }
            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?,
                                    result: JsPromptResult): Boolean {
                result.cancel(); return true
            }
            override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean {
                result.confirm(); return true
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                callback.invoke(origin, false, false)
            }
            override fun onPermissionRequest(request: PermissionRequest) {
                val wanted = request.resources.toSet()
                val audio = PermissionRequest.RESOURCE_AUDIO_CAPTURE in wanted
                val video = PermissionRequest.RESOURCE_VIDEO_CAPTURE in wanted
                main.post {
                    listener.onMediaRequest(request.origin?.host.orEmpty(), audio, video) { ok ->
                        val grant = wanted.filter {
                            it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID ||
                                (ok && (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                        }
                        if (grant.isEmpty()) request.deny() else request.grant(grant.toTypedArray())
                    }
                }
            }
            override fun onShowFileChooser(webView: WebView, filePathCallback: ValueCallback<Array<Uri>>,
                                           fileChooserParams: FileChooserParams): Boolean {
                val accept = fileChooserParams.acceptTypes.orEmpty().toList()
                main.post { listener.onChooseFile(accept) { uri -> filePathCallback.onReceiveValue(uri?.let { arrayOf(it) }) } }
                return true
            }
        }
    }

    /**
     * Optional automatic dark mode (off by default: pages look normal). On the see-through display black is
     * transparent, so dark pages show more of the room behind them.
     */
    @Suppress("DEPRECATION")
    fun darkPages(on: Boolean) {
        when {
            Build.VERSION.SDK_INT >= 33 -> webView.settings.isAlgorithmicDarkeningAllowed = on
            else -> webView.settings.forceDark = if (on) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
        }
        markDirty()
    }

    // ---- navigation ----

    /** A URL, a bare domain ("bbc.com") or search words. */
    override fun open(input: String) {
        if (input.isBlank()) return
        webView.loadUrl(addressToUrl(input))
        markDirty()
    }

    override fun back() { if (webView.canGoBack()) webView.goBack() }
    override fun forward() { if (webView.canGoForward()) webView.goForward() }
    override fun reload() = webView.reload()

    // ---- input ----

    /** A tap at ([x], [y]) in page pixels, as a quick touch. */
    override fun tap(x: Float, y: Float) {
        focus()
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, down, x, y)
        main.postDelayed({
            touch(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), x, y)
            markDirty()
        }, TAP_HOLD_MS)
    }

    // ---- live scrolling: a finger on the page that follows the finger on the temple ----

    private var dragging = false
    private var dragDownTime = 0L
    private var dragX = 0f
    private var dragStartY = 0f
    private var dragY = 0f

    /** Puts a finger down on the page at ([x], [y]) to start scrolling what is there (inner lists too). */
    override fun beginDrag(x: Float, y: Float) {
        if (dragging) endDrag()
        focus()
        dragDownTime = SystemClock.uptimeMillis()
        dragX = x
        dragStartY = y
        dragY = y
        touch(MotionEvent.ACTION_DOWN, dragDownTime, dragDownTime, x, y)
        dragging = true
        markDirty()
    }

    /** Moves that finger to [offset] pixels from where it went down (negative: up, so the page scrolls down). */
    override fun moveDrag(offset: Float) {
        if (!dragging) return
        dragY = dragStartY + offset
        touch(MotionEvent.ACTION_MOVE, dragDownTime, SystemClock.uptimeMillis(), dragX, dragY)
        markDirty()
    }

    /** Lifts the finger; a quick swipe keeps the page gliding, as on a phone. */
    override fun endDrag() {
        if (!dragging) return
        touch(MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis(), dragX, dragY)
        dragging = false
        markDirty()
    }

    override fun cancelDrag() {
        if (!dragging) return
        touch(MotionEvent.ACTION_CANCEL, dragDownTime, SystemClock.uptimeMillis(), dragX, dragY)
        dragging = false
    }

    /** Types [text] into whatever has focus on the page. */
    /**
     * Types [text] into the page's text box. Inserted the way the page's own paste/IME input arrives, which rich
     * editors (ChatGPT, Claude) and plain fields both accept; if the box lost its focus since you tapped it (rich
     * editors re-render), it is focused again first. Falls back to key presses when the page has no helper.
     */
    override fun type(text: String) {
        focus()
        webView.evaluateJavascript("window.__xrb?__xrb.insert(${JSONObject.quote(text)}):'missing'") { result ->
            if (result == "\"missing\"") { inject(); typeWithKeys(text) }
            markDirty()
        }
    }

    /** Deletes the character before the caret (or the selection). */
    override fun backspace() {
        focus()
        webView.evaluateJavascript("window.__xrb?__xrb.del():'missing'") { result ->
            if (result == "\"missing\"") press(KeyEvent.KEYCODE_DEL)
            markDirty()
        }
    }

    /** Enter as a real key (so "Enter sends" works), after making sure the text box has focus. */
    override fun enter() {
        focus()
        webView.evaluateJavascript("window.__xrb?__xrb.refocus():false") { press(KeyEvent.KEYCODE_ENTER) }
    }

    private fun typeWithKeys(text: String) {
        val pending = StringBuilder()
        for (c in text) {
            val events = keys.getEvents(charArrayOf(c))
            if (events == null) { pending.append(c); continue }
            if (pending.isNotEmpty()) { insertWithScript(pending.toString()); pending.clear() }
            for (e in events) webView.dispatchKeyEvent(e)
        }
        if (pending.isNotEmpty()) insertWithScript(pending.toString())
        markDirty()
    }

    /** Asks the page whether a text field has focus now; answers through [Listener.onEditableFocus]. */
    override fun checkFocusedField() {
        webView.evaluateJavascript("window.__xrb?__xrb.activeEditable():false") { result ->
            listener.onEditableFocus(result == "true")
        }
    }

    /**
     * How tappable the page is at ([x], [y]): 2 = a link, button or field right there, 1 = one within [radius]
     * pixels, 0 = nothing. Answers on the main thread.
     */
    override fun probe(x: Float, y: Float, radius: Float, answer: (Int) -> Unit) {
        val js = String.format(java.util.Locale.ROOT, "window.__xrb?__xrb.probe(%.1f,%.1f,%.1f):-1", x, y, radius)
        webView.evaluateJavascript(js) { result ->
            val level = result?.trim('"')?.toIntOrNull() ?: -1
            if (level < 0) inject()  // the page was replaced before our helper was added
            answer(level.coerceAtLeast(0))
        }
    }

    /** What the focused text box holds: text, caret position and its placeholder; null when none has focus. */
    override fun readField(answer: (PageEngine.FieldText?) -> Unit) {
        webView.evaluateJavascript("window.__xrb?__xrb.fieldText():null") { result ->
            val field = runCatching {
                if (result == null || result == "null") null
                else JSONObject(result).let { PageEngine.FieldText(it.optString("t"), it.optInt("c"), it.optString("p")) }
            }.getOrNull()
            answer(field)
        }
    }

    /**
     * Draws the page into [surface] with the GPU (fast: the browser engine renders it on the graphics chip). Main
     * thread. False when the surface is gone; then wait for the next one.
     */
    fun drawTo(surface: Surface): Boolean {
        if (!surface.isValid) return false
        if (webView.width <= 0 || webView.height <= 0) return true
        // A failed frame is skipped, not fatal: the next one tries again (the surface stays in use).
        val canvas = try { surface.lockHardwareCanvas() } catch (e: Exception) {
            Log.w(TAG, "page frame skipped: $e"); return surface.isValid
        }
        try {
            canvas.drawColor(Color.WHITE)
            canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
            webView.draw(canvas)
        } catch (e: Exception) {
            Log.w(TAG, "page draw failed: $e")
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
        return true
    }

    /** Throws the current browser away and opens a new one on the same page. */
    fun recreate() {
        val url = lastUrl.ifEmpty { webView.url ?: "" }
        val old = webView
        container.removeView(old)
        runCatching { old.destroy() }
        unresponsive = 0
        webView = FrameWebView(activity)
        configure()
        container.addView(webView, FrameLayout.LayoutParams(widthPx, heightPx))
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus()
        if (url.isNotEmpty()) webView.loadUrl(url)
        markDirty()
    }

    /** True once since the page last changed (then the panel should be redrawn). */
    override fun consumeDirty(): Boolean = dirty.also { dirty = false }

    override fun setSurface(surface: Surface?) { this.surface = surface; markDirty() }

    /** The WebView does not draw into the panel by itself: copy a frame (on the GPU) when asked. */
    override fun redraw() {
        val s = surface ?: return
        if (!drawTo(s)) surface = null
    }

    fun markDirty() { dirty = true }

    override fun onResume() = webView.onResume()
    override fun onPause() {
        webView.onPause()
        CookieManager.getInstance().flush()  // stay signed in after the app closes
    }
    override fun destroy() {
        main.removeCallbacksAndMessages(null)
        container.removeAllViews()
        webView.destroy()
    }

    private fun focus() {
        if (!webView.hasFocus()) webView.requestFocus()
    }

    private fun press(code: Int) {
        focus()
        val t = SystemClock.uptimeMillis()
        webView.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        webView.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        markDirty()
    }

    // Characters with no key on a standard keyboard (emoji, accents): inserted like a paste.
    private fun insertWithScript(text: String) {
        webView.evaluateJavascript("document.execCommand('insertText',false,${JSONObject.quote(text)})", null)
    }

    private fun touch(action: Int, downTime: Long, time: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, time, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        webView.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun inject() = webView.evaluateJavascript(PAGE_HELPER, null)

    /** Called by the page's script on a binder thread. */
    private inner class Bridge {
        @JavascriptInterface
        fun onEditableFocus(editable: Boolean) {
            main.post { listener.onEditableFocus(editable) }
        }
    }

    /** Draws the WebView's current frame. Not attached anywhere; the SpatialPanel draws it into its bitmap. */
    private inner class MirrorView(context: Context) : View(context) {
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = 0xFF4DD0E1.toInt()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

        override fun onDraw(canvas: Canvas) {
            if (webView.width > 0 && webView.height > 0) {
                canvas.save()
                // View.draw() expects the parent to have applied the scroll offset already.
                canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
                webView.draw(canvas)
                canvas.restore()
            }
            canvas.drawRect(1.5f, 1.5f, width - 1.5f, height - 1.5f, frame)
        }
    }

    /** A WebView that reports when it has a new frame and never asks for the system keyboard. */
    class FrameWebView(context: Context) : WebView(context) {
        var onInvalidated: (() -> Unit)? = null

        override fun invalidate() {
            onInvalidated?.invoke()
            super.invalidate()
        }

        // No input connection: the system's soft keyboard has nothing to attach to. Typing arrives as key events.
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = null
    }

    private companion object {
        const val TAG = "XrBrowser"
        const val OFFSCREEN_MARGIN_PX = 4000
        const val TAP_HOLD_MS = 60L

        /**
         * Added to every page: tells the app when a text field gets focus (so the keyboard can open), and answers
         * "is there something tappable here?" for the cursor. Coordinates come in as WebView pixels.
         */
        val PAGE_HELPER = """
(function(){
  if (window.__xrb) return;
  var TAP = 'a[href],button,input:not([type=hidden]),textarea,select,label,summary,[onclick],' +
    '[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=switch],' +
    '[contenteditable=""],[contenteditable=true],[tabindex]:not([tabindex="-1"])';
  var NOT_TEXT = ['button','submit','reset','checkbox','radio','file','image','range','color','hidden'];
  function editable(e) {
    if (!e) return false;
    if (e.isContentEditable) return true;
    if (e.tagName === 'TEXTAREA') return !e.readOnly && !e.disabled;
    if (e.tagName === 'INPUT') return NOT_TEXT.indexOf((e.type || 'text').toLowerCase()) < 0 && !e.readOnly && !e.disabled;
    return false;
  }
  function tappable(e) {
    for (var i = 0; e && e.nodeType === 1 && i < 8; e = e.parentElement, i++) {
      if (e === document.body || e === document.documentElement) return false;
      if (e.matches && e.matches(TAP)) return true;
      try { if (getComputedStyle(e).cursor === 'pointer') return true; } catch (_) {}
    }
    return false;
  }
  function at(px, py) {
    var vv = window.visualViewport, s = vv ? vv.scale : 1, d = window.devicePixelRatio || 1;
    return document.elementFromPoint(px / (d * s) + (vv ? vv.offsetLeft : 0), py / (d * s) + (vv ? vv.offsetTop : 0));
  }
  function deepActive() {
    var e = document.activeElement;
    while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
    return e;
  }
  function activeEditable() { return editable(deepActive()); }
  var last = null;  // the text box you last typed in or tapped
  function caretToEnd(e) {
    try {
      if (e.isContentEditable) {
        var r = document.createRange(); r.selectNodeContents(e); r.collapse(false);
        var sel = window.getSelection(); sel.removeAllRanges(); sel.addRange(r);
      } else if (typeof e.value === 'string' && e.setSelectionRange) {
        e.setSelectionRange(e.value.length, e.value.length);
      }
    } catch (_) {}
  }
  // The box to type into: the focused one, else the last one used (focused again, caret at its end).
  function target() {
    var e = deepActive();
    if (editable(e)) { last = e; return e; }
    if (last && last.isConnected && editable(last)) { last.focus(); caretToEnd(last); return last; }
    var f = document.querySelector('#prompt-textarea, [contenteditable="true"], textarea, input[type=text], input[type=search], input:not([type])');
    if (f && editable(f)) { f.focus(); caretToEnd(f); last = f; return f; }
    return null;
  }
  window.__xrb = {
    probe: function(px, py, r) {
      if (tappable(at(px, py))) return 2;
      for (var k = 0; k < 8; k++) {
        var a = k * Math.PI / 4;
        if (tappable(at(px + r * Math.cos(a), py + r * Math.sin(a)))) return 1;
      }
      return 0;
    },
    activeEditable: activeEditable,
    refocus: function() { return !!target(); },
    insert: function(t) {
      var e = target();
      if (!e) return false;
      if (document.execCommand('insertText', false, t)) return true;
      // Very old-style fields: set the value directly and tell the page.
      if (typeof e.value === 'string') {
        var a = e.selectionStart || e.value.length, b = e.selectionEnd || a;
        var proto = Object.getPrototypeOf(e), setter = Object.getOwnPropertyDescriptor(proto, 'value');
        var v = e.value.slice(0, a) + t + e.value.slice(b);
        if (setter && setter.set) setter.set.call(e, v); else e.value = v;
        if (e.setSelectionRange) e.setSelectionRange(a + t.length, a + t.length);
        e.dispatchEvent(new Event('input', { bubbles: true }));
        return true;
      }
      return false;
    },
    del: function() {
      var e = target();
      if (!e) return false;
      return document.execCommand('delete', false);
    },
    fieldText: function() {
      var e = document.activeElement;
      while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
      if (!editable(e)) return null;
      var hint = e.getAttribute('placeholder') || e.getAttribute('aria-label') || e.getAttribute('title') || '';
      if (e.isContentEditable) { var t = e.innerText || ''; return { t: t, c: t.length, p: hint }; }
      var v = e.value || '', c = (typeof e.selectionStart === 'number') ? e.selectionStart : v.length;
      if ((e.type || '').toLowerCase() === 'password') v = v.replace(/./g, '\u2022');
      return { t: v, c: c, p: hint };
    }
  };
  document.addEventListener('focusin', function() {
    var e = deepActive();
    if (editable(e)) { last = e; if (window.XrBridge) XrBridge.onEditableFocus(true); }
  }, true);
  document.addEventListener('focusout', function() {
    setTimeout(function() { if (window.XrBridge) XrBridge.onEditableFocus(activeEditable()); }, 0);
  }, true);
})();
""".trimIndent()
    }
}
