package io.github.glassesapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View

/**
 * The hand's bones (the Display panel's switch): what the camera sees, with the hand tracker's 21 points joined
 * up the way the fingers are, the fingertip gap against the pinch thresholds, and PINCHED when a pinch is on. For
 * seeing what the camera catches while a gesture is tried, and tuning the pinch.
 *
 * Head-locked in the middle of the view, so it is there wherever you look.
 */
class HandView(context: Context, private val widthPx: Int) : View(context) {
    private var picture: Bitmap? = null
    private var points: FloatArray? = null
    private var gap = -1f
    private var pinched = false
    private var turn = 0
    private var shownAt = 0L
    /** When the camera isn't running: why (shown instead of a picture). */
    var note = ""
        set(value) { if (field != value) { field = value; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val bone = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; strokeCap = Paint.Cap.ROUND }
    private val joint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val area = RectF()
    private val matrix = Matrix()
    private val heightPx = widthPx * 4 / 3 + TEXT_H  // a camera picture is 4:3, and may be turned on its side

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    fun show(picture: Bitmap, points: FloatArray?, gap: Float, pinched: Boolean, turn: Int) {
        this.picture = picture
        this.points = points
        this.gap = gap
        this.pinched = pinched
        this.turn = turn
        shownAt = SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        fill.color = 0xCC101418.toInt()
        canvas.drawRoundRect(2f, 2f, w - 2f, h - 2f, 14f, 14f, fill)
        edge.color = if (pinched) AiButtons.GREEN else AiButtons.ACCENT
        canvas.drawRoundRect(2f, 2f, w - 2f, h - 2f, 14f, 14f, edge)

        val p = picture
        val fresh = p != null && SystemClock.uptimeMillis() - shownAt < 1500
        val box = RectF(8f, 8f, w - 8f, h - TEXT_H)
        if (p == null || !fresh) {
            Fonts.text(text, 16f, most = 1.3f)
            text.color = AiButtons.GREY
            val why = note.ifEmpty { if (p == null) "Waiting for the camera…" else "No picture for a moment" }
            canvas.drawText(why, w / 2, box.centerY(), text)
        } else {
            // The picture, turned the right way up, fitted in the box; the points turned with it.
            val sideways = turn % 180 != 0
            val pw = if (sideways) p.height.toFloat() else p.width.toFloat()
            val ph = if (sideways) p.width.toFloat() else p.height.toFloat()
            val scale = minOf(box.width() / pw, box.height() / ph)
            area.set(box.centerX() - pw * scale / 2, box.centerY() - ph * scale / 2, box.centerX() + pw * scale / 2, box.centerY() + ph * scale / 2)
            matrix.reset()
            matrix.postTranslate(-p.width / 2f, -p.height / 2f)
            matrix.postRotate(turn.toFloat())
            matrix.postScale(scale, scale)
            matrix.postTranslate(area.centerX(), area.centerY())
            canvas.drawBitmap(p, matrix, image)
            val pts = points
            if (pts != null) {
                // The points are 0..1 across and down the picture as the tracker saw it: through the same turn.
                val xy = FloatArray(42)
                for (i in 0 until 21) { xy[2 * i] = pts[2 * i] * p.width; xy[2 * i + 1] = pts[2 * i + 1] * p.height }
                matrix.mapPoints(xy)
                bone.color = if (pinched) AiButtons.GREEN else AiButtons.YELLOW
                for (k in BONES.indices step 2) {
                    val a = BONES[k]; val b = BONES[k + 1]
                    canvas.drawLine(xy[2 * a], xy[2 * a + 1], xy[2 * b], xy[2 * b + 1], bone)
                }
                for (i in 0 until 21) {
                    joint.color = when (i) { 4, 8 -> AiButtons.WHITE; 0 -> AiButtons.ACCENT; else -> bone.color }
                    canvas.drawCircle(xy[2 * i], xy[2 * i + 1], if (i == 4 || i == 8) 6f else 4f, joint)
                }
                // The pinch itself: thumb tip to index tip.
                bone.color = if (pinched) AiButtons.GREEN else AiButtons.WHITE
                canvas.drawLine(xy[8], xy[9], xy[16], xy[17], bone)
            }
        }
        // The readings.
        Fonts.text(text, 17f, isBold = true, most = 1.3f)
        text.color = if (pinched) AiButtons.GREEN else AiButtons.WHITE
        val state = when {
            !fresh || p == null -> "Hand bones"
            points == null -> "No hand in view"
            pinched -> "PINCHED"
            else -> "Hand · gap ${"%.2f".format(gap)}"
        }
        canvas.drawText(state, w / 2, h - TEXT_H + 26f, text)
        Fonts.text(text, 13f, most = 1.3f)
        text.color = AiButtons.GREY
        canvas.drawText("pinch < ${PinchTracker.PINCH_CLOSE} · open > ${PinchTracker.PINCH_OPEN}", w / 2, h - TEXT_H + 48f, text)
    }

    companion object {
        const val TEXT_H = 60
        /** The tracker's 21 points joined as the hand is: wrist, thumb, index, middle, ring, little. */
        private val BONES = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4,
            0, 5, 5, 6, 6, 7, 7, 8,
            5, 9, 9, 10, 10, 11, 11, 12,
            9, 13, 13, 14, 14, 15, 15, 16,
            13, 17, 17, 18, 18, 19, 19, 20,
            0, 17)
    }
}
