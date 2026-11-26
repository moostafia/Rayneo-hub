package io.github.glassesapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import io.github.alexskuznetsov.xrspatial.scene.Placement
import io.github.alexskuznetsov.xrspatial.scene.PlacedAtGaze
import io.github.alexskuznetsov.xrspatial.scene.SpatialPanel

/*
 * A Eye's panels: the A Eye button with the words to say beside it, the camera panel with its four buttons, the
 * answer card with OK, and the small caption that rides under the cursor.
 *
 * Every button here is pressed the same three ways: look at it and tap the temple, look at it and pinch, or look
 * at it and say its name. So each view only says which button is at a point ([AiButtons]); the activity presses it.
 */
object AiButtons {
    const val NONE = -1
    const val A_EYE = 0
    const val LOCK = 1
    const val INFO = 2
    const val PRICES = 3
    const val RANDOM = 4
    const val OK = 5
    const val MORE = 6
    const val AGAIN = 7
    /** The question that is out, stopped (the button that asked it reads "Stop" meanwhile). */
    const val STOP = 8
    /** The phone's own button: its screen, opened or folded up. */
    const val PHONE = 9
    const val FACTS = 10

    const val BACKGROUND = 0xFF14202A.toInt()
    const val ACCENT = 0xFF4DD0E1.toInt()
    const val YELLOW = 0xFFFFD54F.toInt()
    const val GREEN = 0xFF69F0AE.toInt()
    const val GREY = 0xFFB0BEC5.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()

    /** Draws a button the way all of A Eye's look: lit under the cursor, white for a moment when pressed, green when on. */
    fun draw(canvas: Canvas, r: RectF, label: String, hover: Boolean, flash: Boolean, on: Boolean, fill: Paint, edge: Paint, text: Paint, textSize: Float) {
        fill.color = when {
            flash -> WHITE
            on -> 0xFF1E6B45.toInt()
            hover -> 0xFF2E6A7A.toInt()
            else -> 0xFF1B2B38.toInt()
        }
        canvas.drawRoundRect(r, 10f, 10f, fill)
        edge.color = if (on) GREEN else if (hover) WHITE else YELLOW
        canvas.drawRoundRect(r, 10f, 10f, edge)
        text.color = if (flash) 0xFF101010.toInt() else if (on || hover) WHITE else ACCENT
        Fonts.text(text, textSize, isBold = true, most = 1.3f)  // the buttons have no room for more
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(label, r.centerX(), r.centerY() + text.textSize * 0.35f, text)
    }

    /** Whether ([x], [y]) is on [r], or within [snap] pixels of it. */
    fun on(r: RectF, x: Float, y: Float, snap: Float) = x >= r.left - snap && x <= r.right + snap && y >= r.top - snap && y <= r.bottom + snap
}

/** A panel that appears in front of wherever the wearer is looking when it is shown, and then stays there. */
class GazePanel(view: View, widthMeters: Float, placement: Placement, pixelsPerMeter: Float) :
    SpatialPanel(view, widthMeters, placement, pixelsPerMeter), PlacedAtGaze

/**
 * The strip at the top right of the phone's picture: the A Eye button (a square, on the left) and, beside it, the
 * words to say.
 */
class AiHeader(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    /** A Eye is switched on (the strip is only in the scene then). */
    var on = false
        set(value) { field = value; invalidate() }
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    /** The strip has no button of its own any more: the A Eye icon above it is the switch. */
    fun buttonAt(x: Float, y: Float, snap: Float = 4f) = AiButtons.NONE

    override fun onDraw(canvas: Canvas) {
        if (!on) return
        fill.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(2f, 2f, width - 2f, height - 2f, 12f, 12f, fill)
        edge.color = AiButtons.ACCENT
        canvas.drawRoundRect(2f, 2f, width - 2f, height - 2f, 12f, 12f, edge)
        // The words to say.
        val lines = listOf(
            "Say:  “lock” · “take a picture” · “this one”",
            "then  “product info” · “prices” · “facts” · “random info”",
            "“stop” · “again” (retry, or another fact)",
            "Close a card: look at OK, say “OK”",
        )
        Fonts.text(text, 15.5f, most = 1.25f)  // four lines in a short strip: capped
        text.textAlign = Paint.Align.LEFT
        text.color = AiButtons.WHITE
        val step = text.textSize * 1.42f
        var y = 21f * text.textSize / 15.5f
        for (line in lines) { canvas.drawText(line, 14f, y, text); y += step }
    }
}

