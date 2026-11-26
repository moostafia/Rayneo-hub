package io.github.glassesapp

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** The strip above the phone screen: Back, Home, Apps (recents), Mic, Hand, 3DoF/6DoF and the connection status. */
class PhoneToolbar(context: Context, onBack: () -> Unit, onHome: () -> Unit, onApps: () -> Unit, onMic: () -> Unit,
                   onHand: () -> Unit, onDof: () -> Unit) {
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(6, 6, 6, 6)
    }
    private lateinit var mic: TextView
    private lateinit var hand: TextView
    private lateinit var dof: TextView
    private val buttons = ArrayList<TextView>()
    private val status = TextView(context).apply {
        setTextColor(0xFFFFFFFF.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f)
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        setPadding(12, 0, 6, 0)
    }

    init {
        fun button(label: String, action: () -> Unit) = TextView(context).apply {
            text = label
            setTextColor(0xFF4DD0E1.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            gravity = Gravity.CENTER
            setPadding(14, 6, 14, 6)
            background = GradientDrawable().apply { setColor(0); setStroke(2, 0xFFFFD54F.toInt()); cornerRadius = 7f }
            isClickable = true
            setOnClickListener { action() }
            buttons += this
        }
        val lp = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = 8 } }
        view.addView(button("◀ Back", onBack), lp())
        view.addView(button("Home", onHome), lp())
        view.addView(button("Apps", onApps), lp())
        mic = button("Mic", onMic)
        view.addView(mic, lp())
        hand = button("Hand", onHand)
        view.addView(hand, lp())
        dof = button("3DoF", onDof)
        view.addView(dof, lp())
        view.addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    fun showStatus(text: String) { status.text = text }

    /** Takes the Display panel's face and text size (the strip is one line: the growth is capped). */
    fun fonts() {
        Fonts.text(status, 20f)
        for (b in buttons) { b.typeface = Fonts.bold(); b.setTextSize(TypedValue.COMPLEX_UNIT_PX, Fonts.size(22f, 1.25f)) }
    }

    /** The mic button: lit while the glasses listen for voice tapping. */
    fun showMic(on: Boolean) {
        mic.text = if (on) "Mic ●" else "Mic off"
        mic.setTextColor(if (on) 0xFF69F0AE.toInt() else 0xFF9E9E9E.toInt())
    }

    /**
     * The 3DoF / 6DoF button: three degrees (the view turns with the head only) or six (it stays in the room as you
     * move about). Six is grey while the glasses report no position to go by.
     */
    fun showDof(six: Boolean, positionTracked: Boolean) {
        dof.text = if (six) "6DoF" else "3DoF"
        dof.setTextColor(if (!six) 0xFF4DD0E1.toInt() else if (positionTracked) 0xFF69F0AE.toInt() else 0xFF9E9E9E.toInt())
    }

    /** The Hand button: pinch to tap on (green when a hand is in view) or off. */
    fun showHand(on: Boolean, seen: Boolean) {
        hand.text = if (!on) "Hand off" else if (seen) "Hand ●" else "Hand"
        hand.setTextColor(if (!on) 0xFF9E9E9E.toInt() else if (seen) 0xFF69F0AE.toInt() else 0xFF4DD0E1.toInt())
    }
}
