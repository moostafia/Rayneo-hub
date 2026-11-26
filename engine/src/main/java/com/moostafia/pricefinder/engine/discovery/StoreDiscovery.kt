package com.moostafia.pricefinder.engine.discovery

import com.moostafia.pricefinder.engine.catalog.KnownRetailers
import com.moostafia.pricefinder.engine.model.GeoPoint
import com.moostafia.pricefinder.engine.model.Store
import com.moostafia.pricefinder.engine.util.Geo
import com.moostafia.pricefinder.engine.util.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.math.cos

/**
 * Finds stores around a point using free OpenStreetMap services (no key, no account).
 *
 * Primary: Nominatim search, one query per shop category plus one per known chain not yet found,
 * bounded to a box around the user. Paced at ~1 request/second per Nominatim's usage policy;
 * results are saved locally and re-scanned weekly, so this runs rarely.
 * Fallback: Overpass API (often overloaded or refusing requests, so it is no longer the main source).
 */
class StoreDiscovery {

    /** Report progress / problems to the UI. */
    var onProgress: ((String) -> Unit)? = null

    private val categories = listOf(
        "supermarket", "grocery", "greengrocer", "butcher", "farm shop", "health food",
        "department store", "pharmacy", "hardware store", "marketplace", "bakery", "wholesale"
    )
    private val nominatimHeaders = mapOf(
        "User-Agent" to "LocalPriceFinder/0.1 (Android app; on-device price comparison)",
        "Accept" to "application/json"
    )

    fun discover(center: GeoPoint, radiusKm: Double): List<Store> {
        val found = LinkedHashMap<String, Store>()
        var nominatimOk = false
        var lastError: String? = null
        try {
            discoverNominatim(center, radiusKm, found)
            nominatimOk = true
        } catch (e: Exception) {
            lastError = "Nominatim: ${e.message}"
        }
        if (found.size < 5) {
            try {
                discoverOverpass(center, radiusKm).forEach { found.putIfAbsent(it.id, it) }
            } catch (e: Exception) {
                lastError = (lastError?.let { "$it; " } ?: "") + "Overpass: ${e.message}"
            }
        }
        if (found.isEmpty() && !nominatimOk) throw IOException("Store lookup failed ($lastError)")
        return found.values.filter { Geo.distanceKm(center, it.location) <= radiusKm }
    }

    // ---------------- Nominatim ----------------

    private fun discoverNominatim(center: GeoPoint, radiusKm: Double, into: MutableMap<String, Store>) {
        val dLat = radiusKm / 111.0
        val dLon = radiusKm / (111.0 * cos(Math.toRadians(center.lat)).coerceAtLeast(0.1))
        val box = "%.4f,%.4f,%.4f,%.4f".format(java.util.Locale.ROOT,
            center.lon - dLon, center.lat + dLat, center.lon + dLon, center.lat - dLat)
        var failures = 0
        var calls = 0

        fun query(q: String) {
            if (calls > 0) Thread.sleep(1100) // usage policy: max 1 request per second
            calls++
            val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=40&bounded=1&extratags=1&addressdetails=1" +
                "&viewbox=$box&q=" + Http.encode(q)
            val r = try { Http.get(url, nominatimHeaders, 20_000) } catch (e: Exception) { failures++; return }
            if (r.code != 200 || !r.body.trimStart().startsWith("[")) { failures++; return }
            parseNominatim(JSONArray(r.body)).forEach { into.putIfAbsent(it.id, it) }
        }

        categories.forEachIndexed { i, c ->
            onProgress?.invoke("Finding stores near you (${i + 1}/${categories.size + 1})…")
            query(c)
        }
        // Make sure every chain with an online catalog is found, even if the category lists were capped.
        val haveChains = into.values.map { it.chainKey }.toSet()
        val missing = KnownRetailers.all.filter { it.searchUrl != null && it.key !in haveChains }
        onProgress?.invoke("Checking for chain stores nearby…")
        missing.forEach { query(it.displayName) }
        if (calls > 0 && failures == calls) throw IOException("all $calls requests failed")
    }

