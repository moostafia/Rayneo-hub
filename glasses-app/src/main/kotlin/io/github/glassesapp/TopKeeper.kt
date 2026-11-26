package io.github.glassesapp

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Log

/**
 * Keeps RayNeo's launcher from closing the app in a floating window.
 *
 * The launcher's rule (its BackgroundAppManager): the glasses' system writes the package of the app "in front"
 * to the secure setting "top_app"; each time that changes, the launcher waits two seconds and then force-stops
 * every app that was in front before — unless that app is in front again at that moment, or is on the
 * launcher's own list of protected names while a phone is paired with it.
 *
 * This app is installed under one of those protected names (see applicationId in build.gradle.kts), so the
 * launcher leaves it alone. The window's app is not, so while a window is open this keeps the window's app
 * named as "in front": whenever the system names this app instead (a tap on the temple, or a tap landing in the
 * window both cause a focus change), the name is put straight back, well inside the launcher's two seconds.
 * When something else comes in front (Home, the lock screen) it is left alone.
 *
 * All of this runs on its own thread, never the main one: a settings read or write is a round trip to the
 * system, and doing it on the render thread made a tap into a window hitch. start()/stop() may be called from
 * any thread. Needs WRITE_SECURE_SETTINGS, which app_windows_on.bat grants.
 */
class TopKeeper(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val me = app.packageName
    private val bg = HandlerThread("top-keeper").apply { start() }
    private val handler = Handler(bg.looper)
    @Volatile private var other: String? = null
    @Volatile private var writes = 0
    /** True when the system refused the write (the permission isn't granted). */
    @Volatile var refused = false
        private set

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = hold()
    }

    /** Begin keeping [pkg] named as the app in front. Safe to call from any thread. */
    fun start(pkg: String) = handler.post {
        stopInner()
        other = pkg; writes = 0; refused = false
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY), false, observer)
        Log.i(TAG, "app windows: keeping $pkg in front for the launcher (in front now: ${read()})")
        hold()
    }

    /** Stop; hand the "in front" name back so the launcher's picture is true again. Safe from any thread. */
    fun stop() = handler.post { stopInner() }

    private fun stopInner() {
        val o = other ?: return
        other = null
        runCatching { resolver.unregisterContentObserver(observer) }
        if (read() == o) write(me)
        Log.i(TAG, "app windows: stopped keeping $o in front ($writes times put back)")
    }

    private fun hold() {
        val o = other ?: return
        if (read() == me) { write(o); writes++ }
    }

    private fun read(): String? = runCatching { Settings.Secure.getString(resolver, KEY) }.getOrNull()

    private fun write(pkg: String) {
        runCatching { Settings.Secure.putString(resolver, KEY, pkg) }
            .onFailure { if (!refused) Log.w(TAG, "app windows: can't name the app in front ($it); run app_windows_on.bat"); refused = true }
    }

    companion object {
        private const val TAG = "XrPhone"
        private const val KEY = "top_app"
    }
}
