package io.github.alexskuznetsov.xrspatial.samplebrowser

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import io.github.alexskuznetsov.xrspatial.Vector3
import io.github.alexskuznetsov.xrspatial.scene.Placement
import io.github.alexskuznetsov.xrspatial.scene.PointerHit
import io.github.alexskuznetsov.xrspatial.scene.PointerStyle
import io.github.alexskuznetsov.xrspatial.scene.SpatialHost
import io.github.alexskuznetsov.xrspatial.scene.SpatialPanel
import io.github.alexskuznetsov.xrspatial.scene.SpatialPointer
import io.github.alexskuznetsov.xrspatial.scene.SpatialQuad
import io.github.alexskuznetsov.xrspatial.scene.SpatialScene
import io.github.alexskuznetsov.xrspatial.scene.SpatialSurface
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A web browser floating in front of you, with a keyboard just below your view.
 *
 * - The dot in the middle of your view is the cursor. It is faint over empty space, brighter near something
 *   you can tap, and largest and blue when a tap would hit something (a link, a button, a key).
 * - Tap the temple: tap what the dot is on.
 * - Swipe forward / back along the temple: scroll the page (where the dot is) down / up.
 * - Two-finger tap: bring everything back in front of you.
 * - The keyboard button at the lower left of the page opens and closes the keyboard; tapping a text box on the
 *   page opens it by itself. Tap the address to type a web address or a search.
 */
class BrowserActivity : Activity() {
    private val scene = SpatialScene()
    private val pointer = SpatialPointer(PointerStyle.Dot(sizeDegrees = DOT_IDLE_SIZE, color = DOT_IDLE_COLOR))
    private val main = Handler(Looper.getMainLooper())

    private lateinit var host: SpatialHost
    private lateinit var browser: PageEngine
    private lateinit var browserPanel: SpatialQuad   // the page: a GPU surface, or a copied bitmap as fallback
    private lateinit var toolbar: BrowserToolbar
    private lateinit var toolbarPanel: SpatialPanel
    private lateinit var keyboard: KeyboardView
    private lateinit var keyboardPanel: SpatialPanel
    private lateinit var keyboardButton: KeyboardButtonView
    private lateinit var keyboardButtonPanel: SpatialPanel
    private lateinit var preview: TypingPreview
    private lateinit var previewPanel: SpatialPanel

    // File upload: the floating picker while it is open, and the page's callback waiting for a file.
    private var picker: FilePickerView? = null
    private var pickerPanel: SpatialPanel? = null
    private var fileCallback: ((Uri?) -> Unit)? = null
    private var cameraUri: Uri? = null

    // Android permission requests in flight (microphone, camera, photos), by request code.
    private val permissionWaiters = HashMap<Int, (Boolean) -> Unit>()
    private var nextPermissionCode = 100

    // Keyboard state. Typing goes either into the page or into the address bar.
    private var keyboardOpen = false
    private var openedByTextField = false
    private var typingAddress = false
    private val addressDraft = StringBuilder()
    private var draftUntouched = false  // the first key replaces the whole old address, like a selected field

    // Cursor state.
    private var cursorLevel = 0f      // smoothed 0..2
    private var cursorStyleStep = -1
    private var pageLevel = 0          // last answer from the page: is there something tappable at the dot?
    private var probing = false
    private var lastProbeAt = 0L
    private var ticks = 0
    private var busyFrames = 0         // redraw the page every frame for a moment after input

