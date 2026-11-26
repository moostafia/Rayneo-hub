package com.moostafia.pricefinder.engine

import android.content.Context
import com.moostafia.pricefinder.engine.ai.AiClient
import com.moostafia.pricefinder.engine.ai.AiConfig
import com.moostafia.pricefinder.engine.browser.WebPagePool
import com.moostafia.pricefinder.engine.catalog.CatalogResolver
import com.moostafia.pricefinder.engine.catalog.KnownRetailers
import com.moostafia.pricefinder.engine.data.PriceDatabase
import com.moostafia.pricefinder.engine.discovery.StoreDiscovery
import com.moostafia.pricefinder.engine.extract.QueryInterpreter
import com.moostafia.pricefinder.engine.extract.Relevance
import com.moostafia.pricefinder.engine.extract.ResultBuilder
import com.moostafia.pricefinder.engine.model.*
import com.moostafia.pricefinder.engine.util.Diag
import com.moostafia.pricefinder.engine.util.Geo
import com.moostafia.pricefinder.engine.util.RobotsPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The reusable price-search engine. UI-independent: give it a spoken/typed request and a location,
 * collect the Flow of [SearchEvent]s. Designed to be reused by a future camera / smart-glasses assistant.
 */
class PriceSearchEngine(context: Context) {

    data class Options(
        val radiusKm: Double = 60.0,
        val concurrency: Int = 3,
        val ai: AiConfig? = null,
        val respectRobotsTxt: Boolean = false,
        val cacheMaxAgeMs: Long = 6L * 3600 * 1000,
        val storeRescanMs: Long = 7L * 24 * 3600 * 1000,
        /** How many independent (non-chain) stores to check per search. */
        val maxIndependentStores: Int = 8,
        val useCache: Boolean = true,
        /** Chain keys to leave out of this search, e.g. the store the shopper is standing in. */
        val excludeChainKeys: Set<String> = emptySet()
    )

    private val appContext = context.applicationContext
    val db = PriceDatabase(appContext)
    private val discovery = StoreDiscovery()
    val catalogs = CatalogResolver(db)
    private val robots = RobotsPolicy()
    private var pool: WebPagePool? = null

    private fun poolFor(size: Int): WebPagePool {
        val p = pool
        if (p != null && p.size == size.coerceIn(1, 5)) return p
        p?.destroy()
        return WebPagePool(appContext, size).also { pool = it }
    }

    /** Interpret a spoken or typed request into a product search term. */
    suspend fun interpret(raw: String, ai: AiConfig?): Pair<String, Boolean> = withContext(Dispatchers.IO) {
        if (ai != null && ai.enabled) AiClient(ai).interpretQuery(raw)?.let { return@withContext it to true }
        QueryInterpreter.interpret(raw) to false
    }

    private data class Group(val chainKey: String, val name: String, val branches: List<Store>) {
        /** Null when stores couldn't be looked up and the chain is searched anyway. */
        val nearest: Store? get() = branches.minByOrNull { it.distanceKm }
    }

