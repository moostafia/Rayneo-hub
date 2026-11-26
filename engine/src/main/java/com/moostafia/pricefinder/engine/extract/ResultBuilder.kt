package com.moostafia.pricefinder.engine.extract

import com.moostafia.pricefinder.engine.ai.AiClient
import com.moostafia.pricefinder.engine.browser.PageSnapshot
import com.moostafia.pricefinder.engine.model.PriceResult
import com.moostafia.pricefinder.engine.model.PriceScope

/** Turns what was seen on a page into price results. Never fills in a price that wasn't shown. */
object ResultBuilder {

    data class Context(
        val query: String, val chainKey: String, val storeName: String, val scope: PriceScope,
        val distanceKm: Double?, val branchLabel: String?
    )

    fun fromSnapshot(snap: PageSnapshot, ctx: Context): List<PriceResult> {
        val out = mutableListOf<PriceResult>()

        for (sp in snap.structured) {
            val match = Relevance.match(ctx.query, sp.name)
            if (match == Relevance.Match.NONE) continue
            if (sp.currency.isNotEmpty() && sp.currency != "CAD") continue
            val priceText = if (sp.price.contains("$")) sp.price else "$" + sp.price
            val cp = PriceParsing.interpretCard(sp.name, "$priceText ${sp.size}", emptyList()) ?: continue
            out += build(ctx, sp.name, cp, sp.url.ifEmpty { snap.url }, "json-ld", match)
        }

        for (card in snap.cards) {
            val name = card.name.replace(Regex("(?i)open product description"), "").trim()
            if (name.isEmpty()) continue
            val match = Relevance.match(ctx.query, name)
            if (match == Relevance.Match.NONE) continue
            if (Regex("""warehouse only|in-store only|out of stock|unavailable""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(card.text) && PriceParsing.tokens(card.text).isEmpty()) continue
            val cp = PriceParsing.interpretCard(name, card.text, card.struck) ?: continue
            out += build(ctx, name, cp, card.href.ifEmpty { snap.url }, "page", match)
        }
        return dedupe(out)
    }

    /** AI fallback: each price must literally appear in the page text or it is dropped. */
    fun fromAi(ai: AiClient, snap: PageSnapshot, ctx: Context): List<PriceResult> {
        if (snap.textSample.isBlank()) return emptyList()
        val pageNorm = snap.textSample.replace(Regex("\\s+"), "")
        val items = try { ai.extractProducts(ctx.query, snap.textSample) } catch (e: Exception) { return emptyList() }
        val out = mutableListOf<PriceResult>()
        for (it in items) {
            if (!pageNorm.contains(it.priceText.replace(Regex("\\s+"), ""))) continue
            if (it.regularPriceText != null && !pageNorm.contains(it.regularPriceText.replace(Regex("\\s+"), ""))) continue
            val match = Relevance.match(ctx.query, it.name)
            if (match == Relevance.Match.NONE) continue
            val text = listOfNotNull(it.priceText, it.regularPriceText?.let { r -> "was $r" }, it.sizeText).joinToString(" ")
            val cp = PriceParsing.interpretCard(it.name, text, emptyList()) ?: continue
            out += build(ctx, it.name, cp, snap.url, "ai", match)
        }
        return dedupe(out)
    }

    private fun build(ctx: Context, name: String, cp: PriceParsing.CardPrice, url: String, by: String, match: Relevance.Match) =
        PriceResult(
            chainKey = ctx.chainKey, storeName = ctx.storeName, productName = name.take(160),
            price = cp.price, regularPrice = cp.regularPrice, onSale = cp.onSale,
            quantityText = cp.quantityText, unitPrice = cp.unitPrice, url = url, scope = ctx.scope,
            distanceKm = ctx.distanceKm, extractedBy = by, related = match == Relevance.Match.RELATED,
            branchLabel = ctx.branchLabel, matchRank = match.rank
        )

    private fun dedupe(list: List<PriceResult>): List<PriceResult> =
        list.distinctBy { it.productName.lowercase() + "|" + it.price }

    /** The item itself first, then cheapest first. byUnit = compare by normalized unit price where available. */
    fun sort(list: List<PriceResult>, byUnit: Boolean): List<PriceResult> =
        if (!byUnit) list.sortedWith(compareBy({ it.matchRank }, { it.price }))
        else list.sortedWith(compareBy<PriceResult>({ it.matchRank }, { it.unitPrice == null }, { it.unitPrice?.unit ?: "" },
            { it.unitPrice?.value ?: it.price }))

    /** Apply AI labels ("item" / "related" / "other") to one store's results. Unlabelled results keep rule-based ranks. */
    fun applyAiLabels(results: List<PriceResult>, labels: Map<Int, String>): List<PriceResult> =
        results.mapIndexedNotNull { i, r ->
            when (labels[i]) {
                "item" -> r.copy(matchRank = 0, related = false)
                "related" -> r.copy(matchRank = 2, related = true)
                "other" -> null
                else -> r
            }
        }

    /** Names the page lists that are the item itself but had no price shown (e.g. Costco warehouse-only). */
    fun unpricedListings(snap: PageSnapshot, query: String, priced: List<PriceResult>): List<String> {
        fun norm(x: String) = x.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
        val pricedNorm = priced.map { norm(it.productName) }
        val q = norm(query)
        return snap.listed.asSequence()
            .map { it.replace(Regex("(?i)open product description|add to cart|add to list"), "").trim().replace(Regex("\\s+"), " ") }
            .filter { it.length in 3..150 }
            .filter { n -> val nn = norm(n); nn != q && !nn.startsWith("results for") && !nn.contains("results for") && nn.split(" ").size > q.split(" ").size }
            .filter { Relevance.match(query, it) == Relevance.Match.CORE }
            .filter { n -> val nn = norm(n); pricedNorm.none { p -> p.contains(nn) || nn.contains(p) } }
            .distinct().sortedByDescending { it.length }.toList()
            .let { all -> all.filter { n -> n.any(Char::isDigit) || all.none { o -> o != n && o.lowercase().contains(n.lowercase()) } } }
            .take(3)
    }
}