/**
 * The camera panel under the A Eye button: what the camera sees around the cursor (the brackets mark the very
 * middle, which is what gets read closely), the name the phone gives it, the locked picture, and the four buttons.
 */
class AiPanel(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    /** The camera's live picture. */
    var picture: Bitmap? = null
        set(value) { field = value; invalidate() }
    /** The picture that is locked (questions are about this one), or null. */
    var lockedPicture: Bitmap? = null
        set(value) { field = value; invalidate() }
    /** Until this time (uptime) the locked picture fills the panel: "it took the picture". */
    var lockedFlashUntil = 0L
        set(value) { field = value; invalidate() }
    /** What the phone makes of the live picture ("" when unsure), and how sure. */
    var label = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    var sure = 0f
        set(value) { field = value; invalidate() }
    /** What the locked picture was named when it was taken. */
    var lockedName = ""
        set(value) { field = value; invalidate() }
    /** Shown where the picture goes while there is none ("Starting the camera…"). */
    var note = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Random information mode is on. */
    var randomOn = false
        set(value) { field = value; invalidate() }
    /** The button under the cursor ([AiButtons]), lit. */
    var hover = AiButtons.NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    /** The button just pressed, flashed. */
    var flash = AiButtons.NONE
        set(value) { field = value; invalidate() }
    /** The button whose question is out ([AiButtons.INFO] or [AiButtons.PRICES]): it reads "Stop" until the answer. */
    var askingButton = AiButtons.NONE
        set(value) { if (field != value) { field = value; invalidate() } }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AiButtons.BACKGROUND }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val r = RectF()
    private val shown = RectF()
    private val pictureH = widthPx * 3 / 4
    private val buttons: List<Pair<Int, RectF>>

    init {
        val gap = 10f
        val w = (widthPx - 3 * gap) / 2
        val top = pictureH + 46f
        fun at(col: Int, row: Int) = RectF(gap + col * (w + gap), top + row * (BUTTON_H + gap), gap + col * (w + gap) + w, top + row * (BUTTON_H + gap) + BUTTON_H)
        // Stop and Again have buttons of their own as well (they can always be said): Again after a random fact is
        // the shuffle, another fact about the same thing.
        buttons = listOf(AiButtons.LOCK to at(0, 0), AiButtons.INFO to at(1, 0), AiButtons.PRICES to at(0, 1), AiButtons.FACTS to at(1, 1),
            AiButtons.RANDOM to RectF(gap, top + 2 * (BUTTON_H + gap), widthPx - gap, top + 2 * (BUTTON_H + gap) + BUTTON_H),  // the whole row: it is a mode
            AiButtons.STOP to at(0, 3), AiButtons.AGAIN to at(1, 3))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    /** The button at ([x], [y]) (or within [snap] pixels of it), or [AiButtons.NONE]; the asking one is [AiButtons.STOP]. */
    fun buttonAt(x: Float, y: Float, snap: Float = 3f): Int {
        val b = buttons.firstOrNull { AiButtons.on(it.second, x, y, snap) }?.first ?: AiButtons.NONE
        return if (b != AiButtons.NONE && b == askingButton) AiButtons.STOP else b
    }

    // Fits [b] into [area], whole and in proportion; [shown] is where it ended up.
    private fun drawFitted(canvas: Canvas, b: Bitmap, area: RectF) {
        val scale = minOf(area.width() / b.width, area.height() / b.height)
        val w = b.width * scale
        val h = b.height * scale
        shown.set(area.centerX() - w / 2, area.centerY() - h / 2, area.centerX() + w / 2, area.centerY() + h / 2)
        canvas.drawBitmap(b, null, shown, image)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        r.set(2f, 2f, w - 2f, height - 2f)
        canvas.drawRoundRect(r, 14f, 14f, bg)
        edge.color = AiButtons.ACCENT
        canvas.drawRoundRect(r, 14f, 14f, edge)

        val area = RectF(8f, 8f, w - 8f, pictureH.toFloat())
        val locked = lockedPicture
        val flashing = locked != null && SystemClock.uptimeMillis() < lockedFlashUntil
        val live = picture
        text.typeface = Fonts.bold()
        if (flashing && locked != null) {
            drawFitted(canvas, locked, area)
            line.color = AiButtons.GREEN
            line.strokeWidth = 6f
            canvas.drawRect(shown, line)
            tag(canvas, "LOCKED", shown.left + 8f, shown.top + 8f, AiButtons.GREEN)
        } else if (live != null) {
            drawFitted(canvas, live, area)
            // The very middle: what is read closely when the picture is locked. And the cursor's own spot.
            val share = PinchTracker.EYE_CLOSE / PinchTracker.EYE_WIDE
            val bw = shown.width() * share / 2
            val bh = shown.height() * share / 2
            val cx = shown.centerX()
            val cy = shown.centerY()
            val arm = minOf(bw, bh) * 0.35f
            line.color = AiButtons.YELLOW
            line.strokeWidth = 3f
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                val x = cx + sx * bw
                val y = cy + sy * bh
                canvas.drawLine(x, y, x - sx * arm, y, line)
                canvas.drawLine(x, y, x, y - sy * arm, line)
            }
            fill.color = AiButtons.WHITE
            canvas.drawCircle(cx, cy, 3.5f, fill)
            if (locked != null) {
                // The locked picture, small, in the corner.
                val tw = shown.width() * 0.27f
                val th = tw * locked.height / locked.width
                val corner = RectF(shown.right - tw - 6f, shown.top + 6f, shown.right - 6f, shown.top + 6f + th)
                canvas.drawBitmap(locked, null, corner, image)
                line.color = AiButtons.GREEN
                canvas.drawRect(corner, line)
                tag(canvas, "locked", corner.left, corner.bottom + 3f, AiButtons.GREEN)
            }
        } else {
            Fonts.text(text, 20f, isBold = true)
            text.textAlign = Paint.Align.CENTER
            text.color = AiButtons.GREY
            canvas.drawText(note.ifEmpty { "Waiting for the camera…" }, w / 2, area.centerY(), text)
        }

        // What the phone makes of it.
        Fonts.text(text, 23f, isBold = true, most = 1.3f)
        text.textAlign = Paint.Align.LEFT
        val name = when {
            label.isNotEmpty() -> "$label  ${(sure * 100).toInt()}%"
            live == null -> ""
            else -> "…"
        }
        text.color = if (label.isNotEmpty()) AiButtons.WHITE else AiButtons.GREY
        canvas.drawText(ellipsized(name, w - 24f), 12f, pictureH + 30f, text)

        for ((id, rect) in buttons) {
            val asking = id == askingButton
            val label = when {
                asking -> "Stop ✕"
                id == AiButtons.LOCK -> "Lock"
                id == AiButtons.INFO -> "Product info"
                id == AiButtons.PRICES -> "Prices"
                id == AiButtons.STOP -> "Stop"
                id == AiButtons.AGAIN -> "Again"
                id == AiButtons.FACTS -> "Facts"
                else -> if (randomOn) "Random info ●" else "Random info"
            }
            val shown = if (asking) AiButtons.STOP else id
            AiButtons.draw(canvas, rect, label, hover == shown, flash == shown, id == AiButtons.RANDOM && randomOn, fill, edge, text, 21f)
            if (asking && flash != shown) { edge.color = AiButtons.YELLOW; canvas.drawRoundRect(rect, 10f, 10f, edge) }
        }
        edge.strokeWidth = 3f
    }

    // A small filled label with dark writing, its top-left corner at ([x], [y]).
    private fun tag(canvas: Canvas, word: String, x: Float, y: Float, colour: Int) {
        Fonts.text(text, 15f, isBold = true, most = 1.3f)
        text.textAlign = Paint.Align.LEFT
        val w = text.measureText(word) + 12f
        fill.color = colour
        canvas.drawRoundRect(x, y, x + w, y + 21f, 5f, 5f, fill)
        text.color = 0xFF101010.toInt()
        canvas.drawText(word, x + 6f, y + 16f, text)
    }

    private fun ellipsized(s: String, width: Float): String {
        if (text.measureText(s) <= width) return s
        var end = s.length
        while (end > 1 && text.measureText(s, 0, end) + text.measureText("…") > width) end--
        return s.substring(0, end) + "…"
    }

    private companion object { const val BUTTON_H = 56f }
}

