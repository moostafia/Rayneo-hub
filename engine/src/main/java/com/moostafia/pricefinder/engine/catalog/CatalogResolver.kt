package com.moostafia.pricefinder.engine.catalog

import com.moostafia.pricefinder.engine.data.PriceDatabase
import com.moostafia.pricefinder.engine.model.*
import com.moostafia.pricefinder.engine.util.Http
import java.net.URI
import java.net.URLDecoder

/**
 * Finds (once) and remembers the catalog search URL for each retailer.
 * Order: saved catalog -> built-in retailer list -> store's own website -> general web search.
 * Broken catalogs (repeated failures) are re-discovered automatically.
 */
class CatalogResolver(private val db: PriceDatabase) {

    companion object {
        const val MAX_FAILS = 3
        private const val NOT_FOUND_RETRY_MS = 14L * 24 * 3600 * 1000
        private val skipDomains = listOf(
            "facebook.com", "instagram.com", "yelp.", "google.", "tripadvisor.", "yellowpages.", "411.ca",
            "mapquest.", "foursquare.", "twitter.com", "x.com", "linkedin.", "wikipedia.", "duckduckgo.",
            "bing.com", "canada411", "waze.", "apple.com", "opentable.", "doordash.", "ubereats.",
            "skipthedishes.", "instacart.", "flipp.", "reddit.", "tiktok.", "youtube.", "indeed.", "glassdoor.",
            "allbiz.", "enjoyvancouverisland.", "bcfarmsandfood.", "yelp.", "cylex", "hotfrog", "brownbook",
            "tourism", "travel", "visit", "directory", "pages.", "nextdoor.", "bbb.org", "zomato.", "restaurantguru."
        )
        private val genericWords = setOf(
            "market", "markets", "farm", "farms", "foods", "food", "store", "stores", "shop", "grocery", "groceries",
            "the", "and", "supermarket", "mart", "co", "ltd", "inc", "fresh", "organic", "family", "farmers", "oriental",
            "pharmacy", "supply", "supplies", "feed", "pet", "urban", "local", "island", "bc"
        )

        /** A web-search hit is only trusted if its domain contains a distinctive word of the store's name. */
        fun domainMatchesName(url: String, storeName: String): Boolean {
            val host = try { java.net.URI(url).host?.lowercase() ?: return false } catch (e: Exception) { return false }
            val tokens = storeName.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 4 && it !in genericWords }
            val compact = storeName.lowercase().replace(Regex("[^a-z0-9]"), "")
            return tokens.any { host.contains(it) } || (compact.length >= 6 && host.contains(compact.take(8)))
        }
    }

    /** Returns a catalog (possibly with a null template = "no searchable catalog"). */
    fun resolve(chainKey: String, displayName: String, branches: List<Store>, forceRepair: Boolean = false): Catalog {
        val saved = db.getCatalog(chainKey)
        val known = KnownRetailers.byKey(chainKey)

        if (saved != null && !forceRepair) {
            val healthy = saved.failCount < MAX_FAILS
            if (saved.source == CatalogSource.USER) return saved
            if (saved.searchUrlTemplate != null && healthy) return saved
            if (saved.searchUrlTemplate == null &&
                System.currentTimeMillis() - saved.lastCheckedMillis < NOT_FOUND_RETRY_MS) return saved
        }

        if (known != null && (saved == null || saved.source == CatalogSource.BUILT_IN)) {
            // Built-in retailers: always use the template shipped with the app (it may have been updated),
            // keeping the failure counter so the UI can flag a broken link.
            val c = Catalog(chainKey, known.displayName, known.searchUrl, known.scope, CatalogSource.BUILT_IN,
                failCount = if (forceRepair) 0 else saved?.failCount ?: 0,
                lastCheckedMillis = System.currentTimeMillis(), note = known.note,
                branchConfirmed = saved?.branchConfirmed ?: false)
            db.saveCatalog(c)
            return c
        }

        // Discover: own website first, then a general web search.
        val city = branches.firstNotNullOfOrNull { it.address?.substringAfterLast(", ", "")?.ifBlank { null } } ?: ""
        val websites = branches.mapNotNull { it.website }.distinct().toMutableList()
        if (websites.isEmpty() || forceRepair) {
            websites += webSearchSites("$displayName $city").filter { domainMatchesName(it, displayName) }
        }

        for (site in websites.take(4)) {
            val template = try { findSearchTemplate(site) } catch (e: Exception) { null }
            if (template != null) {
                val c = Catalog(chainKey, displayName, template, PriceScope.VERIFIED_LOCAL, CatalogSource.DISCOVERED,
                    lastCheckedMillis = System.currentTimeMillis(), note = "Found from $site")
                db.saveCatalog(c)
                return c
            }
        }
        val none = Catalog(chainKey, displayName, null, PriceScope.VERIFIED_LOCAL, CatalogSource.DISCOVERED,
            lastCheckedMillis = System.currentTimeMillis(),
            note = if (websites.isEmpty()) "No website found" else "Website has no searchable online catalog")
        db.saveCatalog(none)
        return none
    }

    /** General web search (DuckDuckGo HTML endpoint). Returns candidate homepages. */
    fun webSearchSites(query: String): List<String> {
        val resp = try {
            Http.get("https://html.duckduckgo.com/html/?q=" + Http.encode(query))
        } catch (e: Exception) { return emptyList() }
        if (resp.code != 200) return emptyList()
        val hrefs = Regex("""class="result__a"[^>]*href="([^"]+)"|href="([^"]+)"[^>]*class="result__a"""")
            .findAll(resp.body).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
        return hrefs.mapNotNull { h ->
            val real = Regex("""uddg=([^&]+)""").find(h)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }
                ?: h.takeIf { it.startsWith("http") }
            real?.takeIf { u -> skipDomains.none { u.contains(it) } }
        }.map { origin(it) }.distinct().take(4)
    }

    private fun origin(url: String): String = try {
        val u = URI(url); "${u.scheme}://${u.host}"
    } catch (e: Exception) { url }

    /** Look at a website's HTML and work out how its product search URL is formed. */
    fun findSearchTemplate(site: String, depth: Int = 0): String? {
        val resp = Http.get(site)
        if (resp.code >= 400) return null
        val html = resp.body
        val base = resp.finalUrl
        val org = origin(base)

        if (html.contains("cdn.shopify.com") || html.contains("Shopify.theme")) return "$org/search?q={q}&type=product"
        if (html.contains("woocommerce", ignoreCase = true)) return "$org/?s={q}&post_type=product"

        // Generic GET search form with a recognisable text field.
        val forms = Regex("""<form\b([^>]*)>(.*?)</form>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(html)
        for (f in forms) {
            val attrs = f.groupValues[1]
            if (Regex("""method\s*=\s*["']?post""", RegexOption.IGNORE_CASE).containsMatchIn(attrs)) continue
            val inputs = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(f.groupValues[2]).map { it.value }.toList()
            val field = inputs.firstOrNull { inp ->
                Regex("""type\s*=\s*["']?search""", RegexOption.IGNORE_CASE).containsMatchIn(inp) ||
                    Regex("""name\s*=\s*["'](q|s|k|query|search|keyword|keywords|text|term|searchterm|search_query)["']""", RegexOption.IGNORE_CASE).containsMatchIn(inp)
            } ?: continue
            val name = Regex("""name\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(field)?.groupValues?.get(1) ?: continue
            val action = Regex("""action\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.get(1).orEmpty()
            val abs = try { URI(base).resolve(action.ifEmpty { base }).toString() } catch (e: Exception) { continue }
            val hidden = inputs.filter { Regex("""type\s*=\s*["']?hidden""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .mapNotNull { h ->
                    val n = Regex("""name\s*=\s*["']([^"']+)["']""").find(h)?.groupValues?.get(1) ?: return@mapNotNull null
                    val v = Regex("""value\s*=\s*["']([^"']*)["']""").find(h)?.groupValues?.get(1).orEmpty()
                    "$n=" + Http.encode(v)
                }
            val sep = if (abs.contains("?")) "&" else "?"
            return abs + sep + (hidden + "$name={q}").joinToString("&")
        }

        // Follow one "shop online" link (many small stores host their shop elsewhere).
        if (depth == 0) {
            val shopLink = Regex("""<a\b[^>]*href=["']([^"'#]+)["'][^>]*>([^<]{0,60})</a>""", RegexOption.IGNORE_CASE)
                .findAll(html).firstOrNull { m ->
                    val t = m.groupValues[2].lowercase()
                    t.contains("shop online") || t.contains("order online") || t.contains("online store") ||
                        t == "shop" || t.contains("shop now")
                }?.groupValues?.get(1)
            if (shopLink != null) {
                val abs = try { URI(base).resolve(shopLink).toString() } catch (e: Exception) { null }
                if (abs != null) return try { findSearchTemplate(abs, 1) } catch (e: Exception) { null }
            }
        }
        return null
    }

    fun buildUrl(template: String, query: String): String = template.replace("{q}", Http.encode(query))
}
