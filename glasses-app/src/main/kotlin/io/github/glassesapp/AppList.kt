package io.github.glassesapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import java.util.concurrent.Executors

/**
 * The apps on the glasses that can be opened: RayNeo's own (camera, gallery, recorder, notes, settings) and
 * anything sideloaded, from Android's list of launchable activities. The Glasses App's own launcher window shows
 * these and opens one when it is tapped.
 *
 * An opened app runs on the glasses themselves and takes the whole display, with the bubble paused behind it
 * (an ordinary app can't draw another app's screen into a floating panel — only the phone's screen floats,
 * because the phone sends a video of itself). Home, or coming back, returns to the bubble.
 *
 * The list and the icons are gathered off the main thread; [onReady] is called on the main thread when they are.
 */
class AppList(private val context: Context) {
    class Entry(val label: String, val component: ComponentName, val rayneo: Boolean) {
        @Volatile var icon: Bitmap? = null
    }

    @Volatile var entries: List<Entry> = emptyList()
        private set
    @Volatile var loading = false
        private set
    @Volatile var onChanged: (() -> Unit)? = null
    /**
     * Set for a list that comes from elsewhere (the phone's apps, for the Hub): [refresh] then calls this to ask
     * for them, and they arrive through [setRemote], instead of the glasses' own apps being read.
     */
    var remoteRefresh: (() -> Unit)? = null

    /** The entries of a list that comes from elsewhere (main thread). */
    fun setRemote(list: List<Entry>) { entries = list; loading = false; onChanged?.invoke() }

    /** A list from elsewhere has nothing to show for now (not connected, not allowed): empty, and not loading. */
    fun clearRemote() { entries = emptyList(); loading = false; onChanged?.invoke() }

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()

    /** Reads the launchable apps (once; call [refresh] to read again). Cheap to call when already loaded. */
    fun load() {
        if (entries.isNotEmpty() || loading) return
        refresh()
    }

    fun refresh() {
        remoteRefresh?.let { ask -> loading = true; onChanged?.invoke(); ask(); return }
        loading = true
        work.execute {
            val list = runCatching { gather() }.onFailure { Log.w(TAG, "app list: $it") }.getOrDefault(emptyList())
            main.post { entries = list; loading = false; onChanged?.invoke() }
            // The icons after the list, so the grid shows at once and fills in.
            for (e in list) {
                if (e.icon == null) {
                    val b = runCatching { iconOf(e.component) }.getOrNull()
                    if (b != null) { e.icon = b; main.post { onChanged?.invoke() } }
                }
            }
        }
    }

    private fun gather(): List<Entry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val mine = context.packageName
        return pm.queryIntentActivities(intent, 0)
            .asSequence()
            .mapNotNull { ri ->
                val ai = ri.activityInfo ?: return@mapNotNull null
                if (ai.packageName == mine) return@mapNotNull null  // not ourselves
                val label = ri.loadLabel(pm)?.toString()?.ifBlank { ai.packageName } ?: ai.packageName
                Entry(label, ComponentName(ai.packageName, ai.name), isRayneo(ai.packageName))
            }
            // Sideloaded (yours) first, then RayNeo's; alphabetical within each.
            .sortedWith(compareBy({ it.rayneo }, { it.label.lowercase() }))
            .toList()
    }

    private fun iconOf(component: ComponentName): Bitmap {
        val d: Drawable = context.packageManager.getActivityIcon(component)
        val b = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        d.setBounds(0, 0, ICON, ICON)
        d.draw(c)
        return b
    }

    /** Opens [component]'s app. It takes the whole display; the bubble is behind it until the wearer comes back. */
    fun launch(component: ComponentName): Boolean = runCatching {
        context.startActivity(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        Log.i(TAG, "launched $component")
        true
    }.onFailure { Log.w(TAG, "couldn't launch $component: $it") }.getOrDefault(false)

    companion object {
        private const val TAG = "XrPhone"
        const val ICON = 96
        private fun isRayneo(pkg: String) =
            pkg.contains("rayneo") || pkg.contains("ffalcon") || pkg.contains("leiniao") ||
            pkg.contains("mercury") || pkg.startsWith("com.iap.mobile")
    }
}
