package io.github.xrlink.protocol

/**
 * The price list and the navigation arrow (message types 90 to 99 of the link; see [Link] for the framing).
 *
 * "Check the price" on a locked picture gives one list: up to five nearby stores and five online shops, each
 * marked local or online, cheapest first, the nearby ones with how far away they are. "Again" brings the next five
 * of each, none repeated. A nearby store opens in Google Maps with the route to it, an online shop its page.
 *
 * While the glasses' Maps arrow is switched on, the phone passes on Google Maps' turn-by-turn notification (the next
 * turn's arrow, how far to it, and what to do there), and says when the route ends.
 */
object ShopLink {
    // ---- glasses -> phone ----
    /** The next five nearby and five online for the item last asked about: int question id. */
    const val MORE = 90
    /** Whether the glasses want Google Maps' turn-by-turn instructions: boolean. */
    const val NAV_WATCH = 91

    // ---- phone -> glasses ----
    /**
     * A price list: int question id, UTF item, UTF place (where "nearby" is), int page (1, 2, ...), int rows, then
     * per row: byte kind ([LOCAL] / [ONLINE]), UTF store, UTF price ("" when it couldn't be found), UTF detail (size,
     * deal, stock), float km (-1 when not known), UTF target (a Google Maps route for a store, a web address for a shop).
     */
    const val LIST = 95
    /** Turn-by-turn: boolean active, UTF distance ("200 m"), UTF instruction ("Turn left onto Main St"), then the arrow as a PNG (maybe none). */
    const val NAV = 96

    const val LOCAL = 0
    const val ONLINE = 1

    const val PER_PAGE = 5
    const val MAX_ROWS = 12

    /** Google Maps, for a Hub window: its package. */
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    /**
     * What a Hub window opens when it is a web address or a route rather than an app: "view:" + package ("" for
     * the phone's usual choice) + "|" + the address. [HubLink.OPEN] carries this in place of "package/activity".
     */
    fun view(uri: String, pkg: String = "") = "view:$pkg|$uri"

    /** The package and address of a [view] string, or null for an ordinary app. */
    fun parseView(app: String): Pair<String, String>? {
        if (!app.startsWith("view:")) return null
        val rest = app.removePrefix("view:")
        val bar = rest.indexOf('|')
        if (bar < 0) return null
        return rest.substring(0, bar) to rest.substring(bar + 1)
    }

    /** One row of a price list. */
    class Row(val kind: Int, val store: String, val price: String, val detail: String, val km: Float, val target: String) {
        /** The price as a number, for putting the list in order (null when it couldn't be read). */
        val amount: Double? get() = Regex("""(\d+(?:[.,]\d{1,2})?)""").find(price.replace(",", ""))?.value?.toDoubleOrNull()
    }

    fun writeRows(d: java.io.DataOutputStream, rows: List<Row>) {
        val list = rows.take(MAX_ROWS)
        d.writeInt(list.size)
        for (r in list) {
            d.writeByte(r.kind)
            d.writeUTF(r.store.take(60))
            d.writeUTF(r.price.take(24))
            d.writeUTF(r.detail.take(120))
            d.writeFloat(r.km)
            d.writeUTF(r.target.take(1500))
        }
    }

    fun readRows(d: java.io.DataInputStream): List<Row> =
        List(d.readInt().coerceIn(0, MAX_ROWS)) { Row(d.readUnsignedByte(), d.readUTF(), d.readUTF(), d.readUTF(), d.readFloat(), d.readUTF()) }

    /** Cheapest first; prices that couldn't be read go last, keeping their order. */
    fun cheapestFirst(rows: List<Row>): List<Row> = rows.sortedWith(compareBy<Row> { it.amount == null }.thenBy { it.amount ?: 0.0 })
}

/**
 * Words for the Hub and the price list, said while looking at the thing they're about (except the Hub numbers and
 * the two switches, which work from anywhere). The phone's speech recognizer listens for [PHRASES]; [word] turns
 * what it heard into one of the words below.
 */
object HubWords {
    const val MAPS = "maps"
    const val OPEN = "open"
    const val MINIMIZE = "minimize"
    const val HUB_1 = "hub one"
    const val HUB_2 = "hub two"
    const val HUB_3 = "hub three"
    const val WALKING = "walking mode"
    const val ARROW = "maps arrow"

    /** What the recognizer may hear for each word. */
    private val SPOKEN = linkedMapOf(
        HUB_1 to listOf("hub one", "hub won", "hub 1", "hop one", "pub one"),
        HUB_2 to listOf("hub two", "hub to", "hub too", "hub 2", "hop two", "pub two"),
        HUB_3 to listOf("hub three", "hub 3", "hop three", "pub three", "hub tree"),
        WALKING to listOf("walking mode", "walk mode", "walking"),
        ARROW to listOf("maps arrow", "map arrow", "navigation arrow"),
        MAPS to listOf("maps", "map", "google maps", "directions"),
        OPEN to listOf("open", "open it", "open page"),
        MINIMIZE to listOf("minimize", "minimise", "minimize it", "hide window"),
    )

    /** Phrases for the speech recognizer's list of things it can hear. */
    val PHRASES: List<String> = SPOKEN.values.flatten().filter { p -> p.none { it.isDigit() } }.distinct()

    /** The word in [heard] (the whole of what was said, give or take "please"), or null. */
    fun word(heard: String): String? {
        val text = heard.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ")
            .removePrefix("please ").removeSuffix(" please").trim()
        if (text.isEmpty()) return null
        for ((word, ways) in SPOKEN) if (ways.any { it == text }) return word
        return null
    }

    /** The window number a Hub word names (1 to 3), or 0. */
    fun hubNumber(word: String) = when (word) { HUB_1 -> 1; HUB_2 -> 2; HUB_3 -> 3; else -> 0 }
}
