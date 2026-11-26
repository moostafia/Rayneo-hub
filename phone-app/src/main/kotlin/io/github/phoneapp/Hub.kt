package io.github.phoneapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import io.github.xrlink.protocol.HubLink
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.LinkMessage
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * The Hub on the phone: phone apps in windows of their own for the glasses, beside the mirrored screen.
 *
 * Each window is an extra screen made for one app, encoded to H.264 like the phone's own picture and sent on the
 * same link; the glasses' taps, scrolls and typing come back for that screen. Making such a screen, starting an
 * app on it and sending it touches all need more rights than an ordinary app has, so they are done by
 * [HubShell], which Shizuku runs for us with the "shell" user's rights. Without Shizuku (not installed, not
 * started since the phone restarted, or Phone App not allowed in it yet) the glasses are told what to do, and
 * the mirrored screen works as always.
 */
class Hub(private val context: Context, private val out: Output) {
    interface Output {
        /** A Hub message for the glasses (any thread). */
        fun send(type: Int, body: (DataOutputStream) -> Unit)
        /** One encoded frame of a window's video (the window's encoder thread). */
        fun frame(window: Int, flags: Int, ptsUs: Long, data: ByteArray)
    }

    private class Window(val id: Int, val component: String, val width: Int, val height: Int, val codec: MediaCodec, val surface: Surface) {
        var display = -1
        @Volatile var running = true
        @Volatile var config: ByteArray? = null
        var drain: Thread? = null
        var lastKeyAsk = 0L
    }

    private val thread = HandlerThread("xrlink-hub").also { it.start() }
    private val work = Handler(thread.looper)   // everything below runs here
    private val main = Handler(Looper.getMainLooper())
    private val windows = LinkedHashMap<Int, Window>()
    @Volatile private var shell: IBinder? = null
    private var binding = false
    private var wanted = false       // the glasses asked for the Hub (and are still there)
    private var askedPermission = false
    private var bitRate = START_BIT_RATE

    private val args by lazy {
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        // A new install of Phone App gets a new helper: the version follows the install time.
        val version = runCatching { (context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime / 1000L).toInt() }.getOrDefault(1)
        Shizuku.UserServiceArgs(ComponentName(context.packageName, HubShell::class.java.name))
            .daemon(false).processNameSuffix("hub").debuggable(debuggable).version(version)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            work.post {
                binding = false
                if (binder == null || !binder.pingBinder()) { state(HubLink.FAILED, "Shizuku started the helper but it didn't answer: open Shizuku and check it is running"); return@post }
                shell = binder
                Log.i(TAG, "hub: the helper is running")
                if (wanted) announce()
            }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            work.post {
                Log.w(TAG, "hub: the helper stopped")
                shell = null
                binding = false
                closeAll("the phone's helper stopped (is Shizuku still running?)")
                if (wanted) state(HubLink.NO_SHIZUKU, "The window helper stopped: open Shizuku on the phone, check it is running, then open the Hub again")
            }
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        work.post {
            askedPermission = false
            Log.i(TAG, "hub: Shizuku " + if (result == PackageManager.PERMISSION_GRANTED) "allowed Phone App" else "refused Phone App")
            if (wanted) hello()
        }
    }

    init { runCatching { Shizuku.addRequestPermissionResultListener(permissionListener) } }

