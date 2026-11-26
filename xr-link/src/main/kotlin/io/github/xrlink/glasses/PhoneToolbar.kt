package io.github.xrlink.glasses

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** The strip above the phone screen: Back, Home, Apps (recents) and the connection status. */
class PhoneToolbar(context: Context, onBack: () -> Unit, onHome: () -> Unit, onApps: () -> Unit, onMic: () -> Unit) {
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(6, 6, 6, 6)
    }
    private lateinit var mic: TextView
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
        }
        val lp = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = 8 } }
        view.addView(button("◀ Back", onBack), lp())
        view.addView(button("Home", onHome), lp())
        view.addView(button("Apps", onApps), lp())
        mic = button("Mic", onMic)
        view.addView(mic, lp())
        view.addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    fun showStatus(text: String) { status.text = text }

    /** The mic button: lit while the glasses listen for voice tapping. */
    fun showMic(on: Boolean) {
        mic.text = if (on) "Mic ●" else "Mic off"
        mic.setTextColor(if (on) 0xFF69F0AE.toInt() else 0xFF9E9E9E.toInt())
    }
}
