package io.github.glassesapp

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import io.github.xrlink.protocol.ViewLink

/*
 * The Menu: the dials that sharpen what the glasses show, the text, pocket mode and the rest. Its icon opens it. Its buttons are pressed like A Eye's: look and tap the temple, look and
 * pinch; "display" opens and closes the panel.
 */

/** What the wearer set, kept across runs. Each dial is 0..10; 5 is the resting point of contrast and brightness. */
class DisplaySettings(private val prefs: SharedPreferences) {
    var enabled = prefs.getBoolean("enhance", true)
    var sharpness = prefs.getInt("sharpness", 4)
    var clarity = prefs.getInt("clarity", 2)
    var contrast = prefs.getInt("contrast", 5)
    var brightness = prefs.getInt("brightness", 5)
    var mono = prefs.getBoolean("mono", false)
    /** 0 normal, 1 high, 2 max: an index into [ViewLink.DETAIL_SIDES]. */
    var detail = prefs.getInt("detail", 0).coerceIn(0, ViewLink.DETAIL_SIDES.size - 1)
    /** The glasses' own text: its size (0..10, 4 as designed) and face (an index into [Fonts.FACES]). */
    var textSize = prefs.getInt("text_size", 4).coerceIn(0, 10)
    var font = prefs.getInt("font", 0).coerceIn(0, Fonts.FACES.size - 1)
    /** Pocket mode by itself when the phone is pocketed while connected (the phone keeps the setting; this is what was last asked). */
    var pocketAuto = prefs.getBoolean("pocket_auto", true)
    /** The hand's bones shown (for tuning the pinch). */
    var bones = prefs.getBoolean("bones", false)
    /** Speech tap: saying "tap" taps where the cursor is. */
    var speechTap = prefs.getBoolean("speech_tap", false)
    /** How the bubble sits in the room: 0 free (stays put), 1 follows the head round gently, 2 fixed to the glasses. */
    var worldLock = prefs.getInt("world_lock", 0).coerceIn(0, 2)
    /** Steady: the head tracking's jitter smoothed out of the picture (see [Steady]). */
    var steady = prefs.getBoolean("steady", true)
    /** Six degrees of freedom: the bubble stays in the room as the wearer moves about (the top bar's 3DoF / 6DoF button). */
    var sixDof = prefs.getBoolean("six_dof", false)
    /** The Performance Explorer's profile: 0 Balanced, 1 Performance, 2 Power Saving. */
    var profile = prefs.getInt("profile", 0).coerceIn(0, 2)
    /** The Performance Explorer as an app in the row of icons (on), or nowhere at all (off). */
    var explorer = prefs.getBoolean("explorer", true)
    /** The app launcher (opens RayNeo's apps and your sideloaded ones) as an app in the row, or off. */
    var launcher = prefs.getBoolean("launcher", true)

    val detailSide get() = ViewLink.DETAIL_SIDES[detail]
    /** The size as a multiplier: 0.76 .. 1.36, 1 at 4. */
    val textScale get() = 0.76f + 0.06f * textSize

    fun reset() { enabled = true; sharpness = 4; clarity = 2; contrast = 5; brightness = 5; mono = false; detail = 0; textSize = 4; font = 0 }

    fun save() {
        prefs.edit().putBoolean("enhance", enabled).putInt("sharpness", sharpness).putInt("clarity", clarity)
            .putInt("contrast", contrast).putInt("brightness", brightness).putBoolean("mono", mono).putInt("detail", detail)
            .putInt("text_size", textSize).putInt("font", font).putBoolean("pocket_auto", pocketAuto).putBoolean("bones", bones)
            .putBoolean("speech_tap", speechTap).putInt("world_lock", worldLock).putBoolean("steady", steady)
            .putBoolean("six_dof", sixDof).putInt("profile", profile).putBoolean("explorer", explorer).putBoolean("launcher", launcher).apply()
    }

