package io.github.glassesapp

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The Performance Explorer's file browser: the glasses' pictures, videos (AR recordings among them), downloads and
 * documents through Android's media store, and the shared folders Android lets an app see, by path.
 *
 * Android's scoped storage draws the lines: with the storage permission the app sees every picture and video and
 * what it made itself; other apps' private files and system folders stay hidden, and that is reported as such,
 * not hidden behind an empty folder. Deleting a file the app doesn't own needs Android's own confirmation
 * ([deleteRequest]), which the activity puts to the wearer.
 */
class FileBrowser(private val context: Context) {
    class Entry(val name: String, val size: Long, val modified: Long, val isDir: Boolean, val uri: Uri?, val file: File?,
                val mime: String) {
        val isImage get() = mime.startsWith("image/")
        val isVideo get() = mime.startsWith("video/")
        val detail: String get() = (if (isDir) "folder" else PerfSampler.bytes(size)) + " · " + DATE.format(Date(modified))
    }

    enum class Place(val title: String) { PICTURES("Pictures"), VIDEOS("Videos"), DOWNLOADS("Downloads & documents"), FOLDERS("Folders") }

    @Volatile var place = Place.PICTURES
    /** In FOLDERS: the folder shown; null is the top (shared storage's root). */
    @Volatile var folder: File? = null
    @Volatile var entries: List<Entry> = emptyList()
    @Volatile var note = ""
    @Volatile var loading = false
    /** Thumbnails by uri, as they arrive (the view asks for them with [thumbnail]). */
    private val thumbs = object : LinkedHashMap<Uri, Bitmap?>(64, 0.75f, true) {  // the 120 most recently looked at
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uri, Bitmap?>?) = size > 120
    }
    private val pending = HashSet<Uri>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile var onChanged: (() -> Unit)? = null

    fun refresh() {
        loading = true
        val p = place; val f = folder
        worker.execute {
            val (list, why) = runCatching { load(p, f) }.getOrElse { listOf<Entry>() to "Couldn't read: ${it.message}" }
            main.post { entries = list; note = why; loading = false; onChanged?.invoke() }
        }
    }

    fun open(dir: Entry) { if (dir.isDir && dir.file != null) { folder = dir.file; refresh() } }
    fun up(): Boolean {
        val f = folder ?: return false
        folder = if (f.path == ROOT.path) null else f.parentFile?.takeIf { it.path.startsWith(ROOT.path) }
        refresh(); return true
    }

    private fun load(p: Place, f: File?): Pair<List<Entry>, String> = when (p) {
        Place.PICTURES -> media(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/") to ""
        Place.VIDEOS -> media(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video/") to ""
        Place.DOWNLOADS -> {
            val m = media(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "")
            val docs = listFolder(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)).filter { !it.isDir }
            (m + docs.filter { d -> m.none { it.name == d.name && it.size == d.size } }).sortedByDescending { it.modified } to
                "Downloads from the media store, plus the Documents folder"
        }
        Place.FOLDERS -> {
            val dir = f ?: ROOT
            val list = listFolder(dir)
            list to (if (list.isEmpty()) "Nothing Android lets this app see here (other apps' files and system folders stay hidden)" else "${dir.path.removePrefix(ROOT.path).ifEmpty { "/" }} · ${list.size} shown")
        }
    }

    private fun media(uri: Uri, mimePrefix: String): List<Entry> {
        val out = ArrayList<Entry>()
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.RELATIVE_PATH)
        context.contentResolver.query(uri, cols, null, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
            val id = c.getColumnIndex(MediaStore.MediaColumns._ID); val name = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val size = c.getColumnIndex(MediaStore.MediaColumns.SIZE); val date = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val mime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE); val rel = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            while (c.moveToNext() && out.size < MOST) {
                val m = c.getString(mime) ?: mimePrefix
                val n = (c.getString(rel)?.let { r -> r.trimEnd('/').substringAfterLast('/') + "/" } ?: "") + (c.getString(name) ?: "?")
                out += Entry(n, c.getLong(size), c.getLong(date) * 1000L, false, ContentUris.withAppendedId(uri, c.getLong(id)), null, m)
            }
        }
        return out
    }

    private fun listFolder(dir: File): List<Entry> {
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { !it.name.startsWith(".") }
            .map { Entry(it.name, if (it.isDirectory) 0L else it.length(), it.lastModified(), it.isDirectory, null, it, mimeOf(it.name)) }
            .sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() })
            .take(MOST)
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; "heic" -> "image/heic"
        "mp4" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "3gp" -> "video/3gpp"; "mov" -> "video/quicktime"
        "pdf" -> "application/pdf"; "txt", "log" -> "text/plain"; "apk" -> "application/vnd.android.package-archive"
        else -> "application/octet-stream"
    }

    /** The thumbnail of a picture or video, once loaded (null until then; the browser calls [onChanged] when it arrives). */
    fun thumbnail(e: Entry): Bitmap? {
        if (!e.isImage && !e.isVideo) return null
        val key = e.uri ?: e.file?.let { Uri.fromFile(it) } ?: return null
        if (thumbs.containsKey(key)) return thumbs[key]
        if (!pending.add(key)) return null
        worker.execute {
            val b = runCatching {
                if (e.uri != null) context.contentResolver.loadThumbnail(e.uri, Size(THUMB, THUMB), null)
                else if (e.isImage) android.media.ThumbnailUtils.createImageThumbnail(e.file!!, Size(THUMB, THUMB), null)
                else android.media.ThumbnailUtils.createVideoThumbnail(e.file!!, Size(THUMB, THUMB), null)
            }.onFailure { Log.i(TAG, "thumbnail of ${e.name}: $it") }.getOrNull()
            main.post { thumbs[key] = b; pending.remove(key); onChanged?.invoke() }
        }
        return null
    }

    /** Lets the thumbnails go (Smart Cleanup's "release"); they come back as they are looked at. */
    fun dropThumbnails(): Int { val n = thumbs.size; thumbs.clear(); return n }

    /**
     * Deletes [e] where the app may: a file under a path it can write, or a media item it owns. Returns true when
     * gone; false when Android wants its own confirmation (the activity then uses [deleteRequest]).
     */
    fun delete(e: Entry): Boolean {
        if (e.file != null) return e.file.delete().also { if (it) Log.i(TAG, "deleted ${e.file.path}") }
        val uri = e.uri ?: return false
        return runCatching { context.contentResolver.delete(uri, null, null) > 0 }
            .onFailure { Log.i(TAG, "delete ${e.name}: Android wants a confirmation ($it)") }.getOrDefault(false)
    }

    /** The system's own "delete this?" for a media item the app doesn't own (Android 11+). */
    fun deleteRequest(e: Entry): android.app.PendingIntent? =
        e.uri?.let { runCatching { MediaStore.createDeleteRequest(context.contentResolver, listOf(it)) }.getOrNull() }

    companion object {
        private const val TAG = "XrPhone"
        const val THUMB = 96
        const val MOST = 200
        val ROOT: File = Environment.getExternalStorageDirectory()
        private val DATE = SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault())
    }
}

