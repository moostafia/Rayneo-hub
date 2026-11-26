package io.github.alexskuznetsov.xrspatial.samplebrowser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.max

/**
 * The strip above the page: back, forward, reload, the address (tap it to type a new one) and text size.
 * Built in code; clicks arrive through SpatialPanel.performClickAt.
 */
class BrowserToolbar(context: Context, private val widthPx: Int, actions: Actions) {
    interface Actions {
        fun back()
        fun forward()
        fun reload()
        fun editAddress()
        fun smallerText()
        fun biggerText()
        fun toggleHand()
    }

    val view: LinearLayout
    private val row: LinearLayout
    private val address: TextView
    private lateinit var hand: TextView
    private val progress: View

    init {
        val ctx = context
        row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun button(label: String, onClick: () -> Unit) = TextView(ctx).apply {
            text = label
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            gravity = Gravity.CENTER
            minWidth = 46
            setPadding(8, 6, 8, 6)
            background = frame(BUTTON_EDGE, 7f)
            isClickable = true
            setOnClickListener { onClick() }
        }
        fun add(v: View, weight: Float = 0f) {
            val lp = LinearLayout.LayoutParams(if (weight > 0f) 0 else LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, weight)
            lp.marginEnd = 6
            row.addView(v, lp)
        }
        add(button("◀") { actions.back() })
        add(button("▶") { actions.forward() })
        add(button("↻") { actions.reload() })
        address = TextView(ctx).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(10, 7, 10, 7)
            background = frame(ADDRESS_EDGE, 7f)
            isClickable = true
            setOnClickListener { actions.editAddress() }
        }
        add(address, 1f)
        add(button("A−") { actions.smallerText() })
        add(button("A+") { actions.biggerText() })
        hand = button("Hand") { actions.toggleHand() }
        add(hand)

        progress = View(ctx).apply { setBackgroundColor(ACCENT) }
        val track = FrameLayout(ctx).apply {
            addView(progress, FrameLayout.LayoutParams(0, 3))
        }
        view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(6, 6, 6, 4)
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(track, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 3).apply { topMargin = 4 })
        }
    }

    /** The Hand button: green while pinch-to-tap is on, brighter while a hand is in view. */
    fun showHand(on: Boolean, seen: Boolean) {
        hand.text = if (seen) "Hand ●" else "Hand"
        hand.setTextColor(if (!on) 0xFF9E9E9E.toInt() else if (seen) 0xFF69F0AE.toInt() else ACCENT)
    }

    /** Shows [url], or while typing a new address [draft] with a caret. */
    fun showAddress(url: String, draft: String? = null) {
        if (draft != null) {
            address.text = "$draft▏"
            address.setTextColor(ACCENT)
            address.background = frame(0xFFFFFFFF.toInt(), 7f)
            address.ellipsize = TextUtils.TruncateAt.START  // keep the end, where you type, in view
        } else {
            address.text = url.removePrefix("https://").removePrefix("http://").removeSuffix("/")
            address.setTextColor(0xFFFFFFFF.toInt())
            address.background = frame(ADDRESS_EDGE, 7f)
            address.ellipsize = TextUtils.TruncateAt.END
        }
    }

    /** 0..100; the thin line under the toolbar. Hidden when loading is done. */
    fun showProgress(percent: Int) {
        val lp = progress.layoutParams
        lp.width = if (percent in 1..99) widthPx * percent / 100 else 0
        progress.layoutParams = lp
    }

    /**
     * How close ([x], [y]) (toolbar pixels) is to a button: 2 on one, 1 within [near] pixels, 0 otherwise.
     * For the cursor's brightness.
     */
    fun proximity(x: Float, y: Float, near: Float): Int {
        var best = Float.MAX_VALUE
        val ox = row.left  // the row's position inside the toolbar already includes the padding
        val oy = row.top
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            if (!c.isClickable) continue
            val left = (ox + c.left).toFloat(); val top = (oy + c.top).toFloat()
            val dx = max(max(left - x, 0f), x - (left + c.width))
            val dy = max(max(top - y, 0f), y - (top + c.height))
            best = minOf(best, hypot(dx, dy))
        }
        return when { best <= 0f -> 2; best <= near -> 1; else -> 0 }
    }

    private companion object {
        const val ACCENT = 0xFF4DD0E1.toInt()
        const val BUTTON_EDGE = 0xFFFFD54F.toInt()
        const val ADDRESS_EDGE = 0x904DD0E1.toInt()

        fun frame(color: Int, radius: Float) = GradientDrawable().apply {
            setColor(0x00000000)
            setStroke(2, color)
            cornerRadius = radius
        }
    }
}

/**
 * The small keyboard button at the lower left of the page: tap it to bring the keyboard up, tap again to put it
 * away. Lit while the keyboard is open.
 */
class KeyboardButtonView(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    var open = false

    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val box = RectF()

    init { isClickable = true }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    override fun onDraw(canvas: Canvas) {
        val accent = 0xFF4DD0E1.toInt()
        box.set(2f, 2f, width - 2f, height - 2f)
        if (open) { fill.color = 0x704DD0E1; canvas.drawRoundRect(box, 8f, 8f, fill) }
        edge.color = if (open) 0xFFFFFFFF.toInt() else accent
        canvas.drawRoundRect(box, 8f, 8f, edge)
        // A tiny keyboard: two rows of keys and a space bar.
        fill.color = if (open) 0xFFFFFFFF.toInt() else accent
        val cols = 5
        val kw = (width - 20f) / cols
        val kh = (height - 20f) / 3.6f
        for (row in 0..1) for (col in 0 until cols) {
            val l = 10f + col * kw
            val t = 9f + row * (kh * 1.25f)
            canvas.drawRoundRect(l + 1.5f, t, l + kw - 1.5f, t + kh, 2f, 2f, fill)
        }
        val t = 9f + 2 * kh * 1.25f
        canvas.drawRoundRect(10f + kw, t, 10f + kw * 4, t + kh, 2f, 2f, fill)
    }
}
