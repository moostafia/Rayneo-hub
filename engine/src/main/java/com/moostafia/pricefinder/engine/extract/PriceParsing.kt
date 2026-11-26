package com.moostafia.pricefinder.engine.extract

import com.moostafia.pricefinder.engine.model.UnitPrice
import java.util.Locale

/**
 * Pure-Kotlin price & quantity parsing. No Android dependencies so it can be unit tested
 * and reused by the future camera / glasses assistant.
 */
object PriceParsing {

    enum class Kind { PLAIN, REGULAR, SAVINGS, UNIT, MULTIBUY }

    data class PriceToken(
        val value: Double,
        val kind: Kind,
        val unit: String? = null,   // for UNIT tokens: canonical "kg", "L", "lb", "100g", "100mL", "each"
        val raw: String,
        val position: Int
    )

    data class Quantity(val amount: Double, val unit: String, val text: String) // unit: g, mL, each, lb, kg, L

    // $1.99   $ 12   $1,299.99   1,99 $   99¢
    private val dollarRe = Regex("""\$\s?(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?|(\d+),(\d{2})\s?\$|(\d{1,3}(?:\.\d+)?)\s?¢""")
    private val unitAfterRe = Regex("""^\s*(?:/|per|each|ea\b|a\b)\s*(\d+(?:\.\d+)?)?\s*(kg|g|lb|lbs|l|ml|oz|ea|each|un|unit|item)?\b""", RegexOption.IGNORE_CASE)
    private val multibuyBeforeRe = Regex("""(\d+)\s*(?:for|/)\s*$""", RegexOption.IGNORE_CASE)
    private val regularBeforeRe = Regex("""(was|formerly|reg\.?|regular(?: price)?|orig(?:inal)?(?: price)?|compare at|before|list price)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val savingsBeforeRe = Regex("""(save|you save|off|-)\s*(up to)?\s*$""", RegexOption.IGNORE_CASE)
    private val savingsAfterRe = Regex("""^\s*(off|savings?)\b""", RegexOption.IGNORE_CASE)

    fun tokens(text: String): List<PriceToken> {
        val out = mutableListOf<PriceToken>()
        for (m in dollarRe.findAll(text)) {
            val value: Double = when {
                m.groupValues[1].isNotEmpty() -> {
                    val whole = m.groupValues[1].replace(",", "")
                    val cents = m.groupValues[2].padEnd(2, '0').ifEmpty { "00" }
                    "$whole.$cents".toDoubleOrNull() ?: continue
                }
                m.groupValues[3].isNotEmpty() -> "${m.groupValues[3]}.${m.groupValues[4]}".toDoubleOrNull() ?: continue
                m.groupValues[5].isNotEmpty() -> (m.groupValues[5].toDoubleOrNull() ?: continue) / 100.0
                else -> continue
            }
            if (value <= 0.0 || value > 100000) continue
            val before = text.substring(maxOf(0, m.range.first - 30), m.range.first)
            val after = text.substring(m.range.last + 1, minOf(text.length, m.range.last + 25))
            val ua = unitAfterRe.find(after)
            val kind: Kind
            var unit: String? = null
            when {
                multibuyBeforeRe.containsMatchIn(before) -> kind = Kind.MULTIBUY
                savingsBeforeRe.containsMatchIn(before) || savingsAfterRe.containsMatchIn(after) -> kind = Kind.SAVINGS
                ua != null && ua.value.isNotBlank() && (ua.groupValues[2].isNotEmpty() || ua.value.trim().startsWith("/")) -> {
                    val n = ua.groupValues[1]
                    val u = canonicalUnit(ua.groupValues[2].ifEmpty { "each" })
                    unit = if (n.isNotEmpty() && n != "1") "$n$u" else u
                    kind = if (u == "each" && n.isEmpty()) Kind.PLAIN else Kind.UNIT
                    if (kind == Kind.PLAIN) unit = null
                }
                regularBeforeRe.containsMatchIn(before) -> kind = Kind.REGULAR
                else -> kind = Kind.PLAIN
            }
            out += PriceToken(value, kind, unit, m.value, m.range.first)
        }
        return out
    }

    private fun canonicalUnit(u: String): String = when (u.lowercase(Locale.ROOT)) {
        "kg" -> "kg"; "g" -> "g"; "lb", "lbs" -> "lb"; "l" -> "L"; "ml" -> "mL"; "oz" -> "oz"
        else -> "each"
    }

    // Quantities: "12 x 355 mL", "1.36 kg", "500g", "2 L", "6 pk", "dozen"
    private val multiQtyRe = Regex("""(\d+)\s*[x×]\s*(\d+(?:[.,]\d+)?)\s*(kg|g|lb|lbs|l|ml|oz)\b""", RegexOption.IGNORE_CASE)
    private val qtyRe = Regex("""(?<![\d$.])(\d+(?:[.,]\d+)?)[\s-]*(kilograms?|kg|grams?|g|lb|lbs|pounds?|l|millilitres?|milliliters?|ml|litres?|liters?|oz|pk|pack|ct|count|un|each|ea)\b""", RegexOption.IGNORE_CASE)
    private val dozenRe = Regex("""\b(dozen|doz)\b""", RegexOption.IGNORE_CASE)

    fun quantity(text: String): Quantity? {
        multiQtyRe.find(text)?.let { m ->
            val n = m.groupValues[1].toDouble()
            val each = m.groupValues[2].replace(',', '.').toDouble()
            return toBase(n * each, m.groupValues[3], m.value)
        }
        qtyRe.find(text)?.let { m ->
            val amt = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            return toBase(amt, m.groupValues[2], m.value)
        }
        if (dozenRe.containsMatchIn(text)) return Quantity(12.0, "each", "dozen")
        return null
    }

    private fun toBase(amount: Double, unitRaw: String, text: String): Quantity? {
        if (amount <= 0) return null
        return when (unitRaw.lowercase(Locale.ROOT)) {
            "kg", "kilogram", "kilograms" -> Quantity(amount * 1000, "g", text)
            "g", "gram", "grams" -> Quantity(amount, "g", text)
            "lb", "lbs", "pound", "pounds" -> Quantity(amount * 453.592, "g", text)
            "oz" -> Quantity(amount * 28.3495, "g", text)
            "l", "litre", "liter", "litres", "liters" -> Quantity(amount * 1000, "mL", text)
            "ml", "millilitre", "millilitres", "milliliter", "milliliters" -> Quantity(amount, "mL", text)
            "pk", "pack", "ct", "count", "un", "each", "ea" -> Quantity(amount, "each", text)
            else -> null
        }
    }

    /** Normalize a page-provided unit price token to $/kg, $/L or $/each. */
    fun normalizeUnitToken(value: Double, unit: String): UnitPrice? {
        val m = Regex("""^(\d+(?:\.\d+)?)?(kg|g|lb|L|mL|oz|each)$""").find(unit) ?: return null
        val n = m.groupValues[1].toDoubleOrNull() ?: 1.0
        return when (m.groupValues[2]) {
            "kg" -> UnitPrice(value / n, "kg")
            "g" -> UnitPrice(value / n * 1000, "kg")
            "lb" -> UnitPrice(value / (n * 0.453592), "kg")
            "oz" -> UnitPrice(value / (n * 0.0283495), "kg")
            "L" -> UnitPrice(value / n, "L")
            "mL" -> UnitPrice(value / n * 1000, "L")
            "each" -> UnitPrice(value / n, "each")
            else -> null
        }
    }

    fun computeUnitPrice(price: Double, q: Quantity?): UnitPrice? = when (q?.unit) {
        "g" -> UnitPrice(price / q.amount * 1000, "kg")
        "mL" -> UnitPrice(price / q.amount * 1000, "L")
        "each" -> UnitPrice(price / q.amount, "each")
        else -> null
    }

    data class CardPrice(
        val price: Double,
        val regularPrice: Double?,
        val onSale: Boolean,
        val quantityText: String?,
        val unitPrice: UnitPrice?
    )

    private val saleWordRe = Regex("""\b(sale|now|special|flyer|deal|clearance|rollback|reduced)\b""", RegexOption.IGNORE_CASE)

    /**
     * Interpret the text of one product tile. [struckTexts] are texts of <del>/<s>/strike-through
     * elements inside the tile (these are "was" prices). Returns null when no usable price exists.
     */
    fun interpretCard(name: String, cardText: String, struckTexts: List<String>): CardPrice? {
        val toks = tokens(cardText)
        if (toks.isEmpty()) return null
        val struckValues = struckTexts.flatMap { tokens(it) }.map { it.value }.toSet()

        // Screen-reader text such as "current price $3.47" is the most reliable signal (Walmart etc.).
        val current = Regex("""current price:?\s*\$\s?(\d+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
            .find(cardText)?.groupValues?.get(1)?.toDoubleOrNull()
        var plain = toks.filter { it.kind == Kind.PLAIN && it.value !in struckValues }
        // Drop prices that are another price with its decimal point lost to superscript cents ("$347" vs "$3.47").
        plain = plain.filter { a -> plain.none { b -> b !== a && a.value >= 100 && kotlin.math.abs(b.value * 100 - a.value) < 0.5 } }
        if (current != null) plain = listOf(PriceToken(current, Kind.PLAIN, null, "current price", -1)) + plain.filter { it.value != current }
        val units = toks.filter { it.kind == Kind.UNIT }
        var regular: Double? = (toks.filter { it.kind == Kind.REGULAR }.map { it.value } + struckValues).maxOrNull()

        var price: Double
        var qtyText: String? = null
        var unitPrice: UnitPrice? = null

        if (plain.isNotEmpty()) {
            price = plain.first().value
            // Two distinct plain prices + sale wording => higher one is the regular price
            val distinct = plain.map { it.value }.distinct()
            if (regular == null && distinct.size >= 2 && saleWordRe.containsMatchIn(cardText)) {
                price = distinct.min(); regular = distinct.max()
            }
        } else {
            // Sold by weight: main price shown as "$1.99/lb" or "$4.39/kg"
            val byWeight = units.firstOrNull { it.unit in setOf("lb", "kg", "100g", "each") } ?: units.firstOrNull()
                ?: return null
            price = byWeight.value
            qtyText = "per " + byWeight.unit
            unitPrice = normalizeUnitToken(byWeight.value, byWeight.unit!!)
        }
        if (regular != null && regular <= price) regular = null

        val unitStripped = cardText
            .replace(Regex("""(\$\s?[\d.,]+|[\d.]+\s?¢)\s*(/|per)\s*\d*\s*[a-zA-Z]+"""), " ")
            .replace(dollarRe, " ")
        val q = quantity(name) ?: quantity(unitStripped)
        if (qtyText == null) qtyText = q?.text
        if (unitPrice == null) {
            unitPrice = units.asSequence().mapNotNull { normalizeUnitToken(it.value, it.unit!!) }.firstOrNull()
                ?: computeUnitPrice(price, q)
        }
        return CardPrice(price, regular, regular != null, qtyText, unitPrice)
    }
}
