package io.github.phoneapp

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import io.github.xrlink.protocol.ShopLink
import java.io.ByteArrayOutputStream

/**
 * The glasses' Maps arrow: reads Google Maps' turn-by-turn notification (the next turn's arrow, how far to it, what
 * to do there) and hands it to [listener]. Needs Notification access for Phone App, switched on once in Android's
 * settings (Phone App has a button that goes there). Only Google Maps' notifications are read; the rest are ignored.
 */
class NavWatcher : NotificationListenerService() {
    /** One turn-by-turn step; [active] false when the route ended. */
    class Step(val active: Boolean, val distance: String, val instruction: String, val arrowPng: ByteArray?)

    override fun onListenerConnected() {
        Log.i(TAG, "maps arrow: reading Google Maps' notifications")
        connected = true
        runCatching { activeNotifications?.filter { it.packageName == ShopLink.MAPS_PACKAGE }?.forEach { onNotificationPosted(it) } }
    }

    override fun onListenerDisconnected() { connected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != ShopLink.MAPS_PACKAGE || !sbn.isOngoing) return
        val n = sbn.notification
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (e.getCharSequence(Notification.EXTRA_TEXT) ?: e.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        val png = arrow(n)
        val step = Step(true, title.take(40), text.take(120), png)
        // The same step again (Maps re-posts often): not passed on.
        if (last?.let { it.active && it.distance == step.distance && it.instruction == step.instruction } == true) return
        last = step
        mapsKey = sbn.key
        Log.i(TAG, "maps arrow: \"${step.distance}\" · \"${step.instruction}\"" + if (png == null) " (no arrow picture)" else "")
        listener?.invoke(step)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.key != mapsKey) return
        mapsKey = null
        last = Step(false, "", "", null)
        Log.i(TAG, "maps arrow: the route ended")
        listener?.invoke(last!!)
    }

    // The turn arrow: Maps puts it in the notification's large icon.
    private fun arrow(n: Notification): ByteArray? = runCatching {
        val icon: Icon = n.getLargeIcon() ?: return null
        val d = icon.loadDrawable(this) ?: return null
        val b = (d as? BitmapDrawable)?.bitmap ?: Bitmap.createBitmap(d.intrinsicWidth.coerceIn(1, 256), d.intrinsicHeight.coerceIn(1, 256), Bitmap.Config.ARGB_8888)
            .also { bm -> d.setBounds(0, 0, bm.width, bm.height); d.draw(Canvas(bm)) }
        val small = if (b.width > 160 || b.height > 160) Bitmap.createScaledBitmap(b, 160, 160 * b.height / b.width.coerceAtLeast(1), true) else b
        ByteArrayOutputStream(8 * 1024).also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }.getOrNull()

    companion object {
        private const val TAG = "XrLink"
        /** Called (on the main thread) with each new step. */
        @Volatile var listener: ((Step) -> Unit)? = null
        /** The step showing now (to send when the glasses switch the arrow on). */
        @Volatile var last: Step? = null
        @Volatile var connected = false
        private var mapsKey: String? = null

        /** Whether Phone App has Notification access (the Maps arrow needs it). */
        fun allowed(context: Context): Boolean {
            val me = ComponentName(context, NavWatcher::class.java).flattenToString()
            return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().split(':').any { it == me }
        }
    }
}