/**
 * An answer: a title, the text (it scrolls: slide along the temple while looking at the card, or press More), and
 * OK to close it.
 */
class AiCard(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    var hover = AiButtons.NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = AiButtons.NONE
        set(value) { field = value; invalidate() }

    private var title = ""
    private var layout: StaticLayout? = null
    private var answer = ""
    private var fontsSeen = -1

    private fun relayout() {
        fontsSeen = Fonts.generation
        Fonts.text(body, 20f)
        layout = StaticLayout.Builder.obtain(answer, 0, answer.length, body, (widthPx - 2 * PAD).toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(5f, 1f)
            .build()
    }
    private var scroll = 0f

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AiButtons.BACKGROUND }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = AiButtons.WHITE; textSize = 20f }
    private val r = RectF()
    private val top = 62f
    private val bottom = heightPx - 92f
    private val ok = RectF(widthPx - PAD - 180f, heightPx - 78f, widthPx - PAD, heightPx - 16f)
    private val more = RectF(PAD, heightPx - 78f, PAD + 150f, heightPx - 16f)
    private val again = RectF(widthPx / 2f - 75f, heightPx - 78f, widthPx / 2f + 75f, heightPx - 16f)
    /** Whether the answer can be asked for again (not for a notice such as "nothing locked yet"). */
    var canAskAgain = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    /** Shows a new answer, from its top. */
    fun show(title: String, text: String) {
        this.title = title
        answer = text
        relayout()
        scroll = 0f
        invalidate()
    }

    // How far the text can scroll.
    private val reach: Float get() = ((layout?.height ?: 0) - (bottom - top)).coerceAtLeast(0f)

    /** OK or More at ([x], [y]) (or within [snap] pixels), or [AiButtons.NONE]. More is only there for text that doesn't fit. */
    fun buttonAt(x: Float, y: Float, snap: Float = 4f): Int = when {
        AiButtons.on(ok, x, y, snap) -> AiButtons.OK
        reach > 0f && AiButtons.on(more, x, y, snap) -> AiButtons.MORE
        canAskAgain && AiButtons.on(again, x, y, snap) -> AiButtons.AGAIN
        else -> AiButtons.NONE
    }

    /** Scrolls the text by [pixels] (+ = further down it). */
    fun scrollBy(pixels: Float) {
        val to = (scroll + pixels).coerceIn(0f, reach)
        if (to != scroll) { scroll = to; invalidate() }
    }

    /** The next screenful; from the end, back to the top. */
    fun page() {
        scroll = if (scroll >= reach - 1f) 0f else (scroll + (bottom - top) * 0.8f).coerceAtMost(reach)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        r.set(2f, 2f, w - 2f, height - 2f)
        canvas.drawRoundRect(r, 18f, 18f, bg)
        edge.color = AiButtons.YELLOW
        edge.strokeWidth = 3f
        canvas.drawRoundRect(r, 18f, 18f, edge)

        if (fontsSeen != Fonts.generation) relayout()  // the Display panel changed the face or size
        Fonts.text(text, 27f, isBold = true, most = 1.3f)
        text.textAlign = Paint.Align.LEFT
        text.color = AiButtons.YELLOW
        canvas.drawText(title, PAD, 42f, text)

        val l = layout
        if (l != null) {
            canvas.save()
            canvas.clipRect(PAD, top, w - PAD, bottom)
            canvas.translate(PAD, top - scroll)
            l.draw(canvas)
            canvas.restore()
            if (reach > 0f) {
                // Where in the text the card is: a thin bar down the right side.
                val track = bottom - top
                val size = track * track / l.height
                val at = top + (track - size) * (scroll / reach)
                fill.color = 0xFF37474F.toInt()
                canvas.drawRoundRect(w - 12f, top, w - 7f, bottom, 2.5f, 2.5f, fill)
                fill.color = AiButtons.ACCENT
                canvas.drawRoundRect(w - 12f, at, w - 7f, at + size, 2.5f, 2.5f, fill)
            }
        }
        if (reach > 0f) AiButtons.draw(canvas, more, if (scroll >= reach - 1f) "More ▲" else "More ▼", hover == AiButtons.MORE, flash == AiButtons.MORE, false, fill, edge, text, 24f)
        if (canAskAgain) AiButtons.draw(canvas, again, "Again", hover == AiButtons.AGAIN, flash == AiButtons.AGAIN, false, fill, edge, text, 24f)
        AiButtons.draw(canvas, ok, "OK", hover == AiButtons.OK, flash == AiButtons.OK, false, fill, edge, text, 28f)
    }

    private companion object { const val PAD = 22f }
}

