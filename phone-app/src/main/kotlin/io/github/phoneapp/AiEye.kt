package io.github.phoneapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifier
import io.github.xrlink.protocol.AiLink
import io.github.xrlink.protocol.ShopLink
import com.moostafia.pricefinder.engine.PriceSearchEngine
import com.moostafia.pricefinder.engine.ai.AiConfig
import com.moostafia.pricefinder.engine.ai.AiProviderType
import com.moostafia.pricefinder.engine.model.GeoPoint
import com.moostafia.pricefinder.engine.model.PriceResult
import com.moostafia.pricefinder.engine.model.SearchEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * A Eye, the phone's part. The glasses send what their camera sees around the cursor a few times a second; this
 * names it with a recognition model that runs on the phone itself (EfficientNet-Lite2: a thousand everyday
 * things, on the phone's graphics chip), so a name follows the wearer's look with no internet. When the wearer
 * locks a picture and asks about it, [AiClient] puts the question to Claude.
 */
class AiEye(private val context: Context, private val out: Output) {
    interface Output {
        /** What the camera is looking at ("" when unsure), and how sure (0..1). */
        fun label(text: String, sure: Float)
        /** How a question is getting on. */
        fun status(text: String)
        /** An answer ([ok]), or why there is none, for the glasses to show: [kind] and [id] are what was asked, and its number. */
        fun result(kind: Int, id: Int, ok: Boolean, title: String, text: String)
        /** A price list for question [id] ("check the price"): sent just before its result. */
        fun shopList(id: Int, item: String, place: String, page: Int, rows: List<ShopLink.Row>) {}
    }

    private val thread = HandlerThread("xrlink-eye").also { it.start() }
    private val eye = Handler(thread.looper)  // the recognition model is made, used and closed on this thread
    private val asker = Executors.newCachedThreadPool { Thread(it, "xrlink-ask") }
    private val busy = AtomicBoolean(false)    // one picture in the model at a time
    // The question being answered (one at a time), or null. A question that is given up on (A Eye switched off,
    // the glasses gone) is taken out of here: its answer, when it comes, goes nowhere, and the next can be asked.
    private val asking = AtomicReference<Any?>(null)
    @Volatile private var on = false
    @Volatile private var locked: List<ByteArray> = emptyList()

    // Sniffing mode: the local price engine, run on the phone (it opens store pages in hidden WebViews). Made on
    // the first sniff and kept; one sniff runs at a time and can be cancelled (gaze moved, "stop", A Eye off).
    @Volatile private var priceEngine: PriceSearchEngine? = null
    private val sniffScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var sniffJob: Job? = null
    @Volatile private var sniffCancel: AiClient.Cancel? = null

    // Recognition (the eye thread).
    private var classifier: ImageClassifier? = null
    private var classifierFailed = false
    private var onGpu = false
    private var failures = 0
    private val scores = HashMap<String, Float>()
    private var frames = 0
    private var lastLog = 0L

    /** A Eye switched on or off on the glasses. */
    fun mode(on: Boolean) {
        this.on = on
        Log.i(TAG, "a eye: " + if (on) "on" else "off")
        if (!on) stopQuestion()
        eye.post { if (on) open() else close() }
    }

    /** The glasses left: nothing is kept. */
    fun reset() {
        on = false
        locked = emptyList()
        stopQuestion()
        eye.post { close() }
    }

    fun stop() {
        reset()
        stopSniff()
        runCatching { priceEngine?.shutdown() }
        priceEngine = null
        sniffScope.cancel()
        eye.post { thread.quitSafely() }
        asker.shutdown()  // a question on its way to Claude finishes by itself; its answer is dropped
    }

    /** What the glasses' camera sees around the cursor now (a JPEG). Any thread; pictures that come too fast are skipped. */
    fun preview(jpeg: ByteArray) {
        if (!on || !busy.compareAndSet(false, true)) return
        eye.post { try { look(jpeg); failures = 0 } catch (e: Throwable) { failed(e) } finally { busy.set(false) } }
    }

    /** The picture the wearer locked: questions are about this one until the next. */
    fun snapshot(pictures: List<ByteArray>) {
        if (pictures.isEmpty()) return
        locked = pictures
        Log.i(TAG, "a eye: locked ${pictures.size} picture(s), ${pictures.sumOf { it.size } / 1024} KB")
    }

    /** "Product info" / "prices" / sniffing mode about the locked picture. */
    fun ask(kind: Int, id: Int) {
        val pictures = locked
        if (pictures.isEmpty()) {
            out.result(kind, id, false, "Nothing locked yet", "Look at the thing you mean and say \"lock\" (or \"take a picture\", or \"this one\"). Then ask again.")
            return
        }
        if (kind == AiLink.KIND_SNIFF) { sniff(id, pictures); return }
        if (kind == AiLink.KIND_PRICES) { shop(id, pictures, more = false); return }
        question(kind, id, pictures)
    }

    // ---- "check the price": five nearby, five online ----

    // The item last looked up, and every store already shown for it ("again" brings different ones).
    @Volatile private var shopItem = ""
    @Volatile private var shopPictures: List<ByteArray> = emptyList()
    private val shopShown = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile private var shopPage = 0

    /** "Again" on the price list: the next five nearby and five online for the same item. */
    fun shopMore(id: Int) {
        if (shopPictures.isEmpty() && locked.isEmpty()) {
            out.result(AiLink.KIND_PRICES, id, false, "Nothing locked yet", "Look at the thing you mean and say \"lock\", then \"check the price\".")
            return
        }
        // A picture locked since the last list is a new item: its first five, not "more".
        val pictures = locked.ifEmpty { shopPictures }
        shop(id, pictures, more = pictures === shopPictures)
    }

    private fun shop(id: Int, pictures: List<ByteArray>, more: Boolean) {
        val key = AiSettings.key(context)
        if (key.isEmpty()) {
            out.result(AiLink.KIND_PRICES, id, false, "A Eye needs its key", "Price checks go through Claude and need your own Claude API key. On the phone, open " +
                "Phone App, scroll to A Eye, paste the key into the box and tap Save key.")
            return
        }
        val mine = AiClient.Cancel()
        if (!asking.compareAndSet(null, mine)) {
            out.result(AiLink.KIND_PRICES, id, false, "A Eye is busy", "It is still working on the last question. Ask again in a moment.")
            return
        }
        // A new picture is a new item: what was shown for the last one doesn't count.
        if (!more) { shopItem = ""; shopShown.clear(); shopPage = 0 }
        shopPictures = pictures
        asker.execute {
            fun tell(ok: Boolean, title: String, text: String) {
                if (asking.compareAndSet(mine, null)) out.result(AiLink.KIND_PRICES, id, ok, title, text)
            }
            try {
                val start = SystemClock.elapsedRealtime()
                out.status(if (more) "Finding five more nearby and five more online…" else "Reading the label…")
                var term = shopItem
                if (term.isEmpty()) term = try { AiClient.identify(key, pictures, mine) } catch (e: AiClient.Problem) { "" }
                if (mine.cancelled) return@execute
                val here = Where.now(context)
                val town = AiSettings.town(context)
                val near = here?.place?.ifEmpty { null } ?: town.ifEmpty { "an unknown place" }
                out.status("Searching for prices near $near and online. This can take up to a minute.")
                val place = AiClient.Place.of(here?.place?.ifEmpty { null } ?: town)
                val found = AiClient.shop(key, term, pictures, near, here?.lat, here?.lon, place, shopShown.toList(), mine)
                if (mine.cancelled) return@execute
                shopItem = found.item.ifEmpty { term }
                out.status("Working out how far the stores are…")
                val rows = ArrayList<ShopLink.Row>()
                for ((i, f) in found.local.withIndex()) {
                    if (mine.cancelled) return@execute
                    val km = if (here == null || f.address.isEmpty()) -1f
                        else Where.place(f.address, near, wait = i > 0)?.let { Where.km(here.lat, here.lon, it.first, it.second).toFloat() } ?: -1f
                    val route = "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=" +
                        URLEncoder.encode(listOf(f.store, f.address).filter { it.isNotEmpty() }.joinToString(", "), "UTF-8")
                    rows += ShopLink.Row(ShopLink.LOCAL, f.store, f.price, f.detail.ifEmpty { f.address }, km, route)
                }
                for (f in found.online) {
                    val url = f.url.takeIf { it.startsWith("http") }
                        ?: ("https://www.google.com/search?q=" + URLEncoder.encode("${f.store} $shopItem", "UTF-8"))
                    rows += ShopLink.Row(ShopLink.ONLINE, f.store, f.price, f.detail, -1f, url)
                }
                for (r in rows) shopShown += r.store
                shopPage++
                Log.i(TAG, "a eye: price list $shopPage for '$shopItem' near $near: ${found.local.size} nearby, ${found.online.size} online, " +
                    "after ${SystemClock.elapsedRealtime() - start} ms")
                if (rows.isEmpty()) {
                    tell(false, if (more) "No more found" else "No prices found",
                        if (more) "Couldn't find other stores with \"$shopItem\"." else "Couldn't find \"$shopItem\" for sale near $near or online just now. Say \"again\" to try once more.")
                    return@execute
                }
                if (asking.get() !== mine) return@execute
                out.shopList(id, shopItem, near, shopPage, ShopLink.cheapestFirst(rows))
                val cheapest = ShopLink.cheapestFirst(rows).firstOrNull { it.amount != null }
                tell(true, "Prices: $shopItem", rows.joinToString("\n") { "${if (it.kind == ShopLink.LOCAL) "Nearby" else "Online"}: ${it.store} ${it.price}" } +
                    (cheapest?.let { "\n\nCheapest: ${it.store}, ${it.price}." } ?: ""))
            } catch (e: AiClient.Problem) {
                Log.w(TAG, "a eye: price check: ${e.message}")
                tell(false, "Price check didn't work", e.message ?: "Something went wrong.")
            } catch (e: Exception) {
                Log.e(TAG, "a eye: price check failed", e)
                tell(false, "Price check didn't work", "Something went wrong in the Phone App: ${e.javaClass.simpleName}.")
            }
        }
    }

    // ---- sniffing mode (local price engine on the phone) ----

    /** Name the locked item, then look its price up at nearby stores with the price engine, and send a card. */
    private fun sniff(id: Int, pictures: List<ByteArray>) {
        val key = AiSettings.key(context)
        if (key.isEmpty()) {
            out.result(AiLink.KIND_SNIFF, id, false, "A Eye needs its key",
                "Sniffing mode reads the item with Claude and needs your own Claude API key. On the phone, open Phone App, scroll to A Eye and paste the key in.")
            return
        }
        val town = AiSettings.town(context)
        if (town.isBlank()) {
            out.result(AiLink.KIND_SNIFF, id, false, "Set your town",
                "Sniffing mode needs to know roughly where you are, to find nearby stores. On the phone, open Phone App, scroll to A Eye and type your town.")
            return
        }
        stopSniff()
        val cancel = AiClient.Cancel()
        sniffCancel = cancel
        sniffJob = sniffScope.launch {
            try {
                out.status("Reading the label…")
                val term = try { AiClient.identify(key, pictures, cancel) } catch (e: AiClient.Problem) { "" }
                if (!isActive) return@launch
                if (term.isEmpty()) {
                    out.result(AiLink.KIND_SNIFF, id, false, "Couldn't tell what it is",
                        "Point the middle of your view right at the item and rest on it again.")
                    return@launch
                }
                out.status("Finding \"$term\" near $town…")
                val geo = geocode(town)
                if (!isActive) return@launch
                if (geo == null) {
                    out.result(AiLink.KIND_SNIFF, id, false, "Couldn't place your town",
                        "Couldn't look up \"$town\". Check the town in Phone App (A Eye).")
                    return@launch
                }
                val opt = PriceSearchEngine.Options(
                    ai = AiConfig(AiProviderType.ANTHROPIC, key, "", AiProviderType.ANTHROPIC.defaultBaseUrl),
                    maxIndependentStores = 0,   // the big grocery chains only, for speed in a store
                    useCache = true
                )
                val results = ArrayList<PriceResult>()
                engineOrMake().search(term, geo, opt).collect { ev ->
                    when (ev) {
                        is SearchEvent.Results -> results += ev.results
                        is SearchEvent.StoreUpdate -> ev.state.let { s ->
                            if (s.status == com.moostafia.pricefinder.engine.model.StoreSearchStatus.SEARCHING)
                                out.status("Checking ${s.storeName}…")
                        }
                        else -> {}
                    }
                }
                if (!isActive) return@launch
                out.result(AiLink.KIND_SNIFF, id, results.isNotEmpty(), "$term — near $town", buildCard(term, town, results))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "a eye: sniff failed", e)
                out.result(AiLink.KIND_SNIFF, id, false, "Sniffing mode hit a snag",
                    "Something went wrong looking up the price (${e.javaClass.simpleName}). Try again.")
            } finally {
                if (sniffCancel === cancel) { sniffCancel = null; sniffJob = null }
            }
        }
    }

    private fun engineOrMake(): PriceSearchEngine = priceEngine ?: PriceSearchEngine(context).also { priceEngine = it }

    private fun stopSniff() {
        sniffCancel?.cancel()
        sniffJob?.cancel()
        sniffCancel = null
        sniffJob = null
    }

    /** The top few matches as a short card: the item itself first, cheapest first, with the cheapest called out. */
    private fun buildCard(term: String, town: String, results: List<PriceResult>): String {
        if (results.isEmpty())
            return "No prices found for \"$term\" at the big stores near $town just now.\nSay \"prices\" to try a web search instead."
        val ranked = results.sortedWith(compareBy({ it.matchRank }, { it.price }))
        val core = ranked.filter { it.matchRank <= 1 }.ifEmpty { ranked }
        val top = core.sortedBy { it.price }.take(3)
        val sb = StringBuilder()
        for (r in top) {
            val unit = r.unitPrice?.label()?.let { " ($it)" } ?: r.quantityText?.let { " ($it)" } ?: ""
            val dist = r.distanceKm?.let { " · ${"%.0f".format(it)} km" } ?: ""
            sb.append("${r.storeName}: $${String.format(Locale.CANADA, "%.2f", r.price)}$unit$dist\n")
        }
        top.minByOrNull { it.price }?.let { sb.append("\nCheapest: ${it.storeName}, $${String.format(Locale.CANADA, "%.2f", it.price)}.") }
        return sb.toString().trim()
    }

    /** Turn the wearer's town into a point to search around (OpenStreetMap's free geocoder). */
    private fun geocode(town: String): GeoPoint? = try {
        val url = "https://nominatim.openstreetmap.org/search?format=json&limit=1&q=" + URLEncoder.encode(town, "UTF-8")
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "RayNeo-PriceFinder/0.1 (A Eye sniffing mode)")
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        c.disconnect()
        val arr = JSONArray(text)
        if (arr.length() == 0) null
        else arr.getJSONObject(0).let { GeoPoint(it.getString("lat").toDouble(), it.getString("lon").toDouble()) }
    } catch (e: Exception) {
        Log.w(TAG, "a eye: geocode \"$town\": $e")
        null
    }

    /** "Stop": the question that is out is given up on; its request to Claude is broken off, its answer dropped. */
    fun stopQuestion() {
        stopSniff()
        val token = asking.getAndSet(null) as? AiClient.Cancel ?: return
        Log.i(TAG, "a eye: question stopped")
        token.cancel()
    }

    /** Random information mode: say something about what is in these pictures, other than [said] (facts already told about it). */
    fun random(id: Int, pictures: List<ByteArray>, said: List<String>) {
        if (pictures.isNotEmpty()) question(AiLink.KIND_RANDOM, id, pictures, said)
    }

    private fun question(kind: Int, id: Int, pictures: List<ByteArray>, said: List<String> = emptyList()) {
        val key = AiSettings.key(context)
        if (key.isEmpty()) {
            out.result(kind, id, false, "A Eye needs its key", "Lookups go through Claude and need your own Claude API key. On the phone, open " +
                "Phone App, scroll to A Eye, paste the key into the box and tap Save key. The name that follows your look, and " +
                "locking a picture, work without it.")
            return
        }
        val mine = AiClient.Cancel()
        if (!asking.compareAndSet(null, mine)) {
            out.result(kind, id, false, "A Eye is busy", "It is still working on the last question. Ask again in a moment.")
            return
        }
        when (kind) {
            AiLink.KIND_INFO -> out.status("Searching the web for where it's made and what buyers say. This can take up to a minute.")
            AiLink.KIND_PRICES -> out.status("Searching the web for prices near you. This can take up to a minute.")
            AiLink.KIND_FACTS -> out.status("Gathering facts about it, checking the web as it goes. This can take up to a minute.")
        }
        val place = AiClient.Place.of(AiSettings.town(context))
        asker.execute {
            val start = SystemClock.elapsedRealtime()
            // Only an answer to the question still being waited for is sent on.
            fun tell(ok: Boolean, title: String, text: String) {
                if (asking.compareAndSet(mine, null)) out.result(kind, id, ok, title, text)
                else Log.i(TAG, "a eye: question $id was given up on: its answer is dropped")
            }
            try {
                val answer = AiClient.ask(key, kind, pictures, place, mine, said)
                Log.i(TAG, "a eye: answer to question $id (kind $kind) after ${SystemClock.elapsedRealtime() - start} ms")
                tell(true, answer.title, answer.text)
            } catch (e: AiClient.Problem) {
                Log.w(TAG, "a eye: no answer: ${e.message}")
                tell(false, "A Eye couldn't answer", e.message ?: "Something went wrong.")
            } catch (e: Exception) {
                Log.e(TAG, "a eye: question failed", e)
                tell(false, "A Eye couldn't answer", "Something went wrong in the Phone App: ${e.javaClass.simpleName}.")
            }
        }
    }

    // ---- recognition on the phone (the eye thread) ----

    /*
     * The model runs on the graphics chip when it can, on the processor otherwise. A graphics driver that can't
     * take the model may not say so politely: it can take the whole app down. So before trying, a note is saved
     * that the try is under way; if the app comes back and finds that note, the last try ended the app, and the
     * processor is used from then on. The notes are for this build of the app: a new install tries afresh.
     */
    private fun open() {
        if (classifier != null || classifierFailed) return
        val prefs = context.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE)
        val build = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        val gpuState = if (prefs.getLong(GPU_BUILD, -1L) == build) prefs.getInt(GPU_STATE, GPU_UNTRIED) else GPU_UNTRIED
        if (gpuState == GPU_TRYING) Log.w(TAG, "a eye: the graphics chip ended the app last time: using the processor")
        var gpuProblem: Throwable? = null
        if (gpuState == GPU_UNTRIED || gpuState == GPU_WORKS) {
            prefs.edit().putLong(GPU_BUILD, build).putInt(GPU_STATE, GPU_TRYING).commit()
            try {
                classifier = make(Delegate.GPU)
                onGpu = true
                engine = "graphics chip (GPU)"
                prefs.edit().putInt(GPU_STATE, GPU_WORKS).commit()
            } catch (e: Throwable) {
                gpuProblem = e
                Log.w(TAG, "a eye: recognition can't use the graphics chip: $e")
            }
        }
        if (classifier == null) {
            try {
                classifier = make(Delegate.CPU)
                onGpu = false
                engine = "processor (CPU)"
                // The processor managed where the graphics chip didn't: so it was the graphics chip, not the model.
                if (gpuProblem != null) prefs.edit().putInt(GPU_STATE, GPU_FAILED).commit()
            } catch (e: Throwable) {
                if (gpuProblem != null) prefs.edit().putInt(GPU_STATE, GPU_UNTRIED).commit()
                classifierFailed = true
                engine = "not working: ${e.message ?: e.javaClass.simpleName}"
                Log.e(TAG, "a eye: recognition on the phone can't start", e)
                out.status("The phone can't name things (its recognition didn't start). Lock and the lookups still work.")
                return
            }
        }
        scores.clear()
        failures = 0
        Log.i(TAG, "a eye: recognition ready on the $engine")
    }

    // Makes the model and puts a first picture through it (where a driver problem shows); closed again if that fails.
    private fun make(delegate: Delegate): ImageClassifier {
        val c = ImageClassifier.createFromOptions(context,
            ImageClassifier.ImageClassifierOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).setDelegate(delegate).build())
                .setRunningMode(RunningMode.IMAGE)
                .setMaxResults(3)
                .build())
        val blank = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
        try {
            c.classify(BitmapImageBuilder(blank).build())
        } catch (e: Throwable) {
            runCatching { c.close() }
            throw e
        } finally {
            blank.recycle()
        }
        return c
    }

    private fun close() {
        runCatching { classifier?.close() }
        classifier = null
        scores.clear()
    }

    // The model stopped taking pictures: on the graphics chip, go over to the processor; otherwise give up and say so.
    private fun failed(e: Throwable) {
        if (++failures < 5) { Log.w(TAG, "a eye: look: $e"); return }
        Log.e(TAG, "a eye: recognition keeps failing on the $engine", e)
        close()
        failures = 0
        if (onGpu) {
            context.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE).edit().putInt(GPU_STATE, GPU_FAILED).commit()
            open()
        } else {
            classifierFailed = true
            engine = "not working: ${e.message ?: e.javaClass.simpleName}"
            out.label("", 0f)
            out.status("The phone stopped naming things (its recognition failed). Lock and the lookups still work.")
        }
    }

    private fun look(jpeg: ByteArray) {
        val c = classifier ?: return
        val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        // The middle of the picture: what the cursor is on.
        val side = (minOf(picture.width, picture.height) * MIDDLE).toInt().coerceAtLeast(1)
        val middle = Bitmap.createBitmap(picture, (picture.width - side) / 2, (picture.height - side) / 2, side, side)
        val found = try {
            c.classify(BitmapImageBuilder(middle).build()).classificationResult().classifications().firstOrNull()?.categories().orEmpty()
        } finally {
            if (middle !== picture) middle.recycle()
            picture.recycle()
        }
        // Steadied over the last few pictures, so the name doesn't flicker between two guesses.
        val each = scores.entries.iterator()
        while (each.hasNext()) { val e = each.next(); e.setValue(e.value * (1 - BLEND)); if (e.value < 0.02f) each.remove() }
        for (f in found) {
            val name = f.categoryName().orEmpty()
            if (name.isNotEmpty()) scores[name] = (scores[name] ?: 0f) + f.score() * BLEND
        }
        val best = scores.maxByOrNull { e -> e.value }
        val sure = best?.value ?: 0f
        val name = if (best != null && sure >= SURE) best.key else ""
        out.label(name, sure)
        frames++
        val now = SystemClock.elapsedRealtime()
        if (now - lastLog >= 5000) {
            Log.i(TAG, "a eye (5 s): $frames pictures named on the $engine; now '${best?.key ?: ""}' ${(sure * 100).toInt()}%")
            frames = 0
            lastLog = now
        }
    }

    companion object {
        private const val TAG = "XrLink"
        private const val MODEL = "efficientnet_lite2.tflite"  // src/main/assets, fetched by the build (see build.gradle.kts)
        private const val MIDDLE = 0.6f   // the share of the picture's shorter side that is named
        private const val BLEND = 0.45f   // how much the newest picture counts
        private const val SURE = 0.22f    // below this no name is shown
        private const val GPU_STATE = "gpu"
        private const val GPU_BUILD = "gpu_build"
        private const val GPU_UNTRIED = 0
        private const val GPU_TRYING = 1
        private const val GPU_WORKS = 2
        private const val GPU_FAILED = 3

        /** For the Phone App's own screen: what the recognition runs on. */
        @Volatile var engine = "starts when A Eye is switched on"
            private set
    }
}

/** A Eye's two settings, kept in the app's own private storage: the wearer's Claude API key and their town. */
object AiSettings {
    const val PREFS = "aieye"

    fun key(context: Context): String = prefs(context).getString("key", "").orEmpty()
    fun setKey(context: Context, key: String) = prefs(context).edit().putString("key", key.trim()).apply()
    fun town(context: Context): String = prefs(context).getString("town", "").orEmpty()
    fun setTown(context: Context, town: String) = prefs(context).edit().putString("town", town.trim()).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
