package com.moostafia.pricefinder.engine.browser

import org.json.JSONObject

/** What the extraction script saw on a rendered page. */
data class PageSnapshot(
    val url: String,
    val title: String,
    val blocked: Boolean,
    val needsStore: Boolean,
    val loginWall: Boolean,
    val noResults: Boolean,
    val textSample: String,
    val cards: List<RawCard>,
    val structured: List<StructuredProduct>,
    val loadError: String? = null,
    /** Product-looking titles on the page, with or without prices (used to report "listed, no online price"). */
    val listed: List<String> = emptyList()
) {
    data class RawCard(val name: String, val text: String, val href: String, val struck: List<String>)
    data class StructuredProduct(val name: String, val url: String, val price: String, val currency: String, val size: String)

    val itemCount get() = cards.size + structured.size

    companion object {
        fun error(url: String, message: String) =
            PageSnapshot(url, "", false, false, false, false, "", emptyList(), emptyList(), message)

        fun parse(json: String): PageSnapshot {
            val o = JSONObject(json)
            val cards = o.optJSONArray("cards")?.let { a ->
                (0 until a.length()).map { i ->
                    val c = a.getJSONObject(i)
                    val st = c.optJSONArray("struck")
                    RawCard(c.optString("name"), c.optString("text"), c.optString("href"),
                        if (st == null) emptyList() else (0 until st.length()).map { st.getString(it) })
                }
            } ?: emptyList()
            val ld = o.optJSONArray("ld")?.let { a ->
                (0 until a.length()).map { i ->
                    val c = a.getJSONObject(i)
                    StructuredProduct(c.optString("name"), c.optString("url"), c.optString("price"),
                        c.optString("currency"), c.optString("size"))
                }
            } ?: emptyList()
            return PageSnapshot(
                url = o.optString("url"), title = o.optString("title"),
                blocked = o.optBoolean("blocked"), needsStore = o.optBoolean("needsStore"),
                loginWall = o.optBoolean("loginWall"), noResults = o.optBoolean("noResults"),
                textSample = o.optString("textSample"), cards = cards, structured = ld,
                loadError = o.optString("error").ifEmpty { null },
                listed = o.optJSONArray("listed")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
            )
        }
    }
}