    // Touchpad gesture being tracked.
    private var downX = 0f
    private var downTime = 0L
    private var maxPointers = 0
    // Pinch to tap (the glasses' camera watches your hand).
    private lateinit var pinch: PinchTracker
    private var handControl = true
    private var handSeen = false
    private var pinchScrolling = false
    private var downHit: PointerHit? = null  // what the dot was on when the finger touched: that is what a tap hits
    private var nextPageDrawAt = 0L    // the page copy is throttled to how long it takes, so taps stay responsive
    private var pageDraws = 0
    private var scrolling = false      // the finger on the temple is dragging the page right now
    private var scrollOriginX = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The glasses' own keyboard would show up flat over the 3D view: keep this window away from it.
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)

        val pageListener = object : PageEngine.Listener {
            override fun onUrlChanged(url: String) { if (!typingAddress) { toolbar.showAddress(url); toolbarPanel.update() } }
            override fun onProgress(percent: Int) { toolbar.showProgress(percent); toolbarPanel.update() }
            override fun onEditableFocus(editable: Boolean) = onPageTextField(editable)
            override fun onMediaRequest(host: String, audio: Boolean, video: Boolean, answer: (Boolean) -> Unit) =
                handleMediaRequest(host, audio, video, answer)
            override fun onAndroidPermissions(permissions: Array<String>, answer: (Boolean) -> Unit) =
                withPermissions(permissions, answer)
            override fun onChooseFile(accept: List<String>, deliver: (Uri?) -> Unit) = chooseFile(accept, deliver)
        }
        browser = if (USE_GECKO) {
            // Firefox's engine, bundled: current, whatever the glasses ship. Rendered at GECKO_DENSITY pixels per CSS px.
            GeckoPage(this, (PAGE_CSS_WIDTH * GECKO_DENSITY).roundToInt(), (PAGE_CSS_HEIGHT * GECKO_DENSITY).roundToInt(),
                GECKO_DENSITY, pageListener)
        } else {
            val density = resources.displayMetrics.density
            OffscreenBrowser(this, (PAGE_CSS_WIDTH * density).roundToInt(), (PAGE_CSS_HEIGHT * density).roundToInt(), pageListener)
        }
        val pageHeight = PAGE_WIDTH * browser.heightPx / browser.widthPx

        // The page.
        // Drawn on the GPU straight into the scene: fast enough for live scrolling and typing.
        browserPanel = scene.add(SpatialSurface(browser.widthPx, browser.heightPx, PAGE_WIDTH, Placement.InFrontOfUser(DISTANCE)) { s ->
            browser.setSurface(s)
            busyFrames = maxOf(busyFrames, 10)  // draw into the new surface right away
        })

        // The toolbar, just above the page.
        toolbar = BrowserToolbar(this, px(PAGE_WIDTH), object : BrowserToolbar.Actions {
            override fun back() = browser.back()
            override fun forward() = browser.forward()
            override fun reload() = browser.reload()
            override fun editAddress() = startTypingAddress()
            override fun smallerText() { browser.textZoom -= 10 }
            override fun biggerText() { browser.textZoom += 10 }
            override fun toggleHand() { handControl = !handControl; updateHand() }
        })
        toolbarPanel = scene.add(SpatialPanel(toolbar.view, PAGE_WIDTH, pixelsPerMeter = UI_PIXELS_PER_METER))
        toolbarPanel.placement = at(0f, pageHeight / 2 + GAP + toolbarPanel.heightMeters / 2)

        // The keyboard button, under the page's lower-left corner.
        keyboardButton = KeyboardButtonView(this, px(BUTTON_WIDTH), px(BUTTON_HEIGHT))
        keyboardButtonPanel = scene.add(SpatialPanel(keyboardButton, BUTTON_WIDTH,
            at(-PAGE_WIDTH / 2 + BUTTON_WIDTH / 2, -pageHeight / 2 - GAP - BUTTON_HEIGHT / 2),
            pixelsPerMeter = UI_PIXELS_PER_METER))

        // The keyboard, below your view: look down to type.
        keyboard = KeyboardView(this, px(KEYBOARD_WIDTH))
        keyboard.listener = object : KeyboardView.Listener {
            override fun onText(text: String) = typeText(text)
            override fun onBackspace() = typeBackspace()
            override fun onEnter() = typeEnter()
            override fun onHide() = setKeyboard(false)
        }
        keyboardPanel = scene.add(SpatialPanel(keyboard, KEYBOARD_WIDTH, pixelsPerMeter = UI_PIXELS_PER_METER))
        // Leaned back like a laptop keyboard (60 degrees from the floor), so it faces you when you look down.
        val keyboardY = -pageHeight / 2 - KEYBOARD_DROP - keyboardPanel.heightMeters / 2
        keyboardPanel.placement = at(0f, keyboardY, KEYBOARD_TILT)

        // What you are typing, just above the keyboard, leaning back with it.
        preview = TypingPreview(this)
        previewPanel = scene.add(SpatialPanel(preview.view, PREVIEW_WIDTH, pixelsPerMeter = UI_PIXELS_PER_METER))
        val rise = keyboardPanel.heightMeters / 2 + PREVIEW_GAP + previewPanel.heightMeters / 2
        val tilt = Math.toRadians(KEYBOARD_TILT.toDouble())
        previewPanel.placement = at(0f, keyboardY + rise * kotlin.math.cos(tilt).toFloat(), KEYBOARD_TILT,
            z = -rise * kotlin.math.sin(tilt).toFloat())
        setKeyboard(false)

        pinch = PinchTracker(this, pinchListener)
        scene.pointer = pointer
        host = SpatialHost.attach(this, scene)
        browser.attach()  // after SpatialHost has set the window's content
        browser.open(HOME_PAGE)
        askForMediaPermissions()
        toolbar.showAddress(HOME_PAGE)
        toolbarPanel.update()
    }

    override fun onResume() {
        super.onResume()
        browser.onResume()
        main.post(tick)
        updateHand()
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        pinch.stop()
        browser.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        deliverFile(null)
        browser.destroy()
        super.onDestroy()
    }

    // ~60 times a second: the cursor's look, the key under it, and new page frames.
    private val tick = object : Runnable {
        override fun run() {
            ticks++
            val hit = pointer.hit
            updateCursor(hit)
            val hoverKey = if (keyboardOpen && hit?.node === keyboardPanel) keyboard.keyAt(hit.pixelX, hit.pixelY, KEY_SNAP_PX) else null
            if (keyboard.setHover(hoverKey)) keyboardPanel.update()
            // The page is redrawn when it changed or right after input. On the GPU this takes a millisecond or two;
            // the fallback copy is slow, so it is held to at most half the time, keeping taps and keys responsive.
            val now = SystemClock.uptimeMillis()
            if (now >= nextPageDrawAt && (busyFrames > 0 || browser.consumeDirty() || ticks % 60 == 0)) {
                val t0 = System.nanoTime()
                redrawPage()
                val ms = (System.nanoTime() - t0) / 1_000_000L
                nextPageDrawAt = now + maxOf(MIN_PAGE_FRAME_MS, ms * 2)
                if (++pageDraws % 120 == 0) Log.i(TAG, "page draw took ${ms} ms")
            }
            if (busyFrames > 0) busyFrames--
            main.postDelayed(this, TICK_MS)
        }
    }

    private fun redrawPage() = browser.redraw()

    // ---- the cursor ----

    private fun updateCursor(hit: PointerHit?) {
        val target = when (hit?.node) {
            null -> 0
            browserPanel -> { askPage(hit); pageLevel }
            keyboardPanel -> if (keyboardOpen) keyboard.proximity(hit.pixelX, hit.pixelY, KEY_SNAP_PX, NEAR_PX) else 0
            toolbarPanel -> toolbar.proximity(hit.pixelX, hit.pixelY, NEAR_PX)
            keyboardButtonPanel -> 2
            pickerPanel -> picker?.let { clickProximity(it.view, hit.pixelX, hit.pixelY, NEAR_PX) } ?: 0
            else -> 0
        }
        if (hit?.node !== browserPanel) pageLevel = 0
        cursorLevel += (target - cursorLevel) * CURSOR_EASE
        val t = (cursorLevel / 2f).coerceIn(0f, 1f)
        val step = (t * 20f).roundToInt()  // only make a new style when it visibly changes
        if (step == cursorStyleStep) return
        cursorStyleStep = step
        val s = step / 20f
        val glow = ((s - 0.5f) * 2f).coerceIn(0f, 1f)  // turns blue in the top half
        val alpha = lerp(DOT_IDLE_ALPHA, 255f, s).roundToInt()
        // Green-tinted while your hand is in view (a pinch will tap), white otherwise; blue near something tappable.
        val baseR = if (handSeen) 150f else 255f
        val baseB = if (handSeen) 170f else 255f
        val color = Color.argb(alpha, lerp(baseR, 77f, glow).roundToInt(), lerp(255f, 208f, glow).roundToInt(),
            lerp(baseB, 225f, glow).roundToInt())
        pointer.style = PointerStyle.Dot(sizeDegrees = lerp(DOT_IDLE_SIZE, DOT_TARGET_SIZE, s), color = color)
    }

    // The page answers asynchronously; ask about 10 times a second, one question at a time.
    private fun askPage(hit: PointerHit) {
        val now = SystemClock.uptimeMillis()
        if (probing || now - lastProbeAt < PROBE_INTERVAL_MS) return
        probing = true
        lastProbeAt = now
        browser.probe(hit.pixelX, hit.pixelY, NEAR_PX * browser.widthPx / px(PAGE_WIDTH)) { level ->
            pageLevel = level
            probing = false
        }
    }

    // ---- touchpad ----

    // Sliding a finger along the temple scrolls the page live: the page moves with the finger while it moves,
    // and a quick flick keeps it gliding. Towards the eye scrolls down.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downTime = event.eventTime; maxPointers = 1; scrolling = false
                downHit = pointer.hit
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, event.pointerCount)
                if (scrolling) { browser.cancelDrag(); scrolling = false }
            }
            MotionEvent.ACTION_MOVE -> if (maxPointers == 1) {
                if (!scrolling && abs(event.x - downX) > SCROLL_START_PX) startScroll(event.x)
                if (scrolling) {
                    browser.moveDrag(-(event.x - scrollOriginX) * browser.heightPx * SCROLL_GAIN / TOUCHPAD_LENGTH_PX)
                    busyFrames = BUSY_SCROLL
                }
            }
            MotionEvent.ACTION_UP -> {
                if (scrolling) { browser.endDrag(); scrolling = false; busyFrames = BUSY_FLING }
                else gesture(event.x - downX, event.eventTime - downTime)
            }
            MotionEvent.ACTION_CANCEL -> if (scrolling) { browser.cancelDrag(); scrolling = false }
        }
        return true  // the touchpad never reaches the off-screen WebView directly
    }

    // Buttons on the glasses (if any arrive as keys) must not type into the page: only the floating keyboard types.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        return when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> super.dispatchKeyEvent(event)
            else -> { if (event.action == KeyEvent.ACTION_DOWN) Log.i(TAG, "ignored glasses key ${event.keyCode}"); true }
        }
    }

    // Thresholds from the sample-pointer app (X3 Pro touchpad: taps 60-90 ms without movement).
    private fun gesture(dx: Float, durationMs: Long) {
        when {
            maxPointers >= 2 -> scene.recenter()
            abs(dx) < TAP_PX && durationMs < TAP_MS -> tap()
        }
    }

    // Puts a finger on the page where the dot is (or in the middle), so the scroll moves what you look at.
    // ---- pinch ----

    private fun updateHand() {
        val on = handControl && has(Manifest.permission.CAMERA)
        if (on && !pinch.isRunning) pinch.start() else if (!on && pinch.isRunning) pinch.stop()
        if (!on) handSeen = false
        toolbar.showHand(handControl, handSeen)
        toolbarPanel.update()
        cursorStyleStep = -1  // redraw the cursor in the right tint
    }

    private val pinchListener = object : PinchTracker.Listener {
        override fun onHand(visible: Boolean) {
            handSeen = visible
            toolbar.showHand(handControl, visible)
            toolbarPanel.update()
            cursorStyleStep = -1
        }

        // Like a finger on the temple: remember what the cursor is on now, tap it on release unless it was a drag.
        override fun onPinchStart() {
            downHit = pointer.hit
            pinchScrolling = false
        }

        override fun onPinchMove(dy: Float) {
            if (!pinchScrolling && kotlin.math.abs(dy) > PINCH_DRAG_START) {
                val hit = pointer.hit?.takeIf { it.node === browserPanel } ?: return
                browser.beginDrag(hit.pixelX, hit.pixelY)
                pinchScrolling = true
            }
            if (pinchScrolling) {
                // Grab and drag: the page follows the hand (hand up, page moves up, you read further down).
                browser.moveDrag(dy * browser.heightPx * PINCH_SCROLL_GAIN)
                busyFrames = BUSY_SCROLL
            }
        }

        override fun onPinchEnd() {
            if (pinchScrolling) { browser.endDrag(); pinchScrolling = false; busyFrames = BUSY_FLING }
            else tap()
            downHit = null
        }
    }

    private fun startScroll(touchX: Float) {
        val hit = pointer.hit?.takeIf { it.node === browserPanel }
        browser.beginDrag(hit?.pixelX ?: (browser.widthPx / 2f), hit?.pixelY ?: (browser.heightPx / 2f))
        scrolling = true
        scrollOriginX = touchX
    }

    private fun tap() {
        val hit = downHit ?: pointer.hit ?: return
        when (hit.node) {
            keyboardPanel -> if (keyboardOpen) {
                val key = keyboard.keyAt(hit.pixelX, hit.pixelY, KEY_SNAP_PX)
                if (key != null) {
                    keyboard.press(key)
                    keyboard.flash(key)  // the key lights up so you can see the tap landed
                    main.postDelayed({ keyboard.flash(null); keyboardPanel.update() }, KEY_FLASH_MS)
                }
                keyboardPanel.update()
            }
            keyboardButtonPanel -> setKeyboard(!keyboardOpen)
            toolbarPanel -> toolbarPanel.performClickAt(hit)
            pickerPanel -> pickerPanel?.performClickAt(hit)
            browserPanel -> {
                if (typingAddress) stopTypingAddress()
                browser.tap(hit.pixelX, hit.pixelY)
                busyFrames = 40
                // Opens (or closes) the keyboard if the tap focused (or left) a text box.
                main.postDelayed({ browser.checkFocusedField() }, FOCUS_CHECK_MS)
            }
        }
    }

    // ---- microphone and camera for web pages ----

    // Voice input, voice mode and video on the AI chat sites. Other sites are refused, as a normal browser would
    // ask you first; add sites to TRUSTED_MEDIA_SITES to allow them.
    private fun handleMediaRequest(host: String, audio: Boolean, video: Boolean, answer: (Boolean) -> Unit) {
        val h = host.lowercase()
        if (TRUSTED_MEDIA_SITES.none { h == it || h.endsWith(".$it") }) {
            Log.i(TAG, "refused microphone/camera for $h")
            answer(false)
            return
        }
        val needed = buildList {
            if (audio) add(Manifest.permission.RECORD_AUDIO)
            if (video) add(Manifest.permission.CAMERA)
        }
        withPermissions(needed.toTypedArray()) { granted ->
            Log.i(TAG, "microphone/camera for $h: ${if (granted) "allowed" else "Android permission missing"}")
            answer(granted)
        }
    }

    // ---- file upload ----

    private fun chooseFile(accept: List<String>, deliver: (Uri?) -> Unit) {
        fileCallback?.invoke(null)  // a picker that was still open counts as cancelled
        fileCallback = deliver
        closePicker()
        val (images, videos) = RecentMedia.wanted(accept)
        val canTakePhoto = images && Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(packageManager) != null
        val camera: (() -> Unit)? = if (canTakePhoto) ({ takePhoto() }) else null
        val p = FilePickerView(this, px(PICKER_WIDTH), onPick = { deliverFile(it) }, onCamera = camera,
            onCancel = { deliverFile(null) })
        // Closer than the page, in front of wherever you are looking.
        val panel = scene.add(SpatialPanel(p.view, PICKER_WIDTH, Placement.InFrontOfUser(PICKER_DISTANCE),
            pixelsPerMeter = UI_PIXELS_PER_METER))
        picker = p
        pickerPanel = panel
        withPermissions(mediaReadPermissions()) { granted ->
            if (picker !== p) return@withPermissions
            if (!granted) {
                p.setItems(emptyList(), emptyList(), "Photo access is off, so recent photos can't be listed.")
                panel.update()
                return@withPermissions
            }
            Thread {
                val items = RecentMedia.query(this, images, videos, PICKER_ITEMS)
                main.post { if (picker === p) { p.setItems(items, emptyList(), "No photos or videos yet."); panel.update() } }
                val thumbs = items.map { RecentMedia.thumbnail(this, it) }
                main.post { if (picker === p) { p.setItems(items, thumbs, "No photos or videos yet."); panel.update() } }
            }.start()
        }
    }

    /** Hands [uri] (null: cancelled) to the page and closes the picker. */
    private fun deliverFile(uri: Uri?) {
        val callback = fileCallback ?: return
        fileCallback = null
        callback(uri)
        closePicker()
        busyFrames = 40
    }

    private fun closePicker() {
        pickerPanel?.let { scene.remove(it) }
        pickerPanel = null
        picker = null
    }

    // The glasses' camera app takes the photo (it shows flat for a moment), saved to Pictures/XR Browser.
    private fun takePhoto() {
        withPermissions(arrayOf(Manifest.permission.CAMERA)) { ok ->
            if (!ok || fileCallback == null) return@withPermissions
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "XR_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/XR Browser")
            }
            val uri = runCatching { contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }
                .getOrNull() ?: return@withPermissions
            cameraUri = uri
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            @Suppress("DEPRECATION")
            runCatching { startActivityForResult(intent, REQUEST_CAMERA) }.onFailure {
                Log.e(TAG, "no camera app: $it")
                runCatching { contentResolver.delete(uri, null, null) }
                cameraUri = null
            }
        }
    }

    @Deprecated("Activity result API of the platform Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAMERA) return
        val uri = cameraUri
        cameraUri = null
        if (resultCode == RESULT_OK && uri != null) deliverFile(uri)
        else uri?.let { runCatching { contentResolver.delete(it, null, null) } }  // cancelled: the picker stays open
    }

    // ---- Android permissions ----

    // The browser engine only sees a microphone or camera if the app already has permission when the page looks
    // for one, so ask once at start (Android shows its dialog flat on the glasses; answer with the touchpad), then
    // reload the page so it finds them.
    private fun askForMediaPermissions() {
        val all = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) + mediaReadPermissions()
        if (all.all { has(it) }) return
        withPermissions(all) { browser.reload(); updateHand() }
    }

    // The system asks on the glasses' flat screen the first time (the 3D view pauses until you answer).
    private fun withPermissions(permissions: Array<String>, then: (Boolean) -> Unit) {
        val missing = permissions.filter { !has(it) }
        if (missing.isEmpty()) { then(true); return }
        val code = nextPermissionCode++
        permissionWaiters[code] = then
        requestPermissions(missing.toTypedArray(), code)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permissionWaiters.remove(requestCode)?.invoke(grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED })
    }

    private fun has(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun mediaReadPermissions() =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    // ---- keyboard ----

    private fun setKeyboard(open: Boolean, byTextField: Boolean = false) {
        keyboardOpen = open
        openedByTextField = open && byTextField
        if (open) keyboard.reset() else keyboard.setHover(null)
        if (!open && typingAddress) stopTypingAddress()
        // A closed keyboard stays in the scene, just invisible: that way it keeps its place under the page
        // (a node that is not drawn would be placed again wherever you look when it comes back).
        keyboardPanel.opacity = if (open) 1f else HIDDEN_OPACITY
        keyboardPanel.update()
        previewPanel.opacity = if (open) 1f else HIDDEN_OPACITY
        if (open) refreshPreview()
        keyboardButton.open = open
        keyboardButtonPanel.update()
        Log.i(TAG, "keyboard ${if (open) "open" else "closed"}${if (byTextField) " (text box)" else ""}")
    }

    private fun onPageTextField(editable: Boolean) {
        if (typingAddress) return
        if (editable && !keyboardOpen) setKeyboard(true, byTextField = true)
        else if (!editable && keyboardOpen && openedByTextField) setKeyboard(false)
        else if (keyboardOpen) refreshPreview()
    }

    private fun startTypingAddress() {
        typingAddress = true
        addressDraft.setLength(0)
        addressDraft.append(browser.url)
        draftUntouched = true
        if (!keyboardOpen) setKeyboard(true)
        showDraft()
    }

    private fun stopTypingAddress() {
        typingAddress = false
        toolbar.showAddress(browser.url)
        toolbarPanel.update()
    }

    private fun showDraft() {
        toolbar.showAddress(browser.url, draft = addressDraft.toString())
        toolbarPanel.update()
        preview.show(addressDraft.toString(), hint = "Search or type a web address")
        previewPanel.update()
    }

    // Shows what the focused text box now holds. Keys reach the page a moment after they are sent, so look twice.
    private fun refreshPreview() {
        if (typingAddress) { showDraft(); return }
        val read = Runnable {
            browser.readField { field ->
                if (typingAddress) return@readField
                if (field == null) preview.show("", hint = "Tap a text box on the page") else preview.show(field.text, field.caret, field.hint)
                previewPanel.update()
            }
        }
        main.postDelayed(read, PREVIEW_DELAY_MS)
        main.postDelayed(read, PREVIEW_DELAY_MS * 4)
    }

    private fun typeText(text: String) {
        if (!typingAddress) { browser.type(text); busyFrames = 20; refreshPreview(); return }
        if (draftUntouched) { addressDraft.setLength(0); draftUntouched = false }
        addressDraft.append(text)
        showDraft()
    }

    private fun typeBackspace() {
        if (!typingAddress) { browser.backspace(); busyFrames = 20; refreshPreview(); return }
        if (draftUntouched) { addressDraft.setLength(0); draftUntouched = false }
        else if (addressDraft.isNotEmpty()) addressDraft.setLength(addressDraft.length - 1)
        showDraft()
    }

    private fun typeEnter() {
        if (!typingAddress) { browser.enter(); busyFrames = 40; refreshPreview(); return }
        val target = addressDraft.toString()
        stopTypingAddress()
        setKeyboard(false)
        browser.open(target)
    }

    // ---- layout helpers ----

    /** Placed with the page: [x] right and [y] up from the page's centre, in metres. */
    private fun at(x: Float, y: Float, tilt: Float? = null, z: Float = 0f) =
        Placement.InFrontOfUser(DISTANCE, offset = Vector3(x, y, z), tiltDegrees = tilt)

    /** Metres to texture pixels for the toolbar, keyboard and button. */
    private fun px(meters: Float) = (meters * UI_PIXELS_PER_METER).roundToInt()

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private companion object {
        const val TAG = "XrBrowser"
        const val REQUEST_CAMERA = 7

        /** Sites that may use the microphone and camera (each also matches its subdomains). */
        val TRUSTED_MEDIA_SITES = listOf(
            "chatgpt.com", "openai.com", "claude.ai", "gemini.google.com", "copilot.microsoft.com",
            "perplexity.ai", "grok.com", "meta.ai", "deepseek.com", "mistral.ai",
        )

        // The file picker floats a little in front of the page.
        const val PICKER_WIDTH = 0.64f
        const val PICKER_DISTANCE = 1.25f
        const val PICKER_ITEMS = 12
        const val HOME_PAGE = "https://www.google.com"

        // Layout, in metres. The X3 Pro shows about 24 x 18 degrees (~26 screen pixels per degree): at 1.5 m that
        // is ~0.64 x 0.48 m. The page is a big screen hanging in front of you, larger than the view (~36 x 24
        // degrees): look around it like a TV up close. Nothing here is tied to the glasses' field of view.
        const val DISTANCE = 1.5f
        const val PAGE_WIDTH = 0.96f       // ~36 degrees
        const val GAP = 0.012f
        const val KEYBOARD_WIDTH = 0.8f
        const val KEYBOARD_DROP = 0.085f   // space between the page and the keyboard, where the typing preview sits
        const val PREVIEW_WIDTH = 0.64f
        const val PREVIEW_GAP = 0.012f
        const val PREVIEW_DELAY_MS = 40L
        const val KEYBOARD_TILT = 30f      // top edge leans back 30 degrees: the keyboard sits at 60 degrees
        const val BUTTON_WIDTH = 0.07f
        const val BUTTON_HEIGHT = 0.048f

        // The page's size in CSS pixels (what a website sees as the screen). 552 wide at 0.96 m makes each CSS pixel
        // ~1.75 screen pixels, so ordinary 16 px text has capitals ~20 screen pixels tall, like the cube sample's
        // title. Text size stays the same if PAGE_WIDTH and this change together (keep ~575 CSS px per metre);
        // the A- / A+ buttons change text size without changing the layout.
        const val PAGE_CSS_WIDTH = 552
        const val PAGE_CSS_HEIGHT = 368

        // Toolbar, keyboard and keyboard button are drawn at 800 texture pixels per metre (the SDK default is 1000),
        // which scales their text up by 1.25 to match the page.
        const val UI_PIXELS_PER_METER = 800f

        // Cursor: faint and small over nothing, bigger and blue on something tappable.
        const val DOT_IDLE_SIZE = 0.4f
        const val DOT_TARGET_SIZE = 1.0f
        const val DOT_IDLE_ALPHA = 90f
        val DOT_IDLE_COLOR = Color.argb(90, 255, 255, 255)
        const val CURSOR_EASE = 0.22f
        const val NEAR_PX = 28f            // "near something": within this many pixels (~1 degree)
        const val KEY_SNAP_PX = 10f        // a tap this close to a key still types it
        const val PROBE_INTERVAL_MS = 90L

        const val HIDDEN_OPACITY = 0.001f
        const val TICK_MS = 16L
        const val FOCUS_CHECK_MS = 350L

        // Scrolling: the touchpad is ~1280 units long; a full slide moves the page 1.5 page heights (more if flicked).
        const val TOUCHPAD_LENGTH_PX = 1280f
        const val SCROLL_GAIN = 1.5f
        const val SCROLL_START_PX = 90f    // movement before a touch counts as scrolling rather than a tap
        const val PINCH_DRAG_START = 0.15f   // hand moves this far (in hand sizes) while pinched: it's a drag
        const val PINCH_SCROLL_GAIN = 0.5f   // page heights per hand size of movement
        const val MIN_PAGE_FRAME_MS = 16L
        /** True: the page runs on GeckoView (bundled Firefox engine). False: the glasses' own WebView (2021). */
        const val USE_GECKO = true
        /** Gecko's page pixels per CSS pixel: 1.5 keeps text crisp on the glasses without drawing more than needed. */
        const val GECKO_DENSITY = 1.5f
        const val KEY_FLASH_MS = 160L
        const val BUSY_SCROLL = 12         // frames to keep redrawing after each finger movement
        const val BUSY_FLING = 90          // and after the finger lifts, while the page glides
        const val TAP_PX = 90f
        const val TAP_MS = 350L
    }
}