    /** A Hub message from the glasses (the link's reading thread). */
    fun onMessage(m: LinkMessage) {
        work.post {
            try {
                val d = m.body()
                when (m.type) {
                    HubLink.HELLO -> { wanted = true; hello() }
                    HubLink.OPEN -> { val id = d.readInt(); val app = d.readUTF(); open(id, app, d.readInt(), d.readInt(), d.readInt()) }
                    HubLink.CLOSE -> close(d.readInt())
                    HubLink.TAP -> { val id = d.readInt(); tap(id, d.readFloat(), d.readFloat()) }
                    HubLink.DRAG -> { val id = d.readInt(); val phase = d.readUnsignedByte(); drag(id, phase, d.readFloat(), d.readFloat()) }
                    HubLink.KEY -> { val id = d.readInt(); key(id, d.readInt()) }
                    HubLink.TEXT -> { val id = d.readInt(); val text = d.readUTF(); windows[id]?.let { w -> call(HubShell.TEXT) { p -> p.writeInt(w.display); p.writeString(text) } } }
                    HubLink.KEYFRAME -> windows[d.readInt()]?.let { keyFrame(it, force = false) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "hub: message ${m.type}: $e")
            }
        }
    }

    /** The glasses connected or left: with them gone, their windows close. */
    fun onViewer(connected: Boolean) {
        work.post {
            if (!connected) { wanted = false; closeAll(null) }
        }
    }

    /** Every window's video starts again from a full picture (the link dropped its backlog). */
    fun keyFrames() { work.post { for (w in windows.values) keyFrame(w, force = true) } }

    /** The Wi-Fi is falling behind ([slow]) or keeping up: the windows' video follows, like the phone's. */
    fun network(slow: Boolean) {
        work.post {
            if (windows.isEmpty()) return@post
            val now = System.currentTimeMillis()
            if (now - lastRateChange < (if (slow) 500 else 2000)) return@post
            val next = (if (slow) bitRate * 0.7f else bitRate * 1.15f).toInt().coerceIn(MIN_BIT_RATE, MAX_BIT_RATE)
            if (next == bitRate) return@post
            lastRateChange = now
            bitRate = next
            for (w in windows.values) runCatching { w.codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitRate) }) }
        }
    }
    private var lastRateChange = 0L

    fun stop() {
        work.post {
            wanted = false
            closeAll(null)
            runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
            if (shell != null || binding) runCatching { Shizuku.unbindUserService(args, connection, true) }
            shell = null
            thread.quitSafely()
        }
    }

    // ---- getting the helper ----

    private fun hello() {
        if (shell != null) { announce(); return }
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            state(HubLink.NO_SHIZUKU, "App windows need Shizuku running on the phone. Open the Shizuku app and tap Start " +
                "(it has to be started again after every restart of the phone), then open the Hub again.")
            Log.i(TAG, "hub: Shizuku isn't running")
            return
        }
        val allowed = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        if (!allowed) {
            state(HubLink.NOT_ALLOWED, "Shizuku is asking on the phone whether Phone App may use it: tap \"Allow all the time\". " +
                "(No question on the phone? Open Shizuku > Authorized apps and switch Phone App on.)")
            if (!askedPermission) {
                askedPermission = true
                main.post { runCatching { Shizuku.requestPermission(PERMISSION_REQUEST) }.onFailure { Log.w(TAG, "hub: asking Shizuku: $it") } }
            }
            return
        }
        if (binding) return
        binding = true
        Log.i(TAG, "hub: starting the helper through Shizuku")
        main.post {
            runCatching { Shizuku.bindUserService(args, connection) }.onFailure {
                Log.w(TAG, "hub: bind: $it")
                work.post { binding = false; state(HubLink.FAILED, "Shizuku couldn't start the window helper: $it") }
            }
        }
        work.postDelayed({ if (binding && shell == null) { binding = false; state(HubLink.FAILED, "Shizuku didn't start the window helper in time: open Shizuku, check it is running, and try again") } }, 8000)
    }

    private fun state(state: Int, note: String) = out.send(HubLink.STATE) { it.writeByte(state); it.writeUTF(note.take(400)) }

    // Ready: say so, then the apps to offer, then their icons one by one (the list shows at once and fills in).
    private fun announce() {
        state(HubLink.READY, "")
        val apps = apps(context)
        out.send(HubLink.APPS) { d ->
            d.writeInt(apps.size)
            for (a in apps) { d.writeUTF(a.component.flattenToString()); d.writeUTF(a.label.take(60)) }
        }
        Log.i(TAG, "hub: offering ${apps.size} apps to the glasses")
        val pm = context.packageManager
        for (a in apps) {
            if (!wanted) return
            val png = runCatching {
                val b = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
                val icon = pm.getActivityIcon(a.component)
                icon.setBounds(0, 0, ICON, ICON)
                icon.draw(Canvas(b))
                ByteArrayOutputStream(16 * 1024).also { b.compress(Bitmap.CompressFormat.PNG, 100, it); b.recycle() }.toByteArray()
            }.getOrNull() ?: continue
            out.send(HubLink.ICON) { d -> d.writeUTF(a.component.flattenToString()); d.write(png) }
        }
    }

    // ---- windows ----

    private fun open(id: Int, app: String, width: Int, height: Int, dpi: Int) {
        fun refuse(why: String) {
            Log.w(TAG, "hub: window $id for $app not opened: $why")
            out.send(HubLink.OPENED) { d -> d.writeInt(id); d.writeBoolean(false); d.writeInt(0); d.writeInt(0); d.writeUTF(why.take(300)) }
        }
        if (shell == null) { refuse("the window helper isn't running: open the Hub again"); return }
        windows[id]?.let { closeWindow(it) }
        if (windows.size >= HubLink.MAX_WINDOWS) { refuse("${HubLink.MAX_WINDOWS} windows are open already: close one first"); return }
        val w = width.coerceIn(320, 1920) / 16 * 16
        val h = height.coerceIn(320, 1920) / 16 * 16
        val window = try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f)
                setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 2f)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)  // a still window: a frame every 100 ms for a while
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                setInteger(MediaFormat.KEY_LATENCY, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()
            Window(id, app, w, h, codec, surface)
        } catch (e: Exception) {
            refuse("the phone couldn't start another video encoder ($e)")
            return
        }
        try {
            val reply = call(HubShell.CREATE) { p ->
                p.writeString("Phone App window $id"); p.writeInt(w); p.writeInt(h); p.writeInt(dpi.coerceIn(120, 480))
                window.surface.writeToParcel(p, 0)
            }
            window.display = reply.readInt()
            reply.recycle()
        } catch (e: Exception) {
            release(window)
            refuse("Android wouldn't make a screen for it (${e.message ?: e})")
            return
        }
        windows[id] = window
        window.drain = Thread({ drain(window) }, "xrlink-hub-$id").also { it.start() }
        out.send(HubLink.OPENED) { d -> d.writeInt(id); d.writeBoolean(true); d.writeInt(w); d.writeInt(h); d.writeUTF("") }
        // An app by name, or a web address / Google Maps route ("view:"): Android picks what opens it.
        val view = io.github.xrlink.protocol.ShopLink.parseView(app)
        fun start() = try {
            if (view != null) {
                val words = arrayListOf("am", "start", "--display", window.display.toString(), "-a", "android.intent.action.VIEW", "-d", view.second)
                if (view.first.isNotEmpty()) { words += "-p"; words += view.first }
                call(HubShell.RUN) { p -> p.writeInt(words.size); for (w in words) p.writeString(w) }.let { r -> r.readString().orEmpty().also { r.recycle() } }
            } else {
                call(HubShell.START) { p -> p.writeInt(window.display); p.writeString(app) }.let { r -> r.readString().orEmpty().also { r.recycle() } }
            }
        } catch (e: Exception) { "Error: $e" }
        var said = start()
        // An app already open on the phone's own screen is only brought to the front there, not onto the new
        // screen. Then it is closed and started again, on the window's screen this time.
        if (said.contains("not started", ignoreCase = true) || said.contains("brought to the front", ignoreCase = true)) {
            Log.i(TAG, "hub: $app was already running elsewhere: starting it afresh in the window")
            val pkg = view?.first ?: app.substringBefore('/')
            if (pkg.isNotEmpty()) runCatching { call(HubShell.RUN) { p -> p.writeInt(3); p.writeString("am"); p.writeString("force-stop"); p.writeString(pkg) }.recycle() }
            said = start()
        }
        Log.i(TAG, "hub: window $id is screen ${window.display} (${w}x$h), $app started: " + said.trim().lines().lastOrNull().orEmpty())
        if (said.lines().any { it.trimStart().startsWith("Error") } || said.contains("Exception")) {
            close(id)
            out.send(HubLink.CLOSED) { d -> d.writeInt(id); d.writeUTF(("Android wouldn't start it there: " + said.trim().lines().lastOrNull().orEmpty()).take(300)) }
        }
    }

    private fun close(id: Int) { windows[id]?.let { closeWindow(it) } }

    private fun closeWindow(w: Window) {
        windows.remove(w.id)
        if (w.display >= 0) runCatching { call(HubShell.RELEASE) { p -> p.writeInt(w.display) }.recycle() }
        release(w)
        Log.i(TAG, "hub: window ${w.id} closed")
    }

    private fun release(w: Window) {
        w.running = false
        runCatching { w.drain?.join(400) }
        runCatching { w.codec.stop() }
        runCatching { w.codec.release() }
        runCatching { w.surface.release() }
    }

    // Closes every window; with [why], telling the glasses (they closed them themselves otherwise).
    private fun closeAll(why: String?) {
        for (w in windows.values.toList()) {
            closeWindow(w)
            if (why != null) out.send(HubLink.CLOSED) { d -> d.writeInt(w.id); d.writeUTF(why.take(300)) }
        }
    }

    private fun drain(w: Window) {
        val info = MediaCodec.BufferInfo()
        while (w.running) {
            val index = try { w.codec.dequeueOutputBuffer(info, 20_000) } catch (e: IllegalStateException) { break }
            if (index < 0) continue
            val buffer = runCatching { w.codec.getOutputBuffer(index) }.getOrNull()
            if (buffer != null && info.size > 0) {
                val data = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.get(data)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                if (isConfig) w.config = data
                out.frame(w.id, (if (isKey) Link.FLAG_KEY else 0) or (if (isConfig) Link.FLAG_CONFIG else 0), info.presentationTimeUs, data)
            }
            runCatching { w.codec.releaseOutputBuffer(index, false) }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }

    // A full picture for the window, with the stream's setup before it; not more than a few a second.
    private fun keyFrame(w: Window, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - w.lastKeyAsk < 300) return
        w.lastKeyAsk = now
        w.config?.let { out.frame(w.id, Link.FLAG_CONFIG, 0, it) }
        runCatching { w.codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    // ---- touches and keys ----

    private fun touch(w: Window, action: Int, u: Float, v: Float) {
        val x = (u.coerceIn(0f, 1f) * w.width).coerceAtMost(w.width - 1f)
        val y = (v.coerceIn(0f, 1f) * w.height).coerceAtMost(w.height - 1f)
        runCatching { call(HubShell.TOUCH) { p -> p.writeInt(w.display); p.writeInt(action); p.writeFloat(x); p.writeFloat(y) }.recycle() }
            .onFailure { Log.w(TAG, "hub: touch: $it") }
    }

    private fun tap(id: Int, u: Float, v: Float) {
        val w = windows[id] ?: return
        touch(w, MotionEvent.ACTION_DOWN, u, v)
        work.postDelayed({ if (windows[id] === w) touch(w, MotionEvent.ACTION_UP, u, v) }, TAP_MS)
    }

    private fun drag(id: Int, phase: Int, u: Float, v: Float) {
        val w = windows[id] ?: return
        touch(w, when (phase) { HubLink.DRAG_START -> MotionEvent.ACTION_DOWN; HubLink.DRAG_END -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }, u, v)
    }

    private fun key(id: Int, key: Int) {
        val w = windows[id] ?: return
        val code = when (key) { HubLink.KEY_BACK -> KeyEvent.KEYCODE_BACK; HubLink.KEY_ENTER -> KeyEvent.KEYCODE_ENTER; HubLink.KEY_BACKSPACE -> KeyEvent.KEYCODE_DEL; else -> return }
        runCatching { call(HubShell.KEY) { p -> p.writeInt(w.display); p.writeInt(code) }.recycle() }.onFailure { Log.w(TAG, "hub: key: $it") }
    }

    /** One call to the helper; the reply is positioned after its "no error" mark (recycle it when read). Throws what the helper threw. */
    private fun call(code: Int, write: (Parcel) -> Unit): Parcel {
        val binder = shell ?: throw IllegalStateException("the window helper isn't running")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(HubShell.DESCRIPTOR)
            write(data)
            binder.transact(code, data, reply, 0)
            reply.readException()
            return reply
        } catch (e: Throwable) {
            reply.recycle()
            throw e
        } finally {
            data.recycle()
        }
    }

    class App(val component: ComponentName, val label: String)

    companion object {
        private const val TAG = "XrLink"
        private const val PERMISSION_REQUEST = 4782
        private const val ICON = 96
        private const val TAP_MS = 60L
        private const val START_BIT_RATE = 3_000_000
        private const val MIN_BIT_RATE = 600_000
        private const val MAX_BIT_RATE = 5_000_000
        private const val PREF_PICKED = "hub_apps"

        /** Every app on the phone that can be opened, by name. */
        fun allApps(context: Context): List<App> {
            val pm = context.packageManager
            return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .mapNotNull { ri ->
                    val ai = ri.activityInfo ?: return@mapNotNull null
                    if (ai.packageName == context.packageName) return@mapNotNull null
                    App(ComponentName(ai.packageName, ai.name), ri.loadLabel(pm)?.toString()?.ifBlank { null } ?: ai.packageName)
                }
                .distinctBy { it.component }
                .sortedBy { it.label.lowercase() }
        }

        /** The apps picked for the Hub in Phone App ("package/activity" each); empty: all of them. */
        fun picked(context: Context): Set<String> =
            context.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE).getStringSet(PREF_PICKED, emptySet()).orEmpty()

        fun setPicked(context: Context, apps: Set<String>) =
            context.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE).edit().putStringSet(PREF_PICKED, HashSet(apps)).apply()

        /** What the glasses' Hub offers: the picked apps, or every app when none is picked. */
        fun apps(context: Context): List<App> {
            val all = allApps(context)
            val picked = picked(context)
            val chosen = all.filter { it.component.flattenToString() in picked }
            return chosen.ifEmpty { all }.take(HubLink.MAX_APPS)
        }

        /** Whether Shizuku is there for the Hub, in a few words, for Phone App's own screen. */
        fun shizukuStatus(): String = when {
            !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> "Shizuku isn't running: open the Shizuku app and tap Start (needed again after each restart of the phone)."
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false) -> "Shizuku is running and Phone App is allowed: app windows are ready."
            else -> "Shizuku is running, but Phone App isn't allowed in it yet: tap the button below."
        }

        fun shizukuReady(): Boolean = runCatching { Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

        fun askShizuku() { runCatching { if (Shizuku.pingBinder()) Shizuku.requestPermission(PERMISSION_REQUEST) } }
    }
}
