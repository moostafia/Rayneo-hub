package com.moostafia.pricefinder.engine.catalog

import com.moostafia.pricefinder.engine.model.PriceScope
import com.moostafia.pricefinder.engine.model.GeoPoint
import com.moostafia.pricefinder.engine.util.Geo
import java.util.Locale

/**
 * Built-in retailers so the common chains work immediately without a web search.
 * Templates use {q} for the URL-encoded product query.
 * searchUrl = null means the chain has no searchable online prices (store is still listed, labelled).
 */
object KnownRetailers {

    /** A branch whose id goes into the URL ({store}). Coordinates are approximate, used only to pick the nearest. */
    data class Branch(val id: String, val label: String, val lat: Double, val lon: Double)

    data class Retailer(
        val key: String,
        val displayName: String,
        val match: Regex,
        val searchUrl: String?,
        val scope: PriceScope,
        val note: String? = null,
        val branches: List<Branch> = emptyList()
    )

    data class BranchChoice(val branch: Branch, val distanceKm: Double)

    /** For retailers with per-branch URLs: the branch nearest to [center]. */
    fun nearestBranch(key: String, center: GeoPoint): BranchChoice? =
        byKey(key)?.branches?.map { BranchChoice(it, Geo.distanceKm(center, GeoPoint(it.lat, it.lon))) }
            ?.minByOrNull { it.distanceKm }

