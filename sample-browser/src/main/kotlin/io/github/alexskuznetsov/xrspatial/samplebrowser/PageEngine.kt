package io.github.alexskuznetsov.xrspatial.samplebrowser

import android.net.Uri
import android.view.Surface

/**
 * The web engine behind the floating page. Two exist: [GeckoPage] (Firefox's engine, bundled with the app, so
 * always modern) and [OffscreenBrowser] (the glasses' built-in Android WebView, version 95 on the X3 Pro).
 * Main thread only. Coordinates are page pixels: (0, 0) is the top-left of the page panel.
 */
interface PageEngine {
    val widthPx: Int
    val heightPx: Int
    val url: String
    /** Text size in percent (100 = normal). */
    var textZoom: Int

    /** Puts what the engine needs into the Activity's window; after the window's content view is set. */
    fun attach()
    /** Where the page is drawn: the page panel's GPU surface (null while there is none). */
    fun setSurface(surface: Surface?)
    /** For engines the app has to draw (WebView): draw a new frame now. Others draw by themselves. */
    fun redraw() {}
    /** True once since the page changed, for engines the app has to draw. */
    fun consumeDirty(): Boolean = false

    /** A URL, a bare domain ("bbc.com") or search words. */
    fun open(input: String)
    fun back()
    fun forward()
    fun reload()

    fun tap(x: Float, y: Float)
    fun beginDrag(x: Float, y: Float)
    fun moveDrag(offset: Float)
    fun endDrag()
    fun cancelDrag()

    fun type(text: String)
    fun backspace()
    fun enter()
    /** Answers through [Listener.onEditableFocus] whether a text box has focus. */
    fun checkFocusedField()
    /** 2 = something tappable at (x, y), 1 = near, 0 = nothing (as far as the engine can tell). */
    fun probe(x: Float, y: Float, radius: Float, answer: (Int) -> Unit)
    fun readField(answer: (FieldText?) -> Unit)

    fun onResume()
    fun onPause()
    fun destroy()

    /** What the focused text box holds: text, caret position and its placeholder. */
    class FieldText(val text: String, val caret: Int, val hint: String)

    interface Listener {
        fun onUrlChanged(url: String)
        fun onProgress(percent: Int)
        /** A text box on the page gained (true) or lost (false) focus. */
        fun onEditableFocus(editable: Boolean)
        /** The page at [host] wants the microphone and/or camera; answer whether to allow it. */
        fun onMediaRequest(host: String, audio: Boolean, video: Boolean, answer: (Boolean) -> Unit)
        /** The engine needs these Android permissions (it asks before using the microphone or camera). */
        fun onAndroidPermissions(permissions: Array<String>, answer: (Boolean) -> Unit)
        /** The page's upload button: [accept] are its MIME types or extensions; deliver a file, or null. */
        fun onChooseFile(accept: List<String>, deliver: (Uri?) -> Unit)
    }
}

/** What the address bar means: "bbc.com" -> https://bbc.com, "how tall is everest" -> a search. */
fun addressToUrl(input: String): String {
    val text = input.trim()
    return when {
        text.contains("://") || text.startsWith("about:") -> text
        !text.contains(' ') && text.contains('.') -> "https://$text"
        else -> "https://www.google.com/search?q=" + Uri.encode(text)
    }
}