    private fun parseNominatim(arr: JSONArray): List<Store> {
        val out = ArrayList<Store>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cls = o.optString("category")
            if (cls !in setOf("shop", "amenity")) continue
            val type = o.optString("type")
            if (cls == "amenity" && type !in setOf("pharmacy", "marketplace")) continue
            val name = o.optString("name").trim()
            if (name.isEmpty()) continue
            val lat = o.optString("lat").toDoubleOrNull() ?: continue
            val lon = o.optString("lon").toDoubleOrNull() ?: continue
            val extra = o.optJSONObject("extratags")
            val addr = o.optJSONObject("address")
            val website = listOf("website", "contact:website", "url").firstNotNullOfOrNull { k ->
                extra?.optString(k)?.ifEmpty { null }
            }
            val brand = extra?.optString("brand")?.ifEmpty { null }
            val street = listOfNotNull(addr?.optString("house_number")?.ifEmpty { null }, addr?.optString("road")?.ifEmpty { null })
                .joinToString(" ").ifEmpty { null }
            val city = addr?.let { a -> listOf("city", "town", "village", "municipality").firstNotNullOfOrNull { a.optString(it).ifEmpty { null } } }
            out += Store(
                id = "osm:${o.optString("osm_type")}/${o.opt("osm_id")}",
                name = name, brand = brand,
                chainKey = KnownRetailers.chainKeyFor(name, brand, website),
                location = GeoPoint(lat, lon),
                address = listOfNotNull(street, city).joinToString(", ").ifEmpty { null },
                website = website, distanceKm = 0.0, category = type.ifEmpty { null }
            )
        }
        return out
    }

    // ---------------- Overpass (fallback) ----------------

    private val overpassEndpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter"
    )
    private val shopTypes = listOf(
        "supermarket", "greengrocer", "grocery", "department_store", "wholesale", "butcher", "deli",
        "health_food", "farm", "general", "chemist", "bakery", "seafood", "organic", "hardware"
    )

    private fun discoverOverpass(center: GeoPoint, radiusKm: Double): List<Store> {
        // Bounding box is much cheaper for the server than around:, distance is filtered afterwards.
        val dLat = radiusKm / 111.0
        val dLon = radiusKm / (111.0 * cos(Math.toRadians(center.lat)).coerceAtLeast(0.1))
        val bbox = "%.4f,%.4f,%.4f,%.4f".format(java.util.Locale.ROOT,
            center.lat - dLat, center.lon - dLon, center.lat + dLat, center.lon + dLon)
        val q = """
            [out:json][timeout:40][bbox:$bbox];
            ( nwr["shop"~"^(${shopTypes.joinToString("|")})$"]["name"]; nwr["amenity"="marketplace"]["name"]; );
            out center tags;
        """.trimIndent()
        var lastError: Exception? = null
        for (ep in overpassEndpoints) {
            try {
                val resp = Http.post(ep, "data=" + Http.encode(q), "application/x-www-form-urlencoded",
                    mapOf("User-Agent" to "LocalPriceFinder/0.1 (Android app)"), timeoutMs = 45_000)
                if (resp.code == 200 && resp.body.trimStart().startsWith("{")) {
                    val json = JSONObject(resp.body)
                    val remark = json.optString("remark")
                    if (remark.contains("error", ignoreCase = true)) { lastError = IOException(remark.take(120)); continue }
                    return parseOverpass(json)
                }
                lastError = IOException("HTTP ${resp.code}")
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IOException(lastError?.message ?: "unavailable", lastError)
    }

    private fun parseOverpass(json: JSONObject): List<Store> {
        val els = json.optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<Store>(els.length())
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: continue
            val name = tags.optString("name").trim()
            if (name.isEmpty()) continue
            val c = e.optJSONObject("center")
            val lat = if (e.has("lat")) e.getDouble("lat") else c?.optDouble("lat") ?: continue
            val lon = if (e.has("lon")) e.getDouble("lon") else c?.optDouble("lon") ?: continue
            val brand = tags.optString("brand").ifEmpty { null }
            val website = listOf("website", "contact:website", "url").firstNotNullOfOrNull { k -> tags.optString(k).ifEmpty { null } }
            val addr = listOfNotNull(
                listOfNotNull(tags.optString("addr:housenumber").ifEmpty { null }, tags.optString("addr:street").ifEmpty { null })
                    .joinToString(" ").ifEmpty { null },
                tags.optString("addr:city").ifEmpty { null }
            ).joinToString(", ").ifEmpty { null }
            out += Store(
                id = "osm:${e.getString("type")}/${e.get("id")}", name = name, brand = brand,
                chainKey = KnownRetailers.chainKeyFor(name, brand, website),
                location = GeoPoint(lat, lon), address = addr, website = website, distanceKm = 0.0,
                category = tags.optString("shop").ifEmpty { tags.optString("amenity").ifEmpty { null } }
            )
        }
        return out
    }
}
