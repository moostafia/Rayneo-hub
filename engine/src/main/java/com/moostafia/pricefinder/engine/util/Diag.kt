package com.moostafia.pricefinder.engine.util

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small in-memory diagnostics log (last 400 lines) that the app can show or copy. Also goes to Logcat. */
object Diag {
    private const val TAG = "PriceFinder"
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    fun log(msg: String) {
        Log.i(TAG, msg)
        synchronized(lines) {
            lines.addLast(fmt.format(Date()) + "  " + msg)
            while (lines.size > 400) lines.removeFirst()
        }
    }

    fun dump(): String = synchronized(lines) { lines.joinToString("\n") }
    fun clear() = synchronized(lines) { lines.clear() }
}
