package com.moostafia.pricefinder.engine.model

/** A geographic point. */
data class GeoPoint(val lat: Double, val lon: Double)

/** How trustworthy a price is for the user's actual location. */
enum class PriceScope {
    /** Price came from a page tied to a specific nearby branch. */
    VERIFIED_LOCAL,
    /** Price came from a chain-wide / default-store page; the local branch may differ. */
    MAY_VARY_BY_BRANCH
}

/** A physical store found near the user. */
data class Store(
    val id: String,              // stable id, e.g. "osm:node/123"
    val name: String,
    val brand: String?,
    val chainKey: String,        // groups branches of the same retailer
    val location: GeoPoint,
    val address: String?,
    val website: String?,
    val distanceKm: Double,
    val category: String? = null   // OSM shop type, e.g. "supermarket", "convenience"
)

/** Where and how to search a retailer's online catalog. */
data class Catalog(
    val chainKey: String,
    val displayName: String,
    /** URL with {q} placeholder for the URL-encoded query. Null = no searchable catalog known. */
    val searchUrlTemplate: String?,
    val scope: PriceScope,
    val source: CatalogSource,
    val failCount: Int = 0,
    val lastCheckedMillis: Long = 0L,
    val note: String? = null,
    /** User picked their branch in the in-app store browser, so cookie-based prices are local. */
    val branchConfirmed: Boolean = false
)

enum class CatalogSource { BUILT_IN, DISCOVERED, USER }

/** One product price found on a store page. Prices are never invented: null means not shown. */
data class PriceResult(
    val chainKey: String,
    val storeName: String,
    val productName: String,
    val price: Double,              // the price the shopper pays now (sale price if on sale)
    val regularPrice: Double?,      // shown only when a distinct regular/was price was on the page
    val onSale: Boolean,
    val quantityText: String?,      // e.g. "1.36 kg", "12 x 355 mL", "per lb"
    val unitPrice: UnitPrice?,      // normalized comparable price
    val url: String,
    val scope: PriceScope,
    val distanceKm: Double?,
    val extractedBy: String,         // "json-ld", "page", "ai"
    /** Matches the words but is probably a product made from it (e.g. peach yogurt for "peaches"). */
    val related: Boolean = false,
    val branchLabel: String? = null,
    /** 0 = the item itself (shown first), 1 = probably the item, 2 = related product. */
    val matchRank: Int = 1
)

data class UnitPrice(val value: Double, val unit: String) {
    /** e.g. "$4.39 / kg" */
    fun label(): String = "$" + String.format(java.util.Locale.CANADA, "%.2f", value) + " / " + unit
}

/** Outcome of searching one retailer. */
enum class StoreSearchStatus {
    QUEUED, SEARCHING, FOUND, NO_MATCHES, NO_CATALOG, NEEDS_STORE_SELECTION,
    NEEDS_LOGIN, BLOCKED, ROBOTS_DISALLOWED, PAGE_ERROR
}

data class StoreSearchState(
    val chainKey: String,
    val storeName: String,
    val nearestBranch: String?,
    val distanceKm: Double?,
    val status: StoreSearchStatus,
    val message: String? = null,
    val searchUrl: String? = null,
    val resultCount: Int = 0,
    /** False for stores listed but not searched this time (no online prices / over the limit). */
    val inSearch: Boolean = true
)

/** Streamed to the UI while a search runs. */
sealed class SearchEvent {
    data class Interpreted(val productQuery: String, val usedAi: Boolean) : SearchEvent()
    data class Status(val text: String) : SearchEvent()
    data class StoresFound(val stores: List<StoreSearchState>) : SearchEvent()
    data class StoreUpdate(val state: StoreSearchState) : SearchEvent()
    data class Results(val chainKey: String, val results: List<PriceResult>) : SearchEvent()
    data class Finished(val totalResults: Int, val storesSearched: Int) : SearchEvent()
    data class Failed(val message: String) : SearchEvent()
}