    /** Puts the dials on the [Enhancer] and the text choices on [Fonts]. */
    fun apply(context: Context, e: Enhancer) {
        e.enabled = enabled
        e.sharpen = sharpness / 10f * 2f               // up to twice the difference added back
        e.clarity = clarity / 10f * 1.5f
        e.contrast = 1f + (contrast - 5) / 5f * 0.8f    // 0.2 .. 1.8
        e.gamma = Math.pow(0.6, (brightness - 5) / 5.0).toFloat()  // 5 is as it comes; 10 lifts the mid tones a lot
        e.mono = mono
        if (Fonts.face != font || Fonts.scale != textScale || Fonts.generation == 0) Fonts.choose(context, font, textScale)
    }
}

object DisplayButtons {
    const val NONE = -1
    const val ENHANCE = 0
    const val MONO = 1
    const val RESET = 2
    const val CLOSE = 3
    const val DETAIL_NORMAL = 4
    const val DETAIL_HIGH = 5
    const val DETAIL_MAX = 6
    const val FONT_PREVIOUS = 7
    const val FONT_NEXT = 8
    /** Pocket mode on the phone now (the phone says whether it is on: [DisplayPanel.pocketOn]). */
    const val POCKET = 30
    const val POCKET_AUTO = 31
    const val BONES = 32
    const val SPEECH_TAP = 34
    const val STEADY = 33
    /** The Performance Explorer: an app in the row of icons, or off altogether. */
    const val EXPLORER = 50
    /** The app launcher as an app in the row, or off altogether. */
    const val LAUNCHER = 52
    /** Brings every app back into a row in front of the wearer, a little above eye level (also: four taps on the temple). */
    const val CALIBRATE = 51
    const val WORLD_FREE = 40
    const val WORLD_FOLLOW = 41
    const val WORLD_RIGID = 42
    /** The pages of the menu, back and forward. */
    const val PAGE_BACK = 35
    const val PAGE_NEXT = 36
    // The dials: minus is 10 + dial, plus is 20 + dial.
    const val SHARPNESS = 0
    const val CLARITY = 1
    const val CONTRAST = 2
    const val BRIGHTNESS = 3
    const val TEXT_SIZE = 4
    /** The glasses' own display brightness and sound volume (the Glasses page; the activity sets them). */
    const val SYS_BRIGHTNESS = 5
    const val SYS_VOLUME = 6
    fun minus(dial: Int) = 10 + dial
    fun plus(dial: Int) = 20 + dial
    /** The glasses' "VR" display brightness (the Device page). */
    const val VR_BRIGHTNESS = 7
    fun isMinus(id: Int) = id in 10..17
    fun isPlus(id: Int) = id in 20..27
    /** The Glasses page's buttons: all the activity's (they change the glasses, not this app's settings). */
    const val TIMEOUT = 60
    const val HOME = 61
    const val LINK_WIFI = 62
    const val LINK_BLUETOOTH = 63
    const val LINK_SETTINGS = 64
    const val LINK_RAYNEO = 65
    /** The Device page's: system animations, stay awake on charge, double-tap to wake, show touches, more of Android's screens. */
    const val ANIMATIONS = 66
    const val STAY_AWAKE = 67
    const val TAP_WAKE = 68
    const val TOUCHES = 69
    const val LINK_DEVELOPER = 70
    const val LINK_APPS = 71
    const val LINK_BATTERY = 72
    const val LINK_STORAGE = 73
    fun isGlasses(id: Int) = id in 60..73 || dialOf(id).let { (isMinus(id) || isPlus(id)) && it >= SYS_BRIGHTNESS }
    fun dialOf(id: Int) = id % 10
}

/**
 * The Menu, in pages (the lenses are narrow: one column of rows at a time). Picture: the Enhance switch, four
 * dials each with a bar and − +, Mono, the phone's picture size. Text: the text's size and face (◀ ▶ through
 * [Fonts.FACES], drawn in the face so it shows itself). Controls: speech tap, the hand's bones, pocket mode and
 * its by-itself switch. The title row has the page buttons; the last row Reset and Close. The activity presses
 * the button [buttonAt] names; [press] changes the setting (pocket mode is the activity's: the phone does it).
 */
