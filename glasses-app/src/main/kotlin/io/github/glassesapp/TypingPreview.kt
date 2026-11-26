package io.github.glassesapp

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

/**
 * The strip just above the keyboard that shows what you are typing (the address, or the text box on the page),
 * with a caret, so a mistyped key is easy to spot without looking up at the page.
 */
class TypingPreview(context: Context) {
    val view = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f)
        setSingleLine(true)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(16, 10, 16, 10)
        background = GradientDrawable().apply {
            setColor(0x00000000)
            setStroke(2, 0xFF4DD0E1.toInt())
            cornerRadius = 10f
        }
        text = " "
    }

    /** Takes the Display panel's face and text size. */
    fun fonts() = Fonts.text(view, 30f)

    /** Shows [text] with a caret at [caret]; [hint] (dimmed) when there is nothing typed yet. */
    fun show(text: String, caret: Int = text.length, hint: String = "") {
        if (text.isEmpty()) {
            view.text = "▏" + hint.ifEmpty { "Type…" }
            view.setTextColor(0x99FFFFFF.toInt())
            return
        }
        val c = caret.coerceIn(0, text.length)
        val withCaret = text.substring(0, c) + "▏" + text.substring(c)
        // Keep the caret in view: a window of MAX_CHARS that ends a little after it.
        val end = minOf(withCaret.length, maxOf(c + 1 + AFTER_CARET, MAX_CHARS))
        val start = maxOf(0, end - MAX_CHARS)
        view.text = (if (start > 0) "…" else "") + withCaret.substring(start, end) + (if (end < withCaret.length) "…" else "")
        view.setTextColor(0xFFFFFFFF.toInt())
    }

    private companion object {
        const val MAX_CHARS = 34
        const val AFTER_CARET = 8
    }
}
