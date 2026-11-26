package io.github.xrlink.glasses

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import io.github.alexskuznetsov.xrspatial.Vector3
import io.github.alexskuznetsov.xrspatial.scene.Placement
import io.github.alexskuznetsov.xrspatial.scene.PointerHit
import io.github.alexskuznetsov.xrspatial.scene.PointerStyle
import io.github.alexskuznetsov.xrspatial.scene.SpatialHost
import io.github.alexskuznetsov.xrspatial.scene.SpatialPanel
import io.github.alexskuznetsov.xrspatial.scene.SpatialPointer
import io.github.alexskuznetsov.xrspatial.scene.SpatialScene
import io.github.alexskuznetsov.xrspatial.scene.SpatialSurface
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.VideoFrame
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * XR Link: your phone's screen floating in front of you, streamed from the XR Link app on the phone.
 *
 * - The dot in the middle of your view is the cursor; tap the temple to tap the phone where it points.
 * - Slide along the temple to scroll what the dot is on (towards the eye scrolls down); two fingers: recenter.
 * - Back / Home / Apps above the screen; the keyboard button below its lower-left corner; typing goes into the
 *   phone's focused text box, and the strip above the keyboard shows what it holds.
 * - First time: type the 6-digit PIN shown in XR Link on the phone, then Enter.
 */
class LinkActivity : Activity() {
    private val scene = SpatialScene()
    private val pointer = SpatialPointer(PointerStyle.Dot(sizeDegrees = 0.45f, color = Color.argb(110, 255, 255, 255)))
    private val main = Handler(Looper.getMainLooper())

    private lateinit var host: SpatialHost
    private lateinit var link: PhoneLinkClient
    private val decoder = VideoDecoder { link.requestKeyFrame() }

    private var screen: SpatialSurface? = null  // the phone's screen; replaced when its shape changes
    private var marksView: MarksView? = null     // voice tapping's numbers, drawn just in front of the screen
    private var marksPanel: SpatialPanel? = null
    private var currentMarks: List<MarksView.Mark> = emptyList()
    private val mic = MicStreamer { pcm -> link.audio(pcm) }
    private var micWanted = true
    private var connected = false
    private var screenW = 0.6f
    private var screenH = 1.2f
    private lateinit var toolbar: PhoneToolbar
    private lateinit var toolbarPanel: SpatialPanel
    private lateinit var keyboard: KeyboardView
    private lateinit var keyboardPanel: SpatialPanel
    private lateinit var keyboardButton: KeyboardButtonView
    private lateinit var keyboardButtonPanel: SpatialPanel
    private lateinit var preview: TypingPreview
    private lateinit var previewPanel: SpatialPanel

    // Keyboard: typing goes to the phone, or into the PIN while pairing.
    private var keyboardOpen = false
    private var openedByField = false
    private var enteringPin = false
    private val pinDraft = StringBuilder()

    // Touchpad gesture being tracked.
    private var downX = 0f
    private var downTime = 0L
    private var downHit: PointerHit? = null
    private var maxPointers = 0
    private var scrolling = false
    private var scrollU = 0f
    private var scrollV = 0f
    private var scrollOriginX = 0f
    private var lastMoveSent = 0L

