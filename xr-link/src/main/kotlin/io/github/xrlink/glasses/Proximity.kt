package io.github.xrlink.glasses

import android.view.View
import android.view.ViewGroup
import kotlin.math.hypot
import kotlin.math.max

/**
 * For the cursor's brightness on a panel built from ordinary views: 2 when ([x], [y]) is on a clickable view
 * inside [root], 1 within [near] pixels of one, 0 otherwise.
 */
fun clickProximity(root: View, x: Float, y: Float, near: Float): Int {
    var best = Float.MAX_VALUE
    fun walk(v: View, left: Float, top: Float) {
        if (v.visibility != View.VISIBLE) return
        if (v.isClickable && v.isEnabled) {
            val dx = max(max(left - x, 0f), x - (left + v.width))
            val dy = max(max(top - y, 0f), y - (top + v.height))
            best = minOf(best, hypot(dx, dy))
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            walk(c, left + c.left - v.scrollX, top + c.top - v.scrollY)
        }
    }
    walk(root, 0f, 0f)
    return when { best <= 0f -> 2; best <= near -> 1; else -> 0 }
}
