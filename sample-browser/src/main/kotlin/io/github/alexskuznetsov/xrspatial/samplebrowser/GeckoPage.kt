package io.github.alexskuznetsov.xrspatial.samplebrowser

import android.app.Activity
import android.net.Uri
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
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoDisplay
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.GeckoSessionSettings

/**
 * The page, rendered by GeckoView: Firefox's engine, bundled with the app, so it is current whatever WebView the
 * glasses ship (theirs is from 2021). Gecko draws straight into the page panel's GPU surface on its own, takes the
 * glasses' touch input as touches, and types through its own text input (the path a hardware keyboard uses).
 */
class GeckoPage(
    private val activity: Activity,
    override val widthPx: Int,
    override val heightPx: Int,
    /** Page pixels per CSS pixel: the page is [widthPx] / this CSS pixels wide, as a website sees it. */
    private val density: Float,
    private val listener: PageEngine.Listener,
) : PageEngine {
    private val main = Handler(Looper.getMainLooper())
    private val runtime = runtime(activity, density)
    private val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)

    // A view in the window for Gecko's text input to belong to (it never shows; our keyboard types).
    private val inputView = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }

    private var surface: Surface? = null
    private var surfaceAttached = false
    private var display: GeckoDisplay? = null
    private var session: GeckoSession = newSession()

    private var currentUrl = ""
    override val url: String get() = currentUrl
    private var canGoBack = false
    private var canGoForward = false
    private var editableFocused = false
    private var connection: InputConnection? = null

    override var textZoom: Int
        get() = (runtime.settings.fontSizeFactor * 100f).toInt()
        set(value) { runtime.settings.setFontSizeFactor(value.coerceIn(50, 250) / 100f) }

    override fun attach() {
        activity.addContentView(inputView, FrameLayout.LayoutParams(1, 1))
        inputView.translationX = -4000f  // off-screen: it only gives Gecko's text input a window to belong to
    }

    private fun newSession(): GeckoSession {
        val s = GeckoSession(GeckoSessionSettings.Builder()
            .usePrivateMode(false)  // keep sign-ins
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .suspendMediaWhenInactive(false)
            .build())
        s.setNavigationDelegate(navigation)
        s.setProgressDelegate(progress)
        s.setContentDelegate(content)
        s.setPermissionDelegate(permissions)
        s.setPromptDelegate(prompts)
        s.textInput.setView(inputView)
        s.textInput.setDelegate(textInput)
        s.open(runtime)
        display = s.acquireDisplay()
        surfaceAttached = false
        surface?.let { attachSurface(it, s) }
        s.setActive(true)
        s.setFocused(true)
        return s
    }

    // ---- drawing: Gecko renders into the panel's surface by itself ----

    override fun setSurface(surface: Surface?) {
        this.surface = surface
        val d = display ?: return
        if (surfaceAttached) { d.surfaceDestroyed(); surfaceAttached = false }
        if (surface != null) attachSurface(surface, session)
    }

    private fun attachSurface(s: Surface, forSession: GeckoSession) {
        val d = display ?: return
        d.surfaceChanged(GeckoDisplay.SurfaceInfo.Builder(s).size(widthPx, heightPx).build())
        surfaceAttached = true
        forSession.setActive(true)
    }

    // ---- navigation ----

    override fun open(input: String) {
        if (input.isNotBlank()) session.loadUri(addressToUrl(input))
    }

    override fun back() { if (canGoBack) session.goBack() }
    override fun forward() { if (canGoForward) session.goForward() }
    override fun reload() = session.reload()

    // ---- touch: the glasses' taps and swipes become a finger on the page ----

    override fun tap(x: Float, y: Float) {
        session.setFocused(true)
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, down, down, x, y)
        main.postDelayed({ touch(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), x, y) }, TAP_HOLD_MS)
    }

    private var dragging = false
    private var dragDown = 0L
    private var dragX = 0f
    private var dragStartY = 0f
    private var dragY = 0f

    override fun beginDrag(x: Float, y: Float) {
        if (dragging) endDrag()
        dragDown = SystemClock.uptimeMillis()
        dragX = x; dragStartY = y; dragY = y
        touch(MotionEvent.ACTION_DOWN, dragDown, dragDown, x, y)
        dragging = true
    }

    override fun moveDrag(offset: Float) {
        if (!dragging) return
        dragY = dragStartY + offset
        touch(MotionEvent.ACTION_MOVE, dragDown, SystemClock.uptimeMillis(), dragX, dragY)
    }

    override fun endDrag() {
        if (!dragging) return
        touch(MotionEvent.ACTION_UP, dragDown, SystemClock.uptimeMillis(), dragX, dragY)
        dragging = false
    }

    override fun cancelDrag() {
        if (!dragging) return
        touch(MotionEvent.ACTION_CANCEL, dragDown, SystemClock.uptimeMillis(), dragX, dragY)
        dragging = false
    }

    private fun touch(action: Int, downTime: Long, time: Long, x: Float, y: Float) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f })
        val event = MotionEvent.obtain(downTime, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0)
        session.panZoomController.onTouchEvent(event)
        event.recycle()
    }

    // ---- typing: like a hardware keyboard, the path every site handles ----

    override fun type(text: String) {
        session.setFocused(true)
        val unmapped = StringBuilder()
        for (c in text) {
            val events = keys.getEvents(charArrayOf(c))
            if (events == null) { unmapped.append(c); continue }
            flushUnmapped(unmapped)
            for (e in events) key(e)
        }
        flushUnmapped(unmapped)
    }

    // Characters with no key (emoji, accents) go in like an IME would put them.
    private fun flushUnmapped(text: StringBuilder) {
        if (text.isEmpty()) return
        val t = text.toString()
        text.clear()
        withConnection { it.commitText(t, 1) }
    }

    override fun backspace() = press(KeyEvent.KEYCODE_DEL)
    override fun enter() = press(KeyEvent.KEYCODE_ENTER)

    private fun press(code: Int) {
        session.setFocused(true)
        val t = SystemClock.uptimeMillis()
        key(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        key(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    private fun key(e: KeyEvent) {
        if (e.action == KeyEvent.ACTION_DOWN) session.textInput.onKeyDown(e.keyCode, e)
        else session.textInput.onKeyUp(e.keyCode, e)
    }

    override fun checkFocusedField() = listener.onEditableFocus(editableFocused)

    // Gecko does not answer "is there a link here?"; the cursor stays at its middle brightness over the page.
    override fun probe(x: Float, y: Float, radius: Float, answer: (Int) -> Unit) = answer(1)

    override fun readField(answer: (PageEngine.FieldText?) -> Unit) {
        if (!editableFocused) { answer(null); return }
        withConnection { ic ->
            val extracted: ExtractedText? = ic.getExtractedText(ExtractedTextRequest(), 0)
            val field = extracted?.text?.let {
                PageEngine.FieldText(it.toString(), extracted.startOffset + extracted.selectionStart, "")
            }
            main.post { answer(field) }
        }
    }

    // Gecko's input connection must be used on its own handler thread.
    private fun withConnection(block: (InputConnection) -> Unit) {
        val input = session.textInput
        input.getHandler(main).post {
            val ic = connection ?: input.onCreateInputConnection(EditorInfo()).also { connection = it }
            if (ic != null) runCatching { block(ic) }.onFailure { Log.w(TAG, "text input: $it") }
        }
    }

    // ---- lifecycle ----

    override fun onResume() = session.setActive(true)
    override fun onPause() = session.setActive(false)

    override fun destroy() {
        main.removeCallbacksAndMessages(null)
        runCatching { if (surfaceAttached) display?.surfaceDestroyed() }
        runCatching { display?.let { session.releaseDisplay(it) } }
        session.close()
    }

    // The engine's content process crashed or was killed (low memory): a fresh session on the same page.
    private fun recover() {
        Log.w(TAG, "page engine stopped; starting a new session on $currentUrl")
        runCatching { if (surfaceAttached) display?.surfaceDestroyed() }
        runCatching { session.close() }
        connection = null
        editableFocused = false
        session = newSession()
        if (currentUrl.isNotEmpty()) session.loadUri(currentUrl)
    }

    // ---- delegates ----

    private val navigation = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(session: GeckoSession, url: String?,
                                      perms: MutableList<PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
            currentUrl = url ?: ""
            listener.onUrlChanged(currentUrl)
        }
        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { this@GeckoPage.canGoBack = canGoBack }
        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { this@GeckoPage.canGoForward = canGoForward }
        // Only web pages: links into other apps would take the window's focus and pause the 3D view.
        override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
            val scheme = Uri.parse(request.uri).scheme?.lowercase()
            val ok = scheme in setOf("http", "https", "about", "data", "blob", "javascript", "resource", "moz-extension")
            if (!ok) Log.i(TAG, "blocked link ${request.uri}")
            return GeckoResult.fromValue(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }
        // "Open in a new window" (target=_blank, sign-in pop-ups): open it here instead.
        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            session.loadUri(uri)
            return null
        }
    }

    private val progress = object : GeckoSession.ProgressDelegate {
        override fun onProgressChange(session: GeckoSession, progress: Int) = listener.onProgress(progress)
        override fun onPageStop(session: GeckoSession, success: Boolean) = listener.onProgress(100)
    }

    private val content = object : GeckoSession.ContentDelegate {
        override fun onCrash(session: GeckoSession) { main.post { recover() } }
        override fun onKill(session: GeckoSession) { main.post { recover() } }
    }

    private val permissions = object : PermissionDelegate {
        override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<String>?,
                                                 callback: PermissionDelegate.Callback) {
            if (permissions.isNullOrEmpty()) { callback.grant(); return }
            listener.onAndroidPermissions(permissions) { ok -> if (ok) callback.grant() else callback.reject() }
        }

        override fun onMediaPermissionRequest(session: GeckoSession, uri: String, video: Array<MediaSource>?,
                                              audio: Array<MediaSource>?, callback: PermissionDelegate.MediaCallback) {
            val host = Uri.parse(uri).host.orEmpty()
            listener.onMediaRequest(host, audio != null, video != null) { ok ->
                if (!ok) { callback.reject(); return@onMediaRequest }
                val camera = video?.firstOrNull { it.source == MediaSource.SOURCE_CAMERA } ?: video?.firstOrNull()
                val mic = audio?.firstOrNull { it.source == MediaSource.SOURCE_MICROPHONE } ?: audio?.firstOrNull()
                callback.grant(camera, mic)
            }
        }

        override fun onContentPermissionRequest(session: GeckoSession,
                                                perm: PermissionDelegate.ContentPermission): GeckoResult<Int> {
            val allow = perm.permission in setOf(PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE, PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
                PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS, PermissionDelegate.PERMISSION_STORAGE_ACCESS)
            return GeckoResult.fromValue(if (allow) PermissionDelegate.ContentPermission.VALUE_ALLOW
                else PermissionDelegate.ContentPermission.VALUE_DENY)
        }
    }

    // Dialogs a page opens would need a 2D window; they are answered here (alerts closed, confirms cancelled).
    private val prompts = object : PromptDelegate {
        override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptResponse> {
            val result = GeckoResult<PromptResponse>()
            listener.onChooseFile(prompt.mimeTypes?.toList().orEmpty()) { uri ->
                result.complete(if (uri == null) prompt.dismiss() else prompt.confirm(activity, uri))
            }
            return result
        }
        override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt): GeckoResult<PromptResponse> {
            Log.i(TAG, "page alert: ${prompt.message}")
            return GeckoResult.fromValue(prompt.dismiss())
        }
        override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt): GeckoResult<PromptResponse> =
            GeckoResult.fromValue(prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE))
        override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt): GeckoResult<PromptResponse> =
            GeckoResult.fromValue(prompt.dismiss())
        override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptResponse> =
            GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))
        override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptResponse> =
            GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))  // opened in this page by onNewSession
        override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt): GeckoResult<PromptResponse> =
            GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))
        override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt): GeckoResult<PromptResponse> =
            GeckoResult.fromValue(prompt.dismiss())  // drop-down lists: not supported yet
    }

    // Gecko tells us when a text box gains or loses focus (that is when a phone would show its keyboard).
    private val textInput = object : GeckoSession.TextInputDelegate {
        override fun showSoftInput(session: GeckoSession) {
            editableFocused = true
            listener.onEditableFocus(true)
        }
        override fun hideSoftInput(session: GeckoSession) {
            editableFocused = false
            listener.onEditableFocus(false)
        }
        override fun restartInput(session: GeckoSession, reason: Int) {
            connection = null  // a new box: a new connection to it
            if (reason == GeckoSession.TextInputDelegate.RESTART_REASON_BLUR) {
                editableFocused = false
                listener.onEditableFocus(false)
            }
        }
    }

    private companion object {
        const val TAG = "XrBrowser"
        const val TAP_HOLD_MS = 60L
        private var shared: GeckoRuntime? = null

        // One engine per app process, created on first use.
        fun runtime(activity: Activity, density: Float): GeckoRuntime = shared ?: GeckoRuntime.create(
            activity.applicationContext,
            GeckoRuntimeSettings.Builder()
                .javaScriptEnabled(true)
                .consoleOutput(true)
                .displayDensityOverride(density)
                .displayDpiOverride((density * 160).toInt())
                .doubleTapZoomingEnabled(false)
                .inputAutoZoomEnabled(false)
                .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_LIGHT)
                .build(),
        ).also { shared = it }
    }
}