    private var cursorLevel = 0f
    private var cursorStep = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)

        toolbar = PhoneToolbar(this,
            onBack = { link.global(Link.GLOBAL_BACK) },
            onHome = { link.global(Link.GLOBAL_HOME) },
            onApps = { link.global(Link.GLOBAL_RECENTS) },
            onMic = { micWanted = !micWanted; updateMic() })
        toolbarPanel = scene.add(SpatialPanel(toolbar.view, TOOLBAR_WIDTH, pixelsPerMeter = UI_PPM))
        toolbar.showStatus("Starting…")
        toolbarPanel.update()

        keyboardButton = KeyboardButtonView(this, px(BUTTON_WIDTH), px(BUTTON_HEIGHT))
        keyboardButtonPanel = scene.add(SpatialPanel(keyboardButton, BUTTON_WIDTH, pixelsPerMeter = UI_PPM))

        keyboard = KeyboardView(this, px(KEYBOARD_WIDTH))
        keyboard.listener = object : KeyboardView.Listener {
            override fun onText(text: String) = typed(text)
            override fun onBackspace() = backspace()
            override fun onEnter() = enter()
            override fun onHide() = setKeyboard(false)
        }
        keyboardPanel = scene.add(SpatialPanel(keyboard, KEYBOARD_WIDTH, pixelsPerMeter = UI_PPM))
        preview = TypingPreview(this)
        previewPanel = scene.add(SpatialPanel(preview.view, PREVIEW_WIDTH, pixelsPerMeter = UI_PPM))

        link = PhoneLinkClient(this, object : PhoneLinkClient.Listener {
            override fun onStatus(text: String) { toolbar.showStatus(text); toolbarPanel.update() }
            override fun onConnected(connected: Boolean) {
                this@LinkActivity.connected = connected
                if (!connected) showMarks(emptyList())
                updateMic()
            }
            override fun onMarks(marks: List<MarksView.Mark>) = showMarks(marks)
            override fun onVoice(numberMode: Boolean, heard: String) {
                toolbar.showStatus(when {
                    heard.isNotBlank() -> "“$heard”"
                    numberMode -> "Say a number… (\"cancel\" to stop)"
                    else -> "Connected · say \"tap\" for numbers"
                })
                toolbarPanel.update()
            }
            override fun onPinNeeded() = askForPin()
            override fun onVideoSize(width: Int, height: Int) { fitScreen(width, height); decoder.setSize(width, height) }
            override fun onFrame(frame: VideoFrame) = decoder.feed(frame)
            override fun onField(editable: Boolean, caret: Int, text: String) = phoneField(editable, caret, text)
        })

        fitScreen(720, 1560)  // a phone's shape until the real one arrives
        setKeyboard(false)
        scene.pointer = pointer
        host = SpatialHost.attach(this, scene)
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)  // voice tapping
        }
        toolbar.showMic(false)
    }

    override fun onResume() {
        super.onResume()
        link.start()
        main.post(tick)
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        mic.stop()
        link.stop()
        super.onPause()
    }

    override fun onDestroy() {
        decoder.quit()
        super.onDestroy()
    }

    // ---- layout ----

    /** Sizes the screen panel to the phone's picture (portrait or landscape) and lays everything out around it. */
    private fun fitScreen(width: Int, height: Int) {
        val aspect = height.toFloat() / width
        val w = min(MAX_SCREEN_WIDTH, MAX_SCREEN_HEIGHT / aspect)
        val h = w * aspect
        if (screen != null && abs(w - screenW) < 0.005f && abs(h - screenH) < 0.005f) return
        screenW = w
        screenH = h
        screen?.let { scene.remove(it) }
        decoder.setSurface(null)
        // Pixels of the panel's surface: the video's own size (the decoder fills it exactly).
        screen = scene.add(SpatialSurface(width, height, w, at(0f, 0f)) { s: Surface? -> decoder.setSurface(s) })
        // The numbers sit a few millimetres in front of the screen, same size, hidden until "tap".
        marksPanel?.let { scene.remove(it) }
        val mv = MarksView(this, MARKS_WIDTH_PX, (MARKS_WIDTH_PX * aspect).roundToInt()).also { it.marks = currentMarks }
        marksView = mv
        marksPanel = scene.add(SpatialPanel(mv, w, at(0f, 0f, z = 0.004f), pixelsPerMeter = MARKS_WIDTH_PX / w)).also {
            it.opacity = if (currentMarks.isEmpty()) HIDDEN else 1f
        }

        toolbarPanel.placement = at(0f, h / 2 + GAP + toolbarPanel.heightMeters / 2)
        keyboardButtonPanel.placement = at(-w / 2 + BUTTON_WIDTH / 2, -h / 2 - GAP - BUTTON_HEIGHT / 2)
        val keyboardY = -h / 2 - KEYBOARD_DROP - keyboardPanel.heightMeters / 2
        keyboardPanel.placement = at(0f, keyboardY, KEYBOARD_TILT)
        val rise = keyboardPanel.heightMeters / 2 + GAP + previewPanel.heightMeters / 2
        val t = Math.toRadians(KEYBOARD_TILT.toDouble())
        previewPanel.placement = at(0f, keyboardY + rise * cos(t).toFloat(), KEYBOARD_TILT, z = -rise * sin(t).toFloat())
        scene.recenter()  // place it all in front of you again, together
        Log.i(TAG, "phone screen ${width}x$height shown ${"%.2f".format(w)} x ${"%.2f".format(h)} m")
    }

    private fun at(x: Float, y: Float, tilt: Float? = null, z: Float = 0f) =
        Placement.InFrontOfUser(DISTANCE, offset = Vector3(x, y, z), tiltDegrees = tilt)

    private fun px(meters: Float) = (meters * UI_PPM).roundToInt()

    // ---- cursor and keyboard hover (60 times a second) ----

    private val tick = object : Runnable {
        override fun run() {
            val hit = pointer.hit
            val node = hit?.node
            val target = when {
                hit == null -> 0
                node === screen || node === marksPanel -> 1  // somewhere on the phone: the phone knows what is tappable, the glasses do not
                node === keyboardPanel -> if (keyboardOpen) keyboard.proximity(hit.pixelX, hit.pixelY, KEY_SNAP_PX, NEAR_PX) else 0
                node === toolbarPanel -> clickProximity(toolbar.view, hit.pixelX, hit.pixelY, NEAR_PX)
                node === keyboardButtonPanel -> 2
                else -> 0
            }
            val hover = if (keyboardOpen && node === keyboardPanel) keyboard.keyAt(hit!!.pixelX, hit.pixelY, KEY_SNAP_PX) else null
            if (keyboard.setHover(hover)) keyboardPanel.update()
            cursorLevel += (target - cursorLevel) * 0.22f
            val step = (cursorLevel / 2f * 20f).roundToInt().coerceIn(0, 20)
            if (step != cursorStep) {
                cursorStep = step
                val s = step / 20f
                val glow = ((s - 0.5f) * 2f).coerceIn(0f, 1f)
                pointer.style = PointerStyle.Dot(sizeDegrees = 0.45f + 0.55f * s, color = Color.argb((110 + 145 * s).roundToInt(),
                    (255 - 178 * glow).roundToInt(), (255 - 47 * glow).roundToInt(), (255 - 30 * glow).roundToInt()))
            }
            main.postDelayed(this, 16)
        }
    }

    // ---- temple touchpad ----

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downTime = event.eventTime; maxPointers = 1; scrolling = false; downHit = pointer.hit }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, event.pointerCount)
                if (scrolling) { link.dragEnd(scrollU, scrollV); scrolling = false }
            }
            MotionEvent.ACTION_MOVE -> if (maxPointers == 1) {
                if (!scrolling && abs(event.x - downX) > SCROLL_START_PX) startScroll(event.x)
                if (scrolling && event.eventTime - lastMoveSent >= 12) {
                    lastMoveSent = event.eventTime
                    link.dragMove(scrollU, fingerV(event.x))
                }
            }
            MotionEvent.ACTION_UP -> {
                if (scrolling) { link.dragEnd(scrollU, fingerV(event.x)); scrolling = false }
                else when {
                    maxPointers >= 2 -> scene.recenter()
                    abs(event.x - downX) < TAP_PX && event.eventTime - downTime < TAP_MS -> tap()
                }
            }
            MotionEvent.ACTION_CANCEL -> if (scrolling) { link.dragEnd(scrollU, scrollV); scrolling = false }
        }
        return true
    }

    // A finger goes down on the phone where the dot is (or mid-screen) and follows the finger on the temple.
    private fun startScroll(touchX: Float) {
        val hit = pointer.hit?.takeIf { it.node === screen || it.node === marksPanel }
        scrollU = hit?.u ?: 0.5f
        scrollV = hit?.v ?: 0.5f
        scrollOriginX = touchX
        scrolling = true
        link.dragStart(scrollU, scrollV)
    }

    // Towards the eye (x grows) moves the finger up the phone, so the page scrolls down.
    private fun fingerV(touchX: Float) =
        (scrollV - (touchX - scrollOriginX) / TOUCHPAD_LENGTH * SCROLL_GAIN).coerceIn(0.01f, 0.99f)

    private fun tap() {
        val hit = downHit ?: pointer.hit ?: return
        when (hit.node) {
            screen, marksPanel -> link.tap(hit.u, hit.v)
            keyboardPanel -> if (keyboardOpen) {
                keyboard.keyAt(hit.pixelX, hit.pixelY, KEY_SNAP_PX)?.let {
                    keyboard.press(it)
                    keyboard.flash(it)
                    main.postDelayed({ keyboard.flash(null); keyboardPanel.update() }, 160)
                }
                keyboardPanel.update()
            }
            keyboardButtonPanel -> setKeyboard(!keyboardOpen)
            toolbarPanel -> toolbarPanel.performClickAt(hit)
        }
    }

    // Buttons on the glasses must not type: only the floating keyboard does.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = when (event.keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> super.dispatchKeyEvent(event)
        else -> true
    }

    // ---- voice tapping ----

    private fun showMarks(marks: List<MarksView.Mark>) {
        currentMarks = marks
        val mv = marksView ?: return
        mv.marks = marks
        marksPanel?.let { it.opacity = if (marks.isEmpty()) HIDDEN else 1f; it.update() }
    }

    // The microphone streams to the phone while connected and switched on (the toolbar's Mic button).
    private fun updateMic() {
        val on = micWanted && connected && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (on) mic.start() else mic.stop()
        toolbar.showMic(on)
        toolbarPanel.update()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        updateMic()
    }

    // ---- keyboard ----

    private fun setKeyboard(open: Boolean, byField: Boolean = false) {
        keyboardOpen = open
        openedByField = open && byField
        if (open) keyboard.reset() else keyboard.setHover(null)
        keyboardPanel.opacity = if (open) 1f else HIDDEN
        keyboardPanel.update()
        previewPanel.opacity = if (open) 1f else HIDDEN
        previewPanel.update()
        keyboardButton.open = open
        keyboardButtonPanel.update()
    }

    private fun typed(text: String) {
        if (enteringPin) { pinDraft.append(text.filter { it.isDigit() }); showPin(); return }
        link.text(text)
    }

    private fun backspace() {
        if (enteringPin) { if (pinDraft.isNotEmpty()) pinDraft.setLength(pinDraft.length - 1); showPin(); return }
        link.key(Link.KEY_BACKSPACE)
    }

    private fun enter() {
        if (enteringPin) {
            if (pinDraft.length < 6) return
            enteringPin = false
            link.setPin(pinDraft.toString())
            pinDraft.setLength(0)
            setKeyboard(false)
            return
        }
        link.key(Link.KEY_ENTER)
    }

    // The phone's focused text box: open the keyboard on focus, show what it holds.
    private fun phoneField(editable: Boolean, caret: Int, text: String) {
        if (enteringPin) return
        if (editable) {
            preview.show(text, caret, "Typing into your phone")
            previewPanel.update()
            if (!keyboardOpen) setKeyboard(true, byField = true)
        } else if (keyboardOpen && openedByField) {
            setKeyboard(false)
        }
    }

    private fun askForPin() {
        if (enteringPin) return
        enteringPin = true
        pinDraft.setLength(0)
        setKeyboard(true)
        keyboard.press(KeyboardView.Key(action = KeyboardView.Action.SYMBOLS))  // digits row
        keyboardPanel.update()
        showPin()
    }

    private fun showPin() {
        preview.show(pinDraft.toString(), hint = "Phone PIN (from XR Link), then Enter")
        previewPanel.update()
    }

    private companion object {
        const val TAG = "XrPhone"
        const val DISTANCE = 1.5f
        const val MAX_SCREEN_WIDTH = 1.3f   // the phone's screen fits in 1.3 x 1.1 m at 1.5 m: text about as big as
        const val MAX_SCREEN_HEIGHT = 1.1f  // the cube sample's title; look around it like a TV up close
        const val TOOLBAR_WIDTH = 0.8f
        const val KEYBOARD_WIDTH = 0.8f
        const val KEYBOARD_DROP = 0.13f     // room for the typing strip between the screen and the keyboard
        const val KEYBOARD_TILT = 30f
        const val PREVIEW_WIDTH = 0.64f
        const val BUTTON_WIDTH = 0.07f
        const val BUTTON_HEIGHT = 0.048f
        const val GAP = 0.012f
        const val UI_PPM = 800f
        const val HIDDEN = 0.001f
        const val MARKS_WIDTH_PX = 600
        const val NEAR_PX = 28f
        const val KEY_SNAP_PX = 10f
        const val TOUCHPAD_LENGTH = 1280f
        const val SCROLL_GAIN = 0.9f        // a full slide along the temple moves the finger 90% of the phone's height
        const val SCROLL_START_PX = 90f
        const val TAP_PX = 90f
        const val TAP_MS = 350L
    }
}
