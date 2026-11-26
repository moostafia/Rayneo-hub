package io.github.glassesapp

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import android.widget.TextView
import android.util.TypedValue

/**
 * The typeface and text size of everything the glasses draw (not the phone's picture: that is the phone's own).
 * The Display panel chooses them; every view asks here each time it draws, so a change shows at the next redraw.
 *
 * The faces are five with a name for being easy to read small, bundled in the app's assets (all under the SIL
 * Open Font License, see assets/fonts/LICENSES.txt), and the glasses' own (Roboto).
 */
object Fonts {
    class Face(val name: String, val note: String, val regularFile: String?, val boldFile: String?)

    val FACES: List<Face> = listOf(
        Face("System", "the glasses' own (Roboto)", null, null),
        Face("Atkinson Hyperlegible", "made for low vision: no two letters alike", "fonts/atkinson-regular.ttf", "fonts/atkinson-bold.ttf"),
        Face("Lexend", "wide, open letters made for easier reading", "fonts/lexend.ttf", null),
        Face("Inter", "made for screens: tall small letters", "fonts/inter.ttf", null),
        Face("IBM Plex Sans", "clear, even and open", "fonts/ibmplexsans.ttf", null),
        Face("Fira Sans", "made for small phone screens", "fonts/firasans-regular.ttf", "fonts/firasans-bold.ttf"),
    )

    /** Which of [FACES]. */
    @Volatile var face = 0
        private set
    /** Text sizes are multiplied by this (1 = as designed). */
    @Volatile var scale = 1f
        private set

    /** Goes up with every [choose]: a view that keeps a text layout rebuilds it when this has moved on. */
    @Volatile var generation = 0
        private set

    @Volatile private var regular: Typeface = Typeface.DEFAULT
    @Volatile private var bold: Typeface = Typeface.DEFAULT_BOLD

    fun regular(): Typeface = regular
    fun bold(): Typeface = bold
    fun of(isBold: Boolean): Typeface = if (isBold) bold else regular

    /** [base] pixels at the chosen size; [most] caps the growth where there is no room (a key's label, say). */
    fun size(base: Float, most: Float = 10f): Float = base * minOf(scale, most)

    /** Sets [paint] up for text: the face and [base] pixels at the chosen size. */
    fun text(paint: Paint, base: Float, isBold: Boolean = false, most: Float = 10f) {
        paint.typeface = of(isBold)
        paint.textSize = size(base, most)
    }

    fun text(view: TextView, base: Float, isBold: Boolean = false) {
        view.typeface = of(isBold)
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size(base))
    }

    /** Chooses face [index] of [FACES] and the [sizeScale]; the files are read once per choice. */
    fun choose(context: Context, index: Int, sizeScale: Float) {
        scale = sizeScale.coerceIn(0.6f, 1.8f)
        generation++
        val i = index.coerceIn(0, FACES.size - 1)
        val f = FACES[i]
        if (f.regularFile == null) { regular = Typeface.DEFAULT; bold = Typeface.DEFAULT_BOLD; face = i; return }
        val r = load(context, f.regularFile, 400)
        val b = if (f.boldFile != null) load(context, f.boldFile, 700) else load(context, f.regularFile, 700)
        if (r == null) {
            Log.w(TAG, "fonts: ${f.name} couldn't be read; the glasses' own instead")
            regular = Typeface.DEFAULT; bold = Typeface.DEFAULT_BOLD; face = 0
        } else {
            regular = r; bold = b ?: Typeface.create(r, Typeface.BOLD); face = i
        }
    }

    // A file from the assets at a weight: static files ignore the weight; the variable ones (one file for all
    // weights) take it. Null when it can't be read.
    private fun load(context: Context, file: String, weight: Int): Typeface? = try {
        Typeface.Builder(context.assets, file).setFontVariationSettings("'wght' $weight").build()
    } catch (e: Exception) {
        Log.w(TAG, "fonts: $file: $e"); null
    }

    /** A line that shows a face off: the letters that are easiest to mix up. */
    const val SAMPLE = "Il1  O0  rn m  5S  8B"

    private const val TAG = "XrPhone"
}