    fun search(rawQuery: String, center: GeoPoint, opt: Options): Flow<SearchEvent> = channelFlow {
        try {
            val (query, usedAi) = interpret(rawQuery, opt.ai)
            Diag.log("=== search \"$rawQuery\" -> \"$query\" (AI=$usedAi) at ${center.lat},${center.lon} r=${opt.radiusKm}km")
            send(SearchEvent.Interpreted(query, usedAi))

            val (stores, lookupError) = loadStores(center, opt) { msg -> trySend(SearchEvent.Status(msg)) }
            var groups = stores.groupBy { it.chainKey }.map { (k, list) ->
                Group(k, KnownRetailers.byKey(k)?.displayName ?: list.first().brand ?: list.first().name, list)
            }
            if (groups.none { KnownRetailers.byKey(it.chainKey)?.searchUrl != null }) {
                // Store lookup failed or found no chains: still search the big chains' online catalogs
                // (their online prices don't depend on knowing the branch address).
                val reason = lookupError ?: "no chain stores found in ${opt.radiusKm.toInt()} km"
                send(SearchEvent.Status("Couldn't list nearby stores ($reason). Searching major chains' online catalogs instead…"))
                groups = groups + KnownRetailers.all.filter { it.searchUrl != null }
                    .map { Group(it.key, it.displayName, emptyList()) }
            }

            val known = groups.filter { KnownRetailers.byKey(it.chainKey) != null }.sortedBy { it.nearest?.distanceKm ?: 9999.0 }
            val grocery = setOf("supermarket", "greengrocer", "grocery", "farm", "health_food", "organic", "butcher",
                "seafood", "deli", "marketplace", "food", "wholesale", "general", "department_store")
            val independents = groups.filter { KnownRetailers.byKey(it.chainKey) == null }
                .sortedWith(compareBy({ it.nearest?.category !in grocery }, { it.nearest?.distanceKm ?: 9999.0 }))
            // Leave out any chain the caller excluded (e.g. the store the shopper is standing in).
            val excluded = (known + independents).filter { it.chainKey in opt.excludeChainKeys }
            val eligibleKnown = known.filter { it.chainKey !in opt.excludeChainKeys }
            val eligibleIndependents = independents.filter { it.chainKey !in opt.excludeChainKeys }
            val toSearch = eligibleKnown + eligibleIndependents.take(opt.maxIndependentStores)
            val skipped = eligibleIndependents.drop(opt.maxIndependentStores)

            val states = toSearch.map {
                StoreSearchState(it.chainKey, it.name, it.nearest?.name, it.nearest?.distanceKm, StoreSearchStatus.QUEUED)
            } + skipped.map {
                StoreSearchState(it.chainKey, it.name, it.nearest?.name, it.nearest?.distanceKm, StoreSearchStatus.NO_CATALOG,
                    "Not checked this time (more than ${opt.maxIndependentStores} independent stores nearby)", inSearch = false)
            } + excluded.map {
                StoreSearchState(it.chainKey, it.name, it.nearest?.name, it.nearest?.distanceKm, StoreSearchStatus.NO_CATALOG,
                    "Skipped - you're shopping here", inSearch = false)
            }
            send(SearchEvent.StoresFound(states))
            send(SearchEvent.Status("Searching ${toSearch.size} stores…"))

            val webPool = poolFor(opt.concurrency)
            val gate = Semaphore(webPool.size)
            var total = 0
            var searched = 0
            val lock = Any()
            coroutineScope {
                for (g in toSearch) launch {
                    gate.withPermit {
                        val t0 = System.currentTimeMillis()
                        // Hard limit per store: one slow or broken site can never hold up the rest.
                        val n = withTimeoutOrNull(STORE_TIMEOUT_MS) {
                            try {
                                searchGroup(this@channelFlow, g, query, center, opt, webPool)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Diag.log("${g.name}: ERROR ${e}")
                                send(SearchEvent.StoreUpdate(StoreSearchState(g.chainKey, g.name, g.nearest?.name,
                                    g.nearest?.distanceKm, StoreSearchStatus.PAGE_ERROR, "Error: ${e.message}")))
                                0
                            }
                        }
                        if (n == null) {
                            Diag.log("${g.name}: TIMED OUT")
                            send(SearchEvent.StoreUpdate(StoreSearchState(g.chainKey, g.name, g.nearest?.name,
                                g.nearest?.distanceKm, StoreSearchStatus.PAGE_ERROR, "Timed out")))
                        }
                        Diag.log("${g.name}: done in ${System.currentTimeMillis() - t0} ms, ${n ?: 0} results")
                        synchronized(lock) { total += n ?: 0; searched++ }
                    }
                }
            }
            Diag.log("=== finished: $total results from $searched stores")
            send(SearchEvent.Finished(total, searched))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            send(SearchEvent.Failed(e.message ?: e.toString()))
        }
    }.flowOn(Dispatchers.Default)

