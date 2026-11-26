package io.github.alexskuznetsov.xrspatial.samplebrowser

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.max

/** Recent photos and videos on the glasses, newest first, for the file picker. */
object RecentMedia {
    class Item(val uri: Uri, val name: String, val video: Boolean)

    /** What the page's upload button accepts: (images, videos). Anything else (PDFs, ...) shows both. */
    fun wanted(accept: List<String>): Pair<Boolean, Boolean> {
        val types = accept.flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val images = types.any { it.startsWith("image/") || it in IMAGE_EXTENSIONS }
        val videos = types.any { it.startsWith("video/") || it in VIDEO_EXTENSIONS }
        return if (images || videos) images to videos else true to true
    }

    fun query(context: Context, images: Boolean, videos: Boolean, limit: Int): List<Item> {
        val kinds = buildList {
            if (images) add(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE)
            if (videos) add(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
        }
        if (kinds.isEmpty()) return emptyList()
        val out = ArrayList<Item>()
        val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE)
        runCatching {
            context.contentResolver.query(MediaStore.Files.getContentUri("external"), projection,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${kinds.joinToString()})", null,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val id = c.getLong(0)
                    val video = c.getInt(2) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    out += Item(ContentUris.withAppendedId(base, id), c.getString(1) ?: "file", video)
                }
            }
        }
        return out
    }

    fun thumbnail(context: Context, item: Item): Bitmap? =
        runCatching { context.contentResolver.loadThumbnail(item.uri, Size(THUMB_W, THUMB_H), null) }.getOrNull()

    const val THUMB_W = 160
    const val THUMB_H = 120
    private val IMAGE_EXTENSIONS = setOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".heic", ".bmp")
    private val VIDEO_EXTENSIONS = setOf(".mp4", ".mov", ".webm", ".mkv", ".3gp")
}

/**
 * A floating "choose a file" card for the page's upload button: your recent photos and videos as tiles, plus
 * Camera (take a new photo) and Cancel. Clicks arrive through SpatialPanel.performClickAt.
 */
class FilePickerView(
    context: Context,
    private val widthPx: Int,
    private val onPick: (Uri) -> Unit,
    onCamera: (() -> Unit)?,
    onCancel: () -> Unit,
) {
    val view: LinearLayout
    private val grid: LinearLayout
    private val message: TextView

    init {
        val ctx = context
        fun button(label: String, onClick: () -> Unit) = TextView(ctx).apply {
            text = label
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
            gravity = Gravity.CENTER
            setPadding(18, 8, 18, 8)
            background = frame(BUTTON_EDGE)
            isClickable = true
            setOnClickListener { onClick() }
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(ctx).apply {
                text = "Choose a file"
                setTextColor(0xFFFFFFFF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (onCamera != null) addView(button("Camera", onCamera), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 10 })
            addView(button("Cancel", onCancel))
        }
        message = TextView(ctx).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f)
            text = "Loading…"
            setPadding(0, 10, 0, 0)
        }
        grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 14, 14, 14)
            background = GradientDrawable().apply {
                setColor(0xE0101418.toInt())
                setStroke(3, ACCENT)
                cornerRadius = 14f
            }
            addView(header)
            addView(message)
            addView(grid)
        }
    }

    /** Fills the tiles; [thumbs] may be shorter (or null entries) when thumbnails are not loaded yet. */
    fun setItems(items: List<RecentMedia.Item>, thumbs: List<Bitmap?>, emptyText: String) {
        grid.removeAllViews()
        message.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        message.text = emptyText
        val ctx = view.context
        val tileW = (widthPx - 28 - (COLUMNS - 1) * TILE_GAP) / COLUMNS
        items.chunked(COLUMNS).forEachIndexed { r, rowItems ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { c, item ->
                val index = r * COLUMNS + c
                val tile = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(4, 4, 4, 4)
                    background = frame(TILE_EDGE)
                    isClickable = true
                    setOnClickListener { onPick(item.uri) }
                    addView(ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        thumbs.getOrNull(index)?.let { setImageBitmap(it) }
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tileW * 3 / 4 - 8))
                    addView(TextView(ctx).apply {
                        text = (if (item.video) "▶ " else "") + item.name
                        setTextColor(0xFFFFFFFF.toInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f)
                        setSingleLine(true)
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    })
                }
                row.addView(tile, LinearLayout.LayoutParams(tileW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (c < COLUMNS - 1) marginEnd = TILE_GAP
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = TILE_GAP })
        }
    }

    private companion object {
        const val COLUMNS = 4
        const val TILE_GAP = 8
        const val ACCENT = 0xFF4DD0E1.toInt()
        const val BUTTON_EDGE = 0xFFFFD54F.toInt()
        const val TILE_EDGE = 0x904DD0E1.toInt()

        fun frame(color: Int) = GradientDrawable().apply {
            setColor(0x00000000)
            setStroke(2, color)
            cornerRadius = 8f
        }
    }
}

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