class DisplayPanel(context: Context, val settings: DisplaySettings) : View(context) {
    var hover = DisplayButtons.NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = DisplayButtons.NONE
        set(value) { field = value; invalidate() }
    /** What the dials are doing, shown under the title. */
    var note = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Pocket mode is on, as the phone last said. */
    var pocketOn = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Why pocket mode can't be ("" when it can), as the phone last said. */
    var pocketNote = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    /** The Glasses page, as the activity last read it from the glasses: brightness and volume 0..10, and the rest. */
    var sysBrightness = 5
    var sysVolume = 5
    var timeoutWords = ""
    var homeOn = false
    var glassesNote = ""
    /** The Device page, as last read from the glasses. */
    var animationsOn = true
    var stayAwake = false
    var tapWake = false
    var showTouches = false
    var vrBrightness = 5
    var deviceNote = ""
    /** Which page: see [PAGES]. */
    var page = 0
        private set

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val buttons = LinkedHashMap<Int, RectF>()
    private val bars = HashMap<Int, RectF>()

    val widthPx: Int = PAD + COL_W + PAD
    val heightPx: Int = PAD + TITLE_H + (ROWS * ROW_H) + PAD

    init { layoutButtons() }

    private fun layoutButtons() {
        buttons.clear(); bars.clear()
        val left = PAD.toFloat()
        val right = left + COL_W
        val labelX = left + LABEL_W
        // The page buttons, in the title row.
        buttons[DisplayButtons.PAGE_NEXT] = RectF(right - PAGE_BTN, PAD + 4f, right, PAD + TITLE_H - 12f)
        buttons[DisplayButtons.PAGE_BACK] = RectF(right - 2 * PAGE_BTN - 8f, PAD + 4f, right - PAGE_BTN - 8f, PAD + TITLE_H - 12f)
        var y = (PAD + TITLE_H).toFloat()
        fun row(): RectF { val r = RectF(left, y + 5f, right, y + ROW_H - 5f); y += ROW_H; return r }
        fun dial(dial: Int) {
            val r = row()
            buttons[DisplayButtons.plus(dial)] = RectF(r.right - BTN, r.top, r.right, r.bottom)
            buttons[DisplayButtons.minus(dial)] = RectF(r.right - 2 * BTN - 8f, r.top, r.right - BTN - 8f, r.bottom)
            bars[dial] = RectF(labelX, r.centerY() - 6f, r.right - 2 * BTN - 20f, r.centerY() + 6f)
        }
        fun switch(id: Int) { row().let { r -> buttons[id] = RectF(r.right - SWITCH_W, r.top, r.right, r.bottom) } }
        when (page) {
            PAGE_PICTURE -> {
                switch(DisplayButtons.ENHANCE)
                for (d in DisplayButtons.SHARPNESS..DisplayButtons.BRIGHTNESS) dial(d)
                switch(DisplayButtons.MONO)
                row().let { r ->
                    val w = (r.right - labelX - 16f) / 3f
                    buttons[DisplayButtons.DETAIL_NORMAL] = RectF(labelX, r.top, labelX + w, r.bottom)
                    buttons[DisplayButtons.DETAIL_HIGH] = RectF(labelX + w + 8f, r.top, labelX + 2 * w + 8f, r.bottom)
                    buttons[DisplayButtons.DETAIL_MAX] = RectF(labelX + 2 * w + 16f, r.top, r.right, r.bottom)
                }
            }
            PAGE_TEXT -> {
                dial(DisplayButtons.TEXT_SIZE)
                row().let { r ->  // the face: its name between ◀ and ▶
                    buttons[DisplayButtons.FONT_NEXT] = RectF(r.right - BTN, r.top, r.right, r.bottom)
                    buttons[DisplayButtons.FONT_PREVIOUS] = RectF(labelX, r.top, labelX + BTN, r.bottom)
                }
            }
            PAGE_GLASSES -> {
                dial(DisplayButtons.SYS_BRIGHTNESS)
                dial(DisplayButtons.SYS_VOLUME)
                switch(DisplayButtons.TIMEOUT)
                switch(DisplayButtons.HOME)
                row().let { r ->
                    val w = (r.width() - 8f) / 2f
                    buttons[DisplayButtons.LINK_WIFI] = RectF(r.left, r.top, r.left + w, r.bottom)
                    buttons[DisplayButtons.LINK_BLUETOOTH] = RectF(r.left + w + 8f, r.top, r.right, r.bottom)
                }
                row().let { r ->
                    val w = (r.width() - 8f) / 2f
                    buttons[DisplayButtons.LINK_SETTINGS] = RectF(r.left, r.top, r.left + w, r.bottom)
                    buttons[DisplayButtons.LINK_RAYNEO] = RectF(r.left + w + 8f, r.top, r.right, r.bottom)
                }
            }
            PAGE_DEVICE -> {
                switch(DisplayButtons.ANIMATIONS)
                switch(DisplayButtons.STAY_AWAKE)
                switch(DisplayButtons.TAP_WAKE)
                switch(DisplayButtons.TOUCHES)
                dial(DisplayButtons.VR_BRIGHTNESS)
                row().let { r ->
                    val w = (r.width() - 8f) / 2f
                    buttons[DisplayButtons.LINK_DEVELOPER] = RectF(r.left, r.top, r.left + w, r.bottom)
                    buttons[DisplayButtons.LINK_APPS] = RectF(r.left + w + 8f, r.top, r.right, r.bottom)
                }
                row().let { r ->
                    val w = (r.width() - 8f) / 2f
                    buttons[DisplayButtons.LINK_BATTERY] = RectF(r.left, r.top, r.left + w, r.bottom)
                    buttons[DisplayButtons.LINK_STORAGE] = RectF(r.left + w + 8f, r.top, r.right, r.bottom)
                }
            }
            else -> {
                switch(DisplayButtons.SPEECH_TAP)
                switch(DisplayButtons.BONES)
                switch(DisplayButtons.POCKET)
                switch(DisplayButtons.POCKET_AUTO)
                row().let { r ->  // the world: three ways
                    val w = (r.right - labelX - 16f) / 3f
                    buttons[DisplayButtons.WORLD_FREE] = RectF(labelX, r.top, labelX + w, r.bottom)
                    buttons[DisplayButtons.WORLD_FOLLOW] = RectF(labelX + w + 8f, r.top, labelX + 2 * w + 8f, r.bottom)
                    buttons[DisplayButtons.WORLD_RIGID] = RectF(labelX + 2 * w + 16f, r.top, r.right, r.bottom)
                }
                switch(DisplayButtons.STEADY)
                row().let { r ->  // the apps row: the Explorer and Apps switches, and line-up (calibrate)
                    val w = (r.right - labelX - 16f) / 3f
                    buttons[DisplayButtons.EXPLORER] = RectF(labelX, r.top, labelX + w, r.bottom)
                    buttons[DisplayButtons.LAUNCHER] = RectF(labelX + w + 8f, r.top, labelX + 2 * w + 8f, r.bottom)
                    buttons[DisplayButtons.CALIBRATE] = RectF(labelX + 2 * w + 16f, r.top, r.right, r.bottom)
                }
            }
        }
        y = (PAD + TITLE_H + (ROWS - 1) * ROW_H).toFloat()  // the last row, on every page
        row().let { r ->
            buttons[DisplayButtons.RESET] = RectF(r.left, r.top, r.left + 130f, r.bottom)
            buttons[DisplayButtons.CLOSE] = RectF(r.right - 150f, r.top, r.right, r.bottom)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    /** The button at ([x], [y]) within [snap] pixels, or [DisplayButtons.NONE]. */
    fun buttonAt(x: Float, y: Float, snap: Float): Int {
        for ((id, r) in buttons) if (AiButtons.on(r, x, y, snap)) return id
        return DisplayButtons.NONE
    }

    /** Presses [id]: true when a setting changed (the caller applies and saves). Close and Pocket are the caller's. */
    fun press(id: Int): Boolean {
        val s = settings
        when {
            id == DisplayButtons.PAGE_NEXT || id == DisplayButtons.PAGE_BACK -> {
                page = (page + (if (id == DisplayButtons.PAGE_NEXT) 1 else PAGES.size - 1)) % PAGES.size
                hover = DisplayButtons.NONE; layoutButtons(); invalidate(); return false
            }
            id == DisplayButtons.ENHANCE -> s.enabled = !s.enabled
            id == DisplayButtons.MONO -> s.mono = !s.mono
            id == DisplayButtons.DETAIL_NORMAL -> s.detail = 0
            id == DisplayButtons.DETAIL_HIGH -> s.detail = 1
            id == DisplayButtons.DETAIL_MAX -> s.detail = 2
            id == DisplayButtons.FONT_NEXT -> s.font = (s.font + 1) % Fonts.FACES.size
            id == DisplayButtons.FONT_PREVIOUS -> s.font = (s.font + Fonts.FACES.size - 1) % Fonts.FACES.size
            id == DisplayButtons.POCKET_AUTO -> s.pocketAuto = !s.pocketAuto
            id == DisplayButtons.BONES -> s.bones = !s.bones
            id == DisplayButtons.SPEECH_TAP -> s.speechTap = !s.speechTap
            id == DisplayButtons.STEADY -> s.steady = !s.steady
            id == DisplayButtons.EXPLORER -> s.explorer = !s.explorer
            id == DisplayButtons.LAUNCHER -> s.launcher = !s.launcher
            id == DisplayButtons.WORLD_FREE -> s.worldLock = 0
            id == DisplayButtons.WORLD_FOLLOW -> s.worldLock = 1
            id == DisplayButtons.WORLD_RIGID -> s.worldLock = 2
            id == DisplayButtons.RESET -> s.reset()
            DisplayButtons.isMinus(id) || DisplayButtons.isPlus(id) -> {
                val step = if (DisplayButtons.isPlus(id)) 1 else -1
                when (DisplayButtons.dialOf(id)) {
                    DisplayButtons.SHARPNESS -> s.sharpness = (s.sharpness + step).coerceIn(0, 10)
                    DisplayButtons.CLARITY -> s.clarity = (s.clarity + step).coerceIn(0, 10)
                    DisplayButtons.CONTRAST -> s.contrast = (s.contrast + step).coerceIn(0, 10)
                    DisplayButtons.BRIGHTNESS -> s.brightness = (s.brightness + step).coerceIn(0, 10)
                    DisplayButtons.TEXT_SIZE -> s.textSize = (s.textSize + step).coerceIn(0, 10)
                }
                // Turning a picture dial means you want the picture dials on.
                if (!s.enabled && DisplayButtons.dialOf(id) != DisplayButtons.TEXT_SIZE) s.enabled = true
            }
            else -> return false
        }
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val s = settings
        fill.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(2f, 2f, width - 2f, height - 2f, 14f, 14f, fill)
        edge.color = AiButtons.ACCENT
        canvas.drawRoundRect(2f, 2f, width - 2f, height - 2f, 14f, 14f, edge)
        // Title and the note. This panel's own writing is capped a little: its rows are a fixed height.
        text.textAlign = Paint.Align.LEFT
        Fonts.text(text, 24f, isBold = true, most = 1.2f)
        text.color = AiButtons.WHITE
        canvas.drawText("Menu · ${PAGES[page]}", PAD.toFloat(), PAD + 26f, text)
        Fonts.text(text, 15f, most = 1.2f)
        text.color = AiButtons.GREY
        canvas.drawText("Page ${page + 1} of ${PAGES.size}" + if (note.isEmpty()) "" else " · $note", PAD.toFloat(), PAD + 50f, text)

        val off = !s.enabled
        val left = PAD.toFloat()
        var y = (PAD + TITLE_H).toFloat()
        fun label(name: String, value: String, dim: Boolean = false, small: Boolean = false) {
            if (name.isNotEmpty()) {
                Fonts.text(text, 18f, isBold = true, most = 1.2f)
                text.color = if (dim) AiButtons.GREY else AiButtons.WHITE
                text.textAlign = Paint.Align.LEFT
                canvas.drawText(name, left, y + ROW_H / 2f + 6f, text)
            }
            if (value.isNotEmpty()) {
                Fonts.text(text, if (small) 14f else 15f, most = 1.2f)
                text.color = AiButtons.GREY
                text.textAlign = Paint.Align.LEFT
                canvas.drawText(value, left, y + ROW_H / 2f + (if (name.isEmpty()) 6f else 24f), text)
            }
            y += ROW_H
        }
        when (page) {
            PAGE_PICTURE -> {
                label("Enhance", if (off) "Off: the picture as it comes" else "On")
                label("Sharpness", "${s.sharpness}", off)
                label("Clarity", "${s.clarity} · fine edges", off)
                label("Contrast", if (s.contrast == 5) "5 · as it comes" else "${s.contrast}", off)
                label("Brightness", if (s.brightness == 5) "5 · as it comes" else "${s.brightness}", off)
                label("Mono", if (s.mono) "Black and white text" else "Colour", off)
                label("Phone", "picture ${s.detailSide} px")
            }
            PAGE_TEXT -> {
                label("Text size", "${s.textSize}" + if (s.textSize == 4) " · as designed" else "")
                // The face's row: its name in the face itself, and the easily mixed-up letters under it.
                val face = Fonts.FACES[s.font]
                val fontRow = y
                label("Font", "")
                val l = left + LABEL_W + BTN + 8f
                val r = left + COL_W - BTN - 8f
                val mid = (l + r) / 2f
                text.textAlign = Paint.Align.CENTER
                Fonts.text(text, 18f, isBold = true, most = 1.2f)
                text.color = AiButtons.WHITE
                if (text.measureText(face.name) > r - l - 8f) text.textSize *= (r - l - 8f) / text.measureText(face.name)
                canvas.drawText(face.name, mid, fontRow + ROW_H / 2f + 1f, text)
                Fonts.text(text, 14f, most = 1.2f)
                text.color = AiButtons.GREY
                canvas.drawText(Fonts.SAMPLE, mid, fontRow + ROW_H / 2f + 20f, text)
                label("", "The size and face of everything the glasses write:", small = true)
                label("", "A Eye, this menu, the keyboard, the top bar. Not the", small = true)
                label("", "phone's own screen, which is the phone's.", small = true)
                label("", face.note.replaceFirstChar { it.uppercase() }, small = true)
            }
            PAGE_GLASSES -> {
                label("Brightness", "$sysBrightness · the glasses' display")
                label("Volume", "$sysVolume")
                label("Sleep after", timeoutWords)
                label("Home screen", if (homeOn) "This app can be Home" else "RayNeo's launcher")
                label("", "")
                label("", "")
                label("", glassesNote, small = true)
            }
            PAGE_DEVICE -> {
                label("Animations", if (animationsOn) "System animations on" else "Off: snappier, less work")
                label("Stay awake", if (stayAwake) "Never sleeps while charging" else "Sleeps as usual on charge")
                label("Tap to wake", "Double tap wakes the glasses")
                label("Show touches", "A dot where the touchpad is touched")
                label("VR bright", if (deviceNote.isEmpty()) "$vrBrightness" else deviceNote)
            }
            else -> {
                label("Speech tap", if (s.speechTap) "Say “tap” to tap where the cursor is" else "Off")
                label("Hand bones", if (s.bones) "What the camera catches of your hand" else "For tuning the pinch")
                label("Pocket", if (pocketOn) "Phone dark and deaf to touches" else "Phone's screen dark, deaf to touches")
                label("…by itself", "when pocketed, while connected")
                label("World", when (s.worldLock) { 0 -> "stays put"; 1 -> "comes round after 2 s still"; else -> "fixed to the glasses" })
                label("Steady", if (s.steady) "Tracking jitter smoothed out" else "Tracking as it comes")
                label("Apps", if (s.launcher) "Launcher & Explorer in the row; Line up tidies them" else "Explorer in the row; Line up tidies them")
                label("", pocketNote.ifEmpty { "“3D lock” · “3D unlock” · “auto lock 3D” · 3 two-finger taps lift pocket" }, small = true)
            }
        }
        // The bars.
        for ((dial, bar) in bars) {
            val value = when (dial) {
                DisplayButtons.SHARPNESS -> s.sharpness
                DisplayButtons.CLARITY -> s.clarity
                DisplayButtons.CONTRAST -> s.contrast
                DisplayButtons.BRIGHTNESS -> s.brightness
                DisplayButtons.SYS_BRIGHTNESS -> sysBrightness
                DisplayButtons.SYS_VOLUME -> sysVolume
                DisplayButtons.VR_BRIGHTNESS -> vrBrightness
                else -> s.textSize
            }
            val dim = off && dial <= DisplayButtons.BRIGHTNESS
            fill.color = 0xFF2A3A48.toInt()
            canvas.drawRoundRect(bar, 6f, 6f, fill)
            fill.color = if (dim) AiButtons.GREY else AiButtons.ACCENT
            val lit = RectF(bar.left, bar.top, bar.left + bar.width() * value / 10f, bar.bottom)
            if (value > 0) canvas.drawRoundRect(lit, 6f, 6f, fill)
            val rest = when (dial) { DisplayButtons.CONTRAST, DisplayButtons.BRIGHTNESS -> 5; DisplayButtons.TEXT_SIZE -> 4; else -> -1 }
            if (rest >= 0) {  // the resting point, marked
                val x = bar.left + bar.width() * rest / 10f
                fill.color = AiButtons.WHITE
                canvas.drawRect(x - 1.5f, bar.top - 4f, x + 1.5f, bar.bottom + 4f, fill)
            }
        }
        // The buttons.
        for ((id, r) in buttons) {
            val on = when (id) {
                DisplayButtons.ENHANCE -> s.enabled
                DisplayButtons.MONO -> s.mono
                DisplayButtons.DETAIL_NORMAL -> s.detail == 0
                DisplayButtons.DETAIL_HIGH -> s.detail == 1
                DisplayButtons.DETAIL_MAX -> s.detail == 2
                DisplayButtons.POCKET -> pocketOn
                DisplayButtons.POCKET_AUTO -> s.pocketAuto
                DisplayButtons.BONES -> s.bones
                DisplayButtons.SPEECH_TAP -> s.speechTap
                DisplayButtons.STEADY -> s.steady
                DisplayButtons.EXPLORER -> s.explorer
                DisplayButtons.LAUNCHER -> s.launcher
                DisplayButtons.HOME -> homeOn
                DisplayButtons.ANIMATIONS -> animationsOn
                DisplayButtons.STAY_AWAKE -> stayAwake
                DisplayButtons.TAP_WAKE -> tapWake
                DisplayButtons.TOUCHES -> showTouches
                DisplayButtons.WORLD_FREE -> s.worldLock == 0
                DisplayButtons.WORLD_FOLLOW -> s.worldLock == 1
                DisplayButtons.WORLD_RIGID -> s.worldLock == 2
                else -> false
            }
            val name = when {
                id == DisplayButtons.PAGE_BACK -> "◂"
                id == DisplayButtons.PAGE_NEXT -> "▸"
                id == DisplayButtons.ENHANCE -> if (s.enabled) "On" else "Off"
                id == DisplayButtons.MONO -> if (s.mono) "On" else "Off"
                id == DisplayButtons.POCKET -> if (pocketOn) "On" else "Off"
                id == DisplayButtons.POCKET_AUTO -> if (s.pocketAuto) "On" else "Off"
                id == DisplayButtons.BONES -> if (s.bones) "On" else "Off"
                id == DisplayButtons.SPEECH_TAP -> if (s.speechTap) "On" else "Off"
                id == DisplayButtons.STEADY -> if (s.steady) "On" else "Off"
                id == DisplayButtons.EXPLORER -> "Explorer"
                id == DisplayButtons.LAUNCHER -> "Apps"
                id == DisplayButtons.CALIBRATE -> "Line up"
                id == DisplayButtons.TIMEOUT -> "Change"
                id == DisplayButtons.HOME -> if (homeOn) "On" else "Off"
                id == DisplayButtons.LINK_WIFI -> "Wi-Fi…"
                id == DisplayButtons.LINK_BLUETOOTH -> "Bluetooth…"
                id == DisplayButtons.LINK_SETTINGS -> "All settings…"
                id == DisplayButtons.LINK_RAYNEO -> "RayNeo home"
                id == DisplayButtons.ANIMATIONS -> if (animationsOn) "On" else "Off"
                id == DisplayButtons.STAY_AWAKE -> if (stayAwake) "On" else "Off"
                id == DisplayButtons.TAP_WAKE -> if (tapWake) "On" else "Off"
                id == DisplayButtons.TOUCHES -> if (showTouches) "On" else "Off"
                id == DisplayButtons.LINK_DEVELOPER -> "Developer…"
                id == DisplayButtons.LINK_APPS -> "Apps…"
                id == DisplayButtons.LINK_BATTERY -> "Battery…"
                id == DisplayButtons.LINK_STORAGE -> "Storage…"
                id == DisplayButtons.DETAIL_NORMAL -> "Normal"
                id == DisplayButtons.DETAIL_HIGH -> "High"
                id == DisplayButtons.DETAIL_MAX -> "Max"
                id == DisplayButtons.WORLD_FREE -> "Free"
                id == DisplayButtons.WORLD_FOLLOW -> "Follow"
                id == DisplayButtons.WORLD_RIGID -> "Locked"
                id == DisplayButtons.RESET -> "Reset"
                id == DisplayButtons.CLOSE -> "Close"
                id == DisplayButtons.FONT_PREVIOUS -> "◀"
                id == DisplayButtons.FONT_NEXT -> "▶"
                DisplayButtons.isMinus(id) -> "−"
                else -> "+"
            }
            AiButtons.draw(canvas, r, name, hover == id, flash == id, on, fill, edge, text, if (name.length == 1) 28f else 18f)
        }
    }

    companion object {
        const val PAGE_PICTURE = 0
        const val PAGE_TEXT = 1
        const val PAGE_CONTROLS = 2
        const val PAGE_GLASSES = 3
        const val PAGE_DEVICE = 4
        val PAGES = listOf("Picture", "Text", "Controls", "Glasses", "Device")
        const val PAD = 16
        const val TITLE_H = 62
        const val ROW_H = 60
        const val ROWS = 8
        const val COL_W = 408
        const val PAGE_BTN = 56f
        const val BTN = 58f
        const val SWITCH_W = 110f
        const val LABEL_W = 150
    }
}

/** The little Display button, above the Phone button: opens and closes the panel. */
class DisplayCube(context: Context, private val sizePx: Int) : View(context) {
    var open = false
        set(value) { field = value; invalidate() }
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(sizePx, sizePx)

    override fun onDraw(canvas: Canvas) {
        r.set(3f, 3f, width - 3f, height - 3f)
        fill.color = when {
            flash -> AiButtons.WHITE
            open -> 0xFF1E6B45.toInt()
            hover -> 0xFF2E6A7A.toInt()
            else -> AiButtons.BACKGROUND
        }
        canvas.drawRoundRect(r, 12f, 12f, fill)
        edge.color = if (open) AiButtons.GREEN else if (hover) AiButtons.WHITE else AiButtons.ACCENT
        canvas.drawRoundRect(r, 12f, 12f, edge)
        val colour = if (flash) 0xFF101010.toInt() else if (open || hover) AiButtons.WHITE else AiButtons.ACCENT
        // Three slider lines with knobs: dials.
        val w = r.width()
        val cx = r.centerX()
        ink.color = colour
        val knobs = floatArrayOf(-0.1f, 0.13f, -0.02f)
        for (i in 0..2) {
            val yy = r.top + w * (0.2f + 0.14f * i)
            ink.style = Paint.Style.STROKE
            canvas.drawLine(cx - w * 0.22f, yy, cx + w * 0.22f, yy, ink)
            ink.style = Paint.Style.FILL
            canvas.drawCircle(cx + w * knobs[i], yy, 4f, ink)
        }
        text.color = colour
        Fonts.text(text, w * 0.19f, isBold = true, most = 1.2f)
        canvas.drawText("Display", cx, r.bottom - w * 0.1f, text)
    }
}