    /** Returns stores within the radius plus a lookup error message (if the online lookup failed). */
    private suspend fun loadStores(
        center: GeoPoint, opt: Options, progress: (String) -> Unit
    ): Pair<List<Store>, String?> = withContext(Dispatchers.IO) {
        var error: String? = null
        if (!db.isAreaCovered(center, opt.radiusKm, opt.storeRescanMs) || db.allStores().isEmpty()) {
            try {
                discovery.onProgress = progress
                val found = discovery.discover(center, opt.radiusKm)
                db.upsertStores(found)
                // Only remember the area as scanned if the scan actually returned stores.
                if (found.isNotEmpty()) db.markAreaScanned(center, opt.radiusKm)
            } catch (e: Exception) {
                error = e.message ?: "store lookup failed" // fall back to previously saved stores
            } finally {
                discovery.onProgress = null
            }
        }
        val list = db.allStores()
            .map { it.copy(distanceKm = Geo.distanceKm(center, it.location)) }
            .filter { it.distanceKm <= opt.radiusKm }
        list to error
    }

    /** Searches one retailer. Returns the number of results. */
    private suspend fun searchGroup(
        out: ProducerScope<SearchEvent>, g: Group, query: String, center: GeoPoint, opt: Options, webPool: WebPagePool
    ): Int {
        val nearest = g.nearest
        fun state(s: StoreSearchStatus, msg: String? = null, url: String? = null, n: Int = 0) =
            StoreSearchState(g.chainKey, g.name, nearest?.name, nearest?.distanceKm, s, msg, url, n)

        out.send(SearchEvent.StoreUpdate(state(StoreSearchStatus.SEARCHING)))

        val catalog = withContext(Dispatchers.IO) {
            try { catalogs.resolve(g.chainKey, g.name, g.branches) } catch (e: Exception) { null }
        }
        val template = catalog?.searchUrlTemplate
        if (catalog == null || template == null) {
            out.send(SearchEvent.StoreUpdate(state(StoreSearchStatus.NO_CATALOG, catalog?.note ?: "No online catalog found")))
            return 0
        }

        // Retailers with branch ids in the URL: use the branch nearest the user.
        var scope = if (nearest == null) PriceScope.MAY_VARY_BY_BRANCH else catalog.scope
        var branchLabel: String? = null
        var url = catalogs.buildUrl(template, query)
        if (template.contains("{store}")) {
            val b = KnownRetailers.nearestBranch(g.chainKey, center)
            if (b == null) {
                out.send(SearchEvent.StoreUpdate(state(StoreSearchStatus.NO_CATALOG, "No branch id known")))
                return 0
            }
            url = url.replace("{store}", b.branch.id)
            branchLabel = b.branch.label
            if (b.distanceKm > 25) scope = PriceScope.MAY_VARY_BY_BRANCH
        } else if (catalog.branchConfirmed) {
            scope = PriceScope.VERIFIED_LOCAL
        }

        val cacheKey = g.chainKey + (branchLabel?.let { "#$it" } ?: "")
        if (opt.useCache) {
            withContext(Dispatchers.IO) { db.cachedResults(query, cacheKey, opt.cacheMaxAgeMs) }?.let { cached ->
                val withDist = cached.map { it.copy(distanceKm = nearest?.distanceKm) }
                out.send(SearchEvent.Results(g.chainKey, withDist))
                out.send(SearchEvent.StoreUpdate(state(
                    if (withDist.isEmpty()) StoreSearchStatus.NO_MATCHES else StoreSearchStatus.FOUND,
                    "From recent search", url, withDist.size)))
                return withDist.size
            }
        }

        if (opt.respectRobotsTxt && !withContext(Dispatchers.IO) { robots.isAllowed(url) }) {
            out.send(SearchEvent.StoreUpdate(state(StoreSearchStatus.ROBOTS_DISALLOWED, "Site's robots.txt disallows search pages", url)))
            return 0
        }

        Diag.log("${g.name}: loading $url")
        val snap = webPool.fetch(url)
        Diag.log("${g.name}: page items=${snap.itemCount} blocked=${snap.blocked} needsStore=${snap.needsStore} error=${snap.loadError}")
        val ctx = ResultBuilder.Context(query, g.chainKey, g.name, scope, nearest?.distanceKm, branchLabel)
        var results = ResultBuilder.fromSnapshot(snap, ctx)
        // AI reading only when the page plausibly lists the product with prices (saves API calls and time).
        val pageMentions = Relevance.queryTerms(query).all { snap.textSample.lowercase().contains(it) } &&
            snap.textSample.contains('$')
        if (results.isEmpty() && snap.loadError == null && !snap.blocked && pageMentions && opt.ai?.enabled == true) {
            results = withContext(Dispatchers.IO) { ResultBuilder.fromAi(AiClient(opt.ai), snap, ctx) }
        }

        // Let the AI (if set) decide which results are the item itself vs related vs unrelated.
        if (results.isNotEmpty() && opt.ai?.enabled == true) {
            val labels = withContext(Dispatchers.IO) { AiClient(opt.ai).classify(query, results.map { it.productName }) }
            if (labels.isNotEmpty()) {
                results = ResultBuilder.applyAiLabels(results, labels)
                Diag.log("${g.name}: AI labels ${labels.values.groupingBy { it }.eachCount()}")
            }
        }
        val unpriced = ResultBuilder.unpricedListings(snap, query, results)

        val pageBroken = snap.loadError != null &&
            (snap.loadError.startsWith("HTTP 404") || snap.loadError.startsWith("HTTP 410") || !snap.loadError.startsWith("HTTP"))
        withContext(Dispatchers.IO) { db.recordCatalogOutcome(g.chainKey, ok = !pageBroken) }

        val status = when {
            results.isNotEmpty() -> StoreSearchStatus.FOUND
            snap.blocked -> StoreSearchStatus.BLOCKED
            snap.loginWall -> StoreSearchStatus.NEEDS_LOGIN
            snap.loadError != null -> StoreSearchStatus.PAGE_ERROR
            snap.needsStore && snap.itemCount == 0 -> StoreSearchStatus.NEEDS_STORE_SELECTION
            else -> StoreSearchStatus.NO_MATCHES
        }
        val msg = when (status) {
            StoreSearchStatus.BLOCKED -> "Site asked for a human check - open it to search manually"
            StoreSearchStatus.NEEDS_LOGIN -> "Prices need sign-in"
            StoreSearchStatus.NEEDS_STORE_SELECTION -> "Pick your store in the store browser, then search again"
            StoreSearchStatus.PAGE_ERROR -> "Page failed to load (${snap.loadError})"
            StoreSearchStatus.NO_MATCHES -> if (snap.itemCount > 0) "No matching products with prices" else "No products found"
            else -> catalog.note?.takeIf { scope == PriceScope.MAY_VARY_BY_BRANCH }
        }.let { m ->
            if (unpriced.isEmpty()) m
            else listOfNotNull("Listed without an online price: " + unpriced.joinToString("; "), m).joinToString(". ")
        }
        Diag.log("${g.name}: ${status.name} ${results.size} results" + (if (unpriced.isNotEmpty()) ", unpriced: $unpriced" else ""))
        if (status == StoreSearchStatus.FOUND || status == StoreSearchStatus.NO_MATCHES) {
            withContext(Dispatchers.IO) { db.cacheResults(query, cacheKey, results) }
        }
        if (results.isNotEmpty()) out.send(SearchEvent.Results(g.chainKey, results))
        out.send(SearchEvent.StoreUpdate(state(status, msg, url, results.size)))
        return results.size
    }

    /** Called after the user picks a branch in the in-app store browser. */
    fun setBranchConfirmed(chainKey: String, confirmed: Boolean) {
        db.getCatalog(chainKey)?.let { db.saveCatalog(it.copy(branchConfirmed = confirmed)) }
        db.clearResultCache()
    }

    fun shutdown() { pool?.destroy(); pool = null }

    companion object {
        const val TAG = "PriceFinder"
        const val STORE_TIMEOUT_MS = 75_000L
    }
}