/**
 * The few words that ride just under the cursor while A Eye is on: the name of what you are looking at, how a
 * question is getting on, or a random fact. Nothing is drawn when there is nothing to say.
 */
class AiCaption(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    private var head = ""
    private var headColour = AiButtons.WHITE
    private var body = ""
    private var bodyLayout: StaticLayout? = null

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE614202A.toInt() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER; textSize = 21f }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = AiButtons.WHITE; textSize = 17f }
    private val r = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    /** Sets the bold first line and the smaller text under it; true when that changed what is shown. */
    fun show(head: String, colour: Int, body: String): Boolean {
        if (head == this.head && colour == headColour && body == this.body) return false
        this.head = head
        headColour = colour
        if (body != this.body) { this.body = body; relayout() }
        invalidate()
        return true
    }

    private var fontsSeen = -1

    private fun relayout() {
        fontsSeen = Fonts.generation
        Fonts.text(small, 17f, most = 1.3f)
        bodyLayout = if (body.isEmpty()) null else StaticLayout.Builder.obtain(body, 0, body.length, small, widthPx - 24)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(7)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    }

    val isEmpty: Boolean get() = head.isEmpty() && body.isEmpty()

    override fun onDraw(canvas: Canvas) {
        if (isEmpty) return
        if (fontsSeen != Fonts.generation) relayout()
        Fonts.text(text, 21f, isBold = true, most = 1.3f)
        val w = width.toFloat()
        val l = bodyLayout
        var shown = head
        if (text.measureText(shown) > w - 24f) {
            var end = shown.length
            while (end > 1 && text.measureText(shown, 0, end) > w - 40f) end--
            shown = shown.substring(0, end) + "…"
        }
        val headH = if (head.isEmpty()) 0f else 30f
        val boxW = maxOf(if (head.isEmpty()) 0f else text.measureText(shown) + 28f, if (l != null) w else 0f)
        val boxH = headH + (l?.height ?: 0) + 10f
        r.set(w / 2 - boxW / 2, 0f, w / 2 + boxW / 2, boxH.coerceAtMost(height.toFloat()))
        canvas.drawRoundRect(r, 12f, 12f, bg)
        if (head.isNotEmpty()) {
            text.color = headColour
            canvas.drawText(shown, w / 2, 23f, text)
        }
        if (l != null) {
            canvas.save()
            canvas.translate(12f, headH + 2f)
            l.draw(canvas)
            canvas.restore()
        }
    }
}