    // Store ids verified from each retailer's own store list (Oct 2026).
    private val saveOnBranches = listOf(
        Branch("954", "Parksville", 49.3170, -124.3270),
        Branch("948", "Nanaimo Woodgrove", 49.2370, -124.0470),
        Branch("951", "Nanaimo Country Club", 49.1990, -123.9830),
        Branch("947", "Nanaimo Brooks Landing", 49.2190, -124.0200),
        Branch("909", "Port Alberni", 49.2530, -124.8000),
        Branch("2292", "Port Alberni North", 49.2700, -124.8100),
        Branch("907", "Burnaby HighGate Village", 49.2190, -122.9500)
    )
    private val qualityFoodsBranches = listOf(
        Branch("4712", "Parksville South", 49.3130, -124.3110),
        Branch("4702", "Qualicum Beach", 49.3480, -124.4430),
        Branch("4710", "Nanoose Bay", 49.2680, -124.1940),
        Branch("4700", "Errington", 49.2900, -124.3600),
        Branch("4709", "Nanaimo Bowen", 49.1880, -123.9620),
        Branch("4714", "Nanaimo Harewood", 49.1580, -123.9640),
        Branch("4705", "Courtenay", 49.6880, -124.9950),
        Branch("4708", "Comox", 49.6740, -124.9280),
        Branch("4711", "Port Alberni South", 49.2390, -124.8050)
    )

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    val all: List<Retailer> = listOf(
        Retailer("realcanadiansuperstore", "Real Canadian Superstore", rx("""real canadian superstore|^superstore$"""),
            "https://www.realcanadiansuperstore.ca/search?search-bar={q}", PriceScope.MAY_VARY_BY_BRANCH,
            "Prices shown for the site's default store unless a store is selected"),
        Retailer("nofrills", "No Frills", rx("""no ?frills"""),
            "https://www.nofrills.ca/search?search-bar={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("yourindependentgrocer", "Your Independent Grocer", rx("""your independent grocer|valu-mart|valumart"""),
            "https://www.yourindependentgrocer.ca/search?search-bar={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("saveonfoods", "Save-On-Foods", rx("""save[- ]?on[- ]?foods"""),
            "https://www.saveonfoods.com/sm/pickup/rsid/{store}/results?q={q}", PriceScope.VERIFIED_LOCAL,
            "Prices for the nearest branch", saveOnBranches),
        Retailer("thriftyfoods", "Thrifty Foods", rx("""thrifty foods|^thrifty'?s?$"""),
            "https://shop.thriftyfoods.com/search?k={q}", PriceScope.MAY_VARY_BY_BRANCH,
            "Prices for the site's selected store"),
        Retailer("qualityfoods", "Quality Foods", rx("""quality foods"""),
            "https://www.qualityfoods.com/sm/planning/rsid/{store}/results?q={q}", PriceScope.VERIFIED_LOCAL,
            "Prices for the nearest branch", qualityFoodsBranches),
        Retailer("walmart", "Walmart", rx("""walmart"""),
            "https://www.walmart.ca/en/search?q={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("costco", "Costco", rx("""costco"""),
            "https://www.costco.ca/s?keyword={q}", PriceScope.MAY_VARY_BY_BRANCH,
            "Online prices can differ from in-warehouse prices; warehouse-only items show no price"),
        Retailer("londondrugs", "London Drugs", rx("""london drugs"""),
            null, PriceScope.MAY_VARY_BY_BRANCH,
            "Site blocks automated browsing (bot protection) - open it manually"),
        Retailer("shoppersdrugmart", "Shoppers Drug Mart", rx("""shoppers drug mart|^shoppers$"""),
            "https://www.shoppersdrugmart.ca/search?text={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("countrygrocer", "Country Grocer", rx("""country grocer"""),
            null, PriceScope.MAY_VARY_BY_BRANCH, "Only an image flyer is published (no searchable prices)"),
        Retailer("canadiantire", "Canadian Tire", rx("""canadian tire"""),
            "https://www.canadiantire.ca/en/search-results.html?q={q}", PriceScope.MAY_VARY_BY_BRANCH,
            "Prices for the site's preferred store - pick yours in Store browser"),
        Retailer("safeway", "Safeway", rx("""^safeway"""),
            "https://voila.ca/search?q={q}", PriceScope.MAY_VARY_BY_BRANCH, "Sobeys/Safeway online (Voilà)"),
        Retailer("buylow", "Buy-Low Foods", rx("""buy[- ]?low"""),
            null, PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("nesters", "Nesters Market", rx("""nesters"""),
            null, PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("pharmasave", "Pharmasave", rx("""pharmasave"""),
            null, PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("dollarama", "Dollarama", rx("""dollarama"""),
            null, PriceScope.MAY_VARY_BY_BRANCH, "Dollarama does not publish online prices"),
        Retailer("homehardware", "Home Hardware", rx("""home hardware|home building centre"""),
            "https://www.homehardware.ca/en/search?q={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("petsmart", "PetSmart", rx("""petsmart"""),
            "https://www.petsmart.ca/search/?q={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("bestbuy", "Best Buy", rx("""best buy"""),
            "https://www.bestbuy.ca/en-ca/search?search={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("staples", "Staples", rx("""^staples"""),
            "https://www.staples.ca/search?query={q}", PriceScope.MAY_VARY_BY_BRANCH),
        Retailer("winners", "Winners", rx("""^winners$|homesense|marshalls"""),
            null, PriceScope.MAY_VARY_BY_BRANCH, "No online catalog"),
        Retailer("convenience-chains", "Convenience chains", rx("""7-eleven|circle k|mac's|petro-canada|esso|shell|chevron|husky|co-op gas"""),
            null, PriceScope.MAY_VARY_BY_BRANCH, "No online prices"),
    )

    fun byKey(key: String): Retailer? = all.firstOrNull { it.key == key }

    fun match(name: String, brand: String?): Retailer? =
        all.firstOrNull { r -> (brand != null && r.match.containsMatchIn(brand)) || r.match.containsMatchIn(name) }

    /** Groups branches of the same retailer under one key; independents get their own key. */
    fun chainKeyFor(name: String, brand: String?, website: String?): String {
        match(name, brand)?.let { return it.key }
        val domain = website?.let {
            Regex("""^(?:https?://)?(?:www\.)?([^/:?#]+)""").find(it.trim())?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        }
        if (domain != null) return "site:$domain"
        val norm = (brand ?: name).lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')
        return "local:$norm"
    }
}
