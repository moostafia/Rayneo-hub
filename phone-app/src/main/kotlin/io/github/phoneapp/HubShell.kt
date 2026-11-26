package io.github.phoneapp

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Hub's helper. Shizuku starts this class in a little process of its own that runs with the rights of the
 * "shell" user (the same rights as a computer plugged in with adb). Only with those may an app make an extra
 * screen that other apps can be put on, start an app on it, and send it touches and keys: everything a Hub
 * window needs. Phone App itself (see [Hub]) talks to it through the handful of calls below.
 *
 * No AIDL file: the calls are read straight out of the parcel, one small block each. Nothing here may use
 * Phone App's own state: this code runs in the other process.
 */
class HubShell() : Binder() {
    private var context: Context? = null
    private val displays = HashMap<Int, VirtualDisplay>()
    private val downTimes = HashMap<Int, Long>()

    /** Shizuku 13 and later hand over a context; earlier ones use the empty constructor. */
    @Suppress("unused")
    constructor(context: Context) : this() { this.context = context }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            // Shizuku's own "stop now" (16777114 in an AIDL file, which numbers from 1).
            DESTROY, DESTROY + 1 -> { releaseAll(); reply?.writeNoException(); System.exit(0); return true }
            CREATE, RELEASE, START, TOUCH, KEY, TEXT, RUN -> Unit
            else -> return super.onTransact(code, data, reply, flags)
        }
        data.enforceInterface(DESCRIPTOR)
        try {
            when (code) {
                CREATE -> {
                    val name = data.readString() ?: "Hub"
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val id = createDisplay(name, w, h, dpi, surface)
                    reply?.writeNoException(); reply?.writeInt(id)
                }
                RELEASE -> { release(data.readInt()); reply?.writeNoException() }
                START -> {
                    val display = data.readInt()
                    val component = data.readString().orEmpty()
                    val out = run("am", "start", "--display", display.toString(), "-n", component)
                    reply?.writeNoException(); reply?.writeString(out)
                }
                TOUCH -> {
                    val display = data.readInt(); val action = data.readInt()
                    val x = data.readFloat(); val y = data.readFloat()
                    touch(display, action, x, y)
                    reply?.writeNoException()
                }
                KEY -> { key(data.readInt(), data.readInt()); reply?.writeNoException() }
                TEXT -> { text(data.readInt(), data.readString().orEmpty()); reply?.writeNoException() }
                RUN -> {
                    val n = data.readInt()
                    val out = run(*Array(n) { data.readString().orEmpty() })
                    reply?.writeNoException(); reply?.writeString(out)
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "hub helper: call $code: $e")
            // The caller gets the reason as an exception it can read (only a few kinds cross processes: this is one).
            reply?.setDataSize(0)
            reply?.setDataPosition(0)
            reply?.writeException(IllegalStateException(e.toString()))
        }
        return true
    }

    // ---- screens ----

    private fun createDisplay(name: String, w: Int, h: Int, dpi: Int, surface: Surface): Int {
        val manager = displayManager()
        var flags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
        if (Build.VERSION.SDK_INT >= 33) flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_TOUCH_FEEDBACK_DISABLED
        if (Build.VERSION.SDK_INT >= 34) flags = flags or FLAG_OWN_FOCUS or FLAG_DEVICE_DISPLAY_GROUP
        // Made on the process's main thread when it has one (Android keeps the screen's callbacks there).
        var made: VirtualDisplay? = null
        var error: Throwable? = null
        val make = Runnable {
            try { made = manager.createVirtualDisplay(name, w, h, dpi, surface, flags) } catch (e: Throwable) { error = e }
        }
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || mainLooper.thread === Thread.currentThread()) make.run()
        else {
            val done = CountDownLatch(1)
            Handler(mainLooper).post { make.run(); done.countDown() }
            if (!done.await(5, TimeUnit.SECONDS)) make.run()  // a main thread that isn't running its queue: here, then
        }
        error?.let { throw it }
        val display = made ?: throw IllegalStateException("Android made no screen")
        val id = display.display.displayId
        synchronized(displays) { displays[id] = display }
        Log.i(TAG, "hub helper: screen $id made, ${w}x$h at $dpi dpi")
        return id
    }

    private fun release(id: Int) {
        val d = synchronized(displays) { displays.remove(id) } ?: return
        runCatching { d.release() }
        Log.i(TAG, "hub helper: screen $id closed")
    }

    private fun releaseAll() {
        val all = synchronized(displays) { displays.values.toList().also { displays.clear() } }
        for (d in all) runCatching { d.release() }
    }

    // The system's screen service must be asked in the shell's own name: a context that says "com.android.shell"
    // wherever Android checks who is calling.
    private var manager: DisplayManager? = null

    private fun displayManager(): DisplayManager {
        manager?.let { return it }
        val base = context ?: systemContext().also { context = it }
        val shell = ShellContext(base)
        val made = try {
            // DisplayManager(Context) isn't public; this process (started by Shizuku, not as an app) may use it.
            DisplayManager::class.java.getDeclaredConstructor(Context::class.java).also { it.isAccessible = true }.newInstance(shell)
        } catch (e: Throwable) {
            Log.w(TAG, "hub helper: no DisplayManager of its own ($e): using the context's")
            base.getSystemService(DisplayManager::class.java)
        }
        manager = made
        return made
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun systemContext(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("currentActivityThread").invoke(null)
            ?: run {
                if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
                activityThread.getMethod("systemMain").invoke(null)
            }
        return activityThread.getMethod("getSystemContext").invoke(thread) as Context
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL_PACKAGE
        override fun getOpPackageName() = SHELL_PACKAGE
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(SHELL_UID).setPackageName(SHELL_PACKAGE).build()
    }

    // ---- touches and keys ----

    private var injector: Any? = null
    private var injectMethod: java.lang.reflect.Method? = null
    private var setDisplay: java.lang.reflect.Method? = null
    private var injectionBroken = false

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
    private fun inject(event: InputEvent, display: Int): Boolean {
        if (injectionBroken) return false
        try {
            if (injectMethod == null) {
                // Android 14 moved the injecting call; try the new home first.
                val holder = runCatching { Class.forName("android.hardware.input.InputManagerGlobal") }.getOrNull()
                    ?: Class.forName("android.hardware.input.InputManager")
                val instance = holder.getMethod("getInstance").invoke(null)
                injector = instance
                injectMethod = instance.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
                setDisplay = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            }
            setDisplay?.invoke(event, display)
            return injectMethod?.invoke(injector, event, INJECT_ASYNC) as? Boolean ?: true
        } catch (e: Throwable) {
            Log.w(TAG, "hub helper: touches can't be sent directly ($e): using the slower \"input\" command")
            injectionBroken = true
            return false
        }
    }

    private fun touch(display: Int, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTimes[display] = now
        val down = downTimes[display] ?: now
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f; size = 1f })
        val event = MotionEvent.obtain(down, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        val sent = inject(event, display)
        event.recycle()
        // The slow way knows only whole taps: one when the finger lifts.
        if (!sent && action == MotionEvent.ACTION_UP) run("input", "-d", display.toString(), "tap", x.toInt().toString(), y.toInt().toString())
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) downTimes.remove(display)
    }

    private fun key(display: Int, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        if (!inject(down, display) || !inject(up, display)) run("input", "-d", display.toString(), "keyevent", keyCode.toString())
    }

    // Letters as the key presses that make them; what no key makes (accents, emoji) goes through "input text".
    private fun text(display: Int, text: String) {
        if (text.isEmpty()) return
        val events = runCatching { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) }.getOrNull()
        if (events != null && !injectionBroken) {
            var ok = true
            for (e in events) {
                val now = SystemClock.uptimeMillis()
                val timed = KeyEvent(now, now, e.action, e.keyCode, 0, e.metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
                if (!inject(timed, display)) { ok = false; break }
            }
            if (ok) return
        }
        run("input", "-d", display.toString(), "text", text.replace(" ", "%s"))
    }

    // ---- commands ----

    private fun run(vararg command: String): String = try {
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        p.waitFor(10, TimeUnit.SECONDS)
        out.take(2000)
    } catch (e: Throwable) {
        "couldn't run ${command.firstOrNull()}: $e"
    }

    companion object {
        private const val TAG = "XrLink"
        const val DESCRIPTOR = "io.github.phoneapp.HubShell"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val SHELL_UID = 2000
        private const val INJECT_ASYNC = 0

        // The calls (IBinder transaction codes).
        const val CREATE = IBinder.FIRST_CALL_TRANSACTION       // name, w, h, dpi, surface -> screen id
        const val RELEASE = IBinder.FIRST_CALL_TRANSACTION + 1  // screen id
        const val START = IBinder.FIRST_CALL_TRANSACTION + 2    // screen id, "package/activity" -> what "am" said
        const val TOUCH = IBinder.FIRST_CALL_TRANSACTION + 3    // screen id, MotionEvent action, x, y
        const val KEY = IBinder.FIRST_CALL_TRANSACTION + 4      // screen id, key code
        const val TEXT = IBinder.FIRST_CALL_TRANSACTION + 5     // screen id, text
        const val RUN = IBinder.FIRST_CALL_TRANSACTION + 6      // a command's words -> what it printed
        private const val DESTROY = 16777114

        // DisplayManager's flags for an extra screen, by number: several aren't in the public API.
        private const val FLAG_PUBLIC = 1
        private const val FLAG_PRESENTATION = 1 shl 1
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val FLAG_OWN_FOCUS = 1 shl 14
        private const val FLAG_DEVICE_DISPLAY_GROUP = 1 shl 15
    }
}
