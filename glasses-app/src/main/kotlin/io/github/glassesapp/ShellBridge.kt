package io.github.glassesapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log

/**
 * The line to the helper that runs on the glasses with adb's rights (started by tools\glasses-report\
 * app_windows_on.bat, until the next restart of the glasses). An ordinary app may make a private screen but may
 * not put another app on it, nor tap there; adb's shell user may. So the helper carries out the few commands
 * this app asks for: start an app on a display, tap or swipe or press Back there, stop an app. The helper itself
 * refuses anything else.
 *
 * The line is the glasses' own log: a command is a log line under the tag [CMD_TAG], stamped with the time, and
 * the helper follows that tag. The helper answers a "ping" with a broadcast, which is how [connected] is known.
 * (The first version used a socket on the loopback address; the helper never managed to connect to it.)
 */
class ShellBridge {
    @Volatile private var heardAt = 0L
    private var context: Context? = null
    /** Whether a helper has answered since this app started. */
    val connected: Boolean get() = heardAt != 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (heardAt == 0L) Log.i(TAG, "app windows: the helper is there")
            heardAt = System.currentTimeMillis()
        }
    }

    fun start(context: Context) {
        if (this.context != null) return
        this.context = context.applicationContext
        context.applicationContext.registerReceiver(receiver, IntentFilter(HERE))
        Log.i(TAG, "app windows: asking whether the helper is there")
        ping()
    }

    fun stop() {
        context?.let { runCatching { it.unregisterReceiver(receiver) } }
        context = null
    }

    /** Asks the helper to say it is there (it answers within a second or so). */
    fun ping() { Log.i(CMD_TAG, "${System.currentTimeMillis() / 1000} ping") }

    /** Sends one command line; false when no helper has been heard from. */
    fun send(line: String): Boolean {
        Log.i(CMD_TAG, "${System.currentTimeMillis() / 1000} $line")
        Log.i(TAG, "app windows: > $line")
        return connected
    }

    companion object {
        private const val TAG = "XrPhone"
        const val CMD_TAG = "GwCmd"
        const val HERE = "io.github.glassesapp.HELPER_HERE"
    }
}
