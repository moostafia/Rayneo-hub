package io.github.phoneapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import io.github.xrlink.protocol.AiLink
import io.github.xrlink.protocol.ShopLink
import io.github.xrlink.protocol.LinkMessage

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
    // Pocket mode: by itself when the proximity sensor is covered a while with the glasses connected (a setting).
    private val blackoutAuto: Boolean get() = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE).getBoolean("pocket_auto", true)
    private var viewerOn = false
    private var nearSince = 0L
    private var proximityOn = false
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private var voice: VoiceCommands? = null
    private var ai: AiEye? = null
    private var hub: Hub? = null
    private var lastRotation = -1
    @Volatile private var videoPaused = false  // the glasses have the screen folded up
    /** How big a picture the glasses want (long side, pixels); each connection may ask anew. */
    @Volatile private var maxSide = MAX_SIDE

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
                viewerOn = connected
                main.post { watchPocket(); if (connected) tellBlackout() else InputService.instance?.blackout(false) }
                if (connected) handler.post {
                    // Every pair of glasses starts with the screen open; they say so if they have it folded up.
                    if (videoPaused) { videoPaused = false; startEncoder() }
                    encoder?.onViewerJoined()
                }
                // Voice tapping listens to the glasses' microphone while they are connected.
                main.post { if (connected) voice?.start() else voice?.stop() }
                if (!connected) ai?.reset()  // A Eye starts again from off with the next pair of glasses
                hub?.onViewer(connected)       // and the Hub's windows close with the glasses that had them
            }
            override fun onViewerWantsKeyFrame() { encoder?.onViewerNeedsPicture() }
            override fun onNetwork(slow: Boolean) { encoder?.let { if (slow) it.slower() else it.faster() }; hub?.network(slow) }
            override fun onHub(message: LinkMessage) { hub?.onMessage(message) }
            override fun onWindowsNeedKeyFrames() { hub?.keyFrames() }
            override fun onShop(message: LinkMessage) {
                val d = message.body()
                when (message.type) {
                    ShopLink.MORE -> { val id = d.readInt(); ai?.shopMore(id) }
                    ShopLink.NAV_WATCH -> { val on = d.readBoolean(); handler.post { navWatch(on) } }
                }
            }
            override fun onAudio(pcm: ByteArray) { voice?.onAudio(pcm) }
            override fun onAi(message: LinkMessage) = aiMessage(message)
            override fun onVideoPause(paused: Boolean) {
                if (paused == videoPaused) return
                videoPaused = paused
                Log.i(TAG, if (paused) "the glasses folded the screen up: no pictures until they open it" else "the glasses opened the screen: pictures again")
                if (paused) server?.videoLive = false
                handler.post { if (paused) encoder?.pause() else startEncoder() }
            }
            override fun onVideoDetail(side: Int) {
                if (side == maxSide) return
                maxSide = side
                Log.i(TAG, "the glasses asked for a picture up to $side pixels along its long side")
                handler.post { encoder?.resetLevel(); if (!videoPaused) startEncoder() }
            }
            override fun onBlackout(on: Boolean) { main.post { setBlackout(on, "the glasses") } }
            override fun onBlackoutAuto(on: Boolean) {
                getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE).edit().putBoolean("pocket_auto", on).apply()
                Log.i(TAG, "pocket mode by itself when pocketed: " + if (on) "on" else "off")
            }
        })
        InputService.blackoutListener = { on, byTaps ->
            if (byTaps) Log.i(TAG, "pocket mode lifted by three two-finger taps on the phone")
            handler.post { s.sendBlackout(on, "") }
        }
        InputService.trackpadListener = { what, dx, dy -> handler.post { s.sendTrackpad(what, dx, dy) } }  // off the main thread
        server = s
        // The Hub: phone apps in windows of their own on the glasses (needs Shizuku; see Hub).
        hub = Hub(this, object : Hub.Output {
            override fun send(type: Int, body: (java.io.DataOutputStream) -> Unit) {
                s.sendHub(type, body)  // on the Hub's own thread: the app list and its icons may take their time
            }
            override fun frame(window: Int, flags: Int, ptsUs: Long, data: ByteArray) {
                if (s.hasViewer) s.sendWindowFrame(window, flags, ptsUs, data)
            }
        })
        // A Eye: names what the glasses' camera looks at, and looks locked pictures up. Its answers go out on
        // the link's thread, like everything else sent to the glasses.
        ai = AiEye(this, object : AiEye.Output {
            override fun label(text: String, sure: Float) {
                handler.post { s.sendAi(AiLink.LABEL) { d -> d.writeUTF(text.take(80)); d.writeFloat(sure) } }
            }
            override fun status(text: String) { handler.post { s.sendAi(AiLink.STATUS) { d -> d.writeUTF(text.take(200)) } } }
            override fun result(kind: Int, id: Int, ok: Boolean, title: String, text: String) {
                handler.post {
                    s.sendAi(AiLink.RESULT) { d -> d.writeInt(kind); d.writeInt(id); d.writeBoolean(ok); d.writeUTF(title.take(80)); d.writeUTF(text.take(6000)) }
                }
            }
            override fun shopList(id: Int, item: String, place: String, page: Int, rows: List<ShopLink.Row>) {
                handler.post {
                    s.sendAi(ShopLink.LIST) { d -> d.writeInt(id); d.writeUTF(item.take(80)); d.writeUTF(place.take(80)); d.writeInt(page); ShopLink.writeRows(d, rows) }
                }
            }
        })
        // The Maps arrow: Google Maps' turn-by-turn, passed on while the glasses have it switched on.
        NavWatcher.listener = { step -> if (navWanted) sendNav(step) }
        voice = VoiceCommands(this, object : VoiceCommands.Output {
            override fun showMarks(marks: List<InputService.Mark>) { handler.post { s.sendMarks(marks) } }
            override fun showVoice(numberMode: Boolean, heard: String) { handler.post { s.sendVoice(numberMode, heard) } }
            override fun action(action: Int) { handler.post { s.sendAction(action) } }
            override fun notice(title: String, text: String) { handler.post { s.sendInfo(title, text) } }
            override fun aiWord(word: String) { handler.post { s.sendAi(AiLink.SAID) { d -> d.writeUTF(word) } } }
        })
        val e = ScreenEncoder(p, object : ScreenEncoder.Sink {
            override fun onVideoSize(width: Int, height: Int) = s.sendVideoSize(width, height)
            override fun onFrame(flags: Int, ptsUs: Long, data: ByteArray) {
                if (s.hasViewer) s.sendFrame(flags, ptsUs, data)
            }
            // The encoder wants starting again at another size (the Wi-Fi got slower, or better): on the link's thread.
            override fun onWantsRestart() { handler.post { if (!videoPaused) startEncoder() } }
        })
        encoder = e
        handler.post {
            startEncoder()
            runCatching { s.start() }.onFailure { Log.e(TAG, "server: $it"); status = "Could not open port: $it" }
        }
        // Rotating the phone changes the picture's shape: restart the encoder at the new size.
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
        // The input service reports the focused text box on the main thread, where Android forbids network
        // sends (the send failed and took the glasses' connection down with it): hand it to the link's thread.
        InputService.fieldListener = { editable, caret, text -> handler.post { s.sendField(editable, caret, text) } }
        // Keep the screen from switching off while the glasses watch (the capture would go black).
        @Suppress("DEPRECATION")
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "XrLink:mirror")
            .also { it.acquire(4 * 60 * 60 * 1000L) }
        // And the Wi-Fi out of its power-saving mode: dozing between beacons is what turns a video stream into
        // a few hundred kilobits a second.
        runCatching {
            @Suppress("DEPRECATION")
            wifiLock = getSystemService(android.net.wifi.WifiManager::class.java)
                .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "XrLink:mirror").also { it.setReferenceCounted(false); it.acquire() }
        }.onFailure { Log.w(TAG, "wifi lock: $it") }
        status = "Waiting for the glasses…"
    }

    // ---- pocket mode ----

    private fun setBlackout(on: Boolean, by: String) {
        val input = InputService.instance
        if (input == null) {
            Log.w(TAG, "pocket mode asked for by $by, but Phone App input is off")
            handler.post { server?.sendBlackout(false, "Turn on Phone App input (Settings > Accessibility) for pocket mode") }
            return
        }
        if (on == input.isBlackedOut) { tellBlackout(); return }
        Log.i(TAG, "pocket mode " + (if (on) "on" else "off") + " ($by)")
        if (!input.blackout(on)) handler.post { server?.sendBlackout(false, "The black sheet couldn't be put up") }
    }

    private fun tellBlackout() {
        val input = InputService.instance
        val on = input?.isBlackedOut == true
        val note = if (input == null) "Turn on Phone App input (Settings > Accessibility) for pocket mode" else ""
        handler.post { server?.sendBlackout(on, note) }
    }

    // The proximity sensor, watched while the glasses are connected and the setting is on: covered for a while
    // (a pocket, or face down on a table) and pocket mode goes on by itself. It never comes off by itself: that
    // is the three two-finger taps, or the glasses.
    private val proximity = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        override fun onSensorChanged(event: SensorEvent) {
            val near = event.values[0] < (event.sensor.maximumRange.coerceAtMost(5f))
            if (!near) { nearSince = 0L; return }
            val now = android.os.SystemClock.uptimeMillis()
            if (nearSince == 0L) { nearSince = now; main.postDelayed(pocketCheck, POCKET_MS + 50); return }
        }
    }

    private val pocketCheck = Runnable {
        if (nearSince != 0L && android.os.SystemClock.uptimeMillis() - nearSince >= POCKET_MS && viewerOn && blackoutAuto &&
            InputService.instance?.isBlackedOut == false) setBlackout(true, "the phone was pocketed")
    }

    private fun watchPocket() {
        val want = viewerOn  // the setting is read when the sensor is covered, so a change in it takes at once
        if (want == proximityOn) return
        val sm = getSystemService(SensorManager::class.java)
        val sensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        if (sensor == null) { Log.w(TAG, "pocket mode: this phone has no proximity sensor"); return }
        if (want) sm.registerListener(proximity, sensor, SensorManager.SENSOR_DELAY_NORMAL) else sm.unregisterListener(proximity)
        nearSince = 0L
        proximityOn = want
    }

    // An A Eye message from the glasses (the connection's reading thread: nothing slow here).
    // ---- the Maps arrow ----

    @Volatile private var navWanted = false

    private fun navWatch(on: Boolean) {
        navWanted = on
        Log.i(TAG, "maps arrow: the glasses " + if (on) "want it" else "don't want it")
        if (!on) return
        if (!NavWatcher.allowed(this)) {
            server?.sendInfo("Maps arrow needs Notification access",
                "On the phone, open Phone App and tap \"Allow the Maps arrow\", then switch Phone App on in the list. The arrow then shows when you navigate in Google Maps.")
            return
        }
        NavWatcher.last?.let { sendNav(it) }
    }

    private fun sendNav(step: NavWatcher.Step) {
        handler.post {
            server?.sendAi(ShopLink.NAV) { d ->
                d.writeBoolean(step.active); d.writeUTF(step.distance); d.writeUTF(step.instruction)
                step.arrowPng?.let { d.write(it) }
            }
        }
    }

    private fun aiMessage(m: LinkMessage) {
        val a = ai ?: return
        try {
            when (m.type) {
                AiLink.MODE -> a.mode(m.body().readBoolean())
                AiLink.PREVIEW -> a.preview(m.payload)
                AiLink.SNAPSHOT -> a.snapshot(AiLink.readPictures(m.body()))
                AiLink.ASK -> m.body().let { d -> val kind = d.readInt(); a.ask(kind, d.readInt()) }
                AiLink.RANDOM -> m.body().let { d -> val id = d.readInt(); val pictures = AiLink.readPictures(d); a.random(id, pictures, AiLink.readSaid(d)) }
                AiLink.STOP -> a.stopQuestion()
            }
        } catch (e: Exception) {
            Log.w(TAG, "a eye: bad message ${m.type}: $e")
        }
    }

    private fun startEncoder() {
        val wm = getSystemService(WindowManager::class.java)
        val bounds = wm.currentWindowMetrics.bounds
        lastRotation = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
        encoder?.start(bounds.width(), bounds.height(), resources.displayMetrics.densityDpi, maxSide, handler)
        server?.videoLive = true
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val rotation = getSystemService(DisplayManager::class.java).getDisplay(displayId)?.rotation ?: return
            if (rotation != lastRotation && !videoPaused) startEncoder()
        }
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
    }

    override fun onDestroy() {
        runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) }
        InputService.fieldListener = null
        InputService.blackoutListener = null
        InputService.trackpadListener = null
        InputService.instance?.blackout(false)  // mirroring over: the phone is given back
        viewerOn = false
        watchPocket()
        voice?.stop()
        running = false
        NavWatcher.listener = null
        hub?.stop()
        server?.stop()
        ai?.stop()  // after the link is closed: nothing more arrives for it
        encoder?.stop()
        projection?.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        runCatching { wifiLock?.release() }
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
            .setContentTitle("Phone App is mirroring your screen")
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
        private const val POCKET_MS = 1500L  // the proximity sensor covered this long: a pocket
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        /** Long side of the video in pixels: plenty for the glasses (640 x 480 per eye). */
        /** Until the glasses ask for more: the Display panel's "Normal". */
        private const val MAX_SIDE = 1024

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