/**
 * The phone's own little button, beside its Move button: tap it (or pinch, or say "phone" while looking at it)
 * and the phone's screen, toolbar and keyboard fold up into it; again, and they open back out. Folded up, the
 * phone sends no pictures, but mirroring carries on, so the picture is back the moment it is opened.
 */
class PhoneCube(context: Context, private val sizePx: Int) : View(context) {
    /** The screen is open. */
    var open = true
        set(value) { field = value; invalidate() }
    /** The phone is connected (the dot in the corner). */
    var connected = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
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
        // A phone: a tall rounded rectangle with a home dot.
        val w = r.width()
        val pw = w * 0.30f
        val ph = w * 0.46f
        val cx = r.centerX()
        val top = r.top + w * 0.12f
        ink.color = colour
        ink.style = Paint.Style.STROKE
        canvas.drawRoundRect(cx - pw / 2, top, cx + pw / 2, top + ph, 6f, 6f, ink)
        ink.style = Paint.Style.FILL
        canvas.drawCircle(cx, top + ph - w * 0.07f, 2.5f, ink)
        text.color = colour
        Fonts.text(text, w * 0.19f, isBold = true, most = 1.2f)
        canvas.drawText(if (open) "Phone" else "Phone ▸", cx, r.bottom - w * 0.1f, text)
        // Connected: a green dot in the corner; not: a grey one.
        fill.color = if (connected) AiButtons.GREEN else AiButtons.GREY
        canvas.drawCircle(r.right - 11f, r.top + 11f, 4.5f, fill)
    }
}
