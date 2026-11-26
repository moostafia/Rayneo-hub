package io.github.xrlink.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.view.Display
import android.view.WindowManager

/**
 * Mirroring on: captures the screen ([ScreenEncoder]) and serves it to the glasses ([LinkServer]), and passes
 * the focused text box from [InputService] to them. Runs as a foreground service (Android requires it for screen
 * capture), shown as a notification with a Stop button.
 */
class MirrorService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val main = Handler(android.os.Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var encoder: ScreenEncoder? = null
    private var server: LinkServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var voice: VoiceCommands? = null
    private var lastRotation = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("xrlink").also { it.start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        // Android requires the foreground service before the capture permission is used.
        startForeground(NOTIFICATION_ID, notification("Waiting for the glasses…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (data == null || projection != null) return START_NOT_STICKY
        val manager = getSystemService(MediaProjectionManager::class.java)
        val p = manager.getMediaProjection(code, data) ?: run { stopSelf(); return START_NOT_STICKY }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { Log.i(TAG, "screen capture stopped"); stopSelf() }
        }, handler)
        start(p)
        return START_NOT_STICKY
    }

    private fun start(p: MediaProjection) {
        val pin = MainActivity.pin(this)
        val s = LinkServer(this, pin, object : LinkServer.Listener {
            override fun onViewer(connected: Boolean, address: String) {
                status = if (connected) "Glasses connected ($address)" else "Waiting for the glasses…"
                updateNotification(status)
                if (connected) handler.post { encoder?.onViewerJoined() }
                // Voice tapping listens to the glasses' microphone while they are connected.
                main.post { if (connected) voice?.start() else voice?.stop() }
            }
            override fun onViewerWantsKeyFrame() { handler.post { encoder?.onViewerJoined() } }
            override fun onAudio(pcm: ByteArray) { voice?.onAudio(pcm) }
        })
        server = s
        voice = VoiceCommands(this, object : VoiceCommands.Output {
            override fun showMarks(marks: List<InputService.Mark>) { handler.post { s.sendMarks(marks) } }
            override fun showVoice(numberMode: Boolean, heard: String) { handler.post { s.sendVoice(numberMode, heard) } }
        })
        val e = ScreenEncoder(p, object : ScreenEncoder.Sink {
            override fun onVideoSize(width: Int, height: Int) = s.sendVideoSize(width, height)
            override fun onFrame(flags: Int, ptsUs: Long, data: ByteArray) {
                if (s.hasViewer) s.sendFrame(flags, ptsUs, data)
            }
        })
        encoder = e
        handler.post {
            startEncoder()
            runCatching { s.start() }.onFailure { Log.e(TAG, "server: $it"); status = "Could not open port: $it" }
        }
        // Rotating the phone changes the picture's shape: restart the encoder at the new size.
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
        InputService.fieldListener = { editable, caret, text -> s.sendField(editable, caret, text) }
        // Keep the screen from switching off while the glasses watch (the capture would go black).
        @Suppress("DEPRECATION")
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "XrLink:mirror")
            .also { it.acquire(4 * 60 * 60 * 1000L) }
        status = "Waiting for the glasses…"
    }

    private fun startEncoder() {
        val wm = getSystemService(WindowManager::class.java)
        val bounds = wm.currentWindowMetrics.bounds
        lastRotation = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
        encoder?.start(bounds.width(), bounds.height(), resources.displayMetrics.densityDpi, MAX_SIDE, handler)
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val rotation = getSystemService(DisplayManager::class.java).getDisplay(displayId)?.rotation ?: return
            if (rotation != lastRotation) startEncoder()
        }
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
    }

    override fun onDestroy() {
        runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) }
        InputService.fieldListener = null
        voice?.stop()
        running = false
        server?.stop()
        encoder?.stop()
        projection?.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        thread.quitSafely()
        status = "Stopped"
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Mirroring", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, MirrorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("XR Link is mirroring your screen")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun updateNotification(text: String) =
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))

    companion object {
        private const val TAG = "XrLink"
        private const val CHANNEL = "mirror"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "stop"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        /** Long side of the video in pixels: plenty for the glasses (640 x 480 per eye). */
        private const val MAX_SIDE = 1280

        /** Shown in the app. */
        @Volatile var status = "Off"
            private set
        @Volatile var running = false
            private set

        fun start(context: Context, resultCode: Int, data: Intent) {
            running = true
            context.startForegroundService(Intent(context, MirrorService::class.java)
                .putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data))
        }

        fun stop(context: Context) {
            running = false
            context.startService(Intent(context, MirrorService::class.java).setAction(ACTION_STOP))
        }
    }
}