/**
 * Smart Cleanup: what this app may clear, and only that. Android keeps other apps' caches and the system's to
 * itself (an app can't clear them without root, and the glasses aren't rooted), so for those it offers Android's
 * own settings screens instead. It never kills processes: Android manages cached ones itself, and killing the
 * tracking or the system UI would cost the picture.
 */
class Cleanup(private val context: Context) {
    class Item(val name: String, val path: File, val bytes: Long, val safe: String)

    @Volatile var items: List<Item> = emptyList()
    val total: Long get() = items.sumOf { it.bytes }

    fun scan(): List<Item> {
        val out = ArrayList<Item>()
        fun add(name: String, dir: File?, safe: String) {
            if (dir == null || !dir.exists()) return
            val b = sizeOf(dir)
            if (b > 0) out += Item(name, dir, b, safe)
        }
        add("App cache", context.cacheDir, "Safe: temporary files this app made; it remakes what it needs")
        add("App cache (external)", context.externalCacheDir, "Safe: the same, on shared storage")
        add("Code cache", context.codeCacheDir, "Safe: compiled bits Android regenerates")
        // Leftovers of our own in the files dir: anything in a 'tmp' folder.
        add("Temporary files", File(context.filesDir, "tmp"), "Safe: scratch files")
        items = out
        return out
    }

    /** Deletes the contents of [item]'s folder (not the folder itself). Returns the bytes freed. */
    fun clear(item: Item): Long {
        val before = sizeOf(item.path)
        item.path.listFiles()?.forEach { it.deleteRecursively() }
        val freed = before - sizeOf(item.path)
        Log.i("XrPhone", "cleanup: cleared ${item.name}, ${PerfSampler.bytes(freed)} freed")
        return freed
    }

    private fun sizeOf(f: File): Long = if (f.isDirectory) (f.listFiles()?.sumOf { sizeOf(it) } ?: 0L) else f.length()

    /** Android's own screens for what this app can't touch: each a name and the intent that opens it. */
    fun shortcuts(): List<Pair<String, android.content.Intent>> = listOf(
        "Storage settings (other apps' caches, big files)" to android.content.Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        "Apps (force stop, clear another app's cache)" to android.content.Intent(android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
        "Battery saver" to android.content.Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS),
        "This app's info (its storage, permissions)" to android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + context.packageName)),
    )
}
