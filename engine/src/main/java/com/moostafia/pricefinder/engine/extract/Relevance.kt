package com.moostafia.pricefinder.engine.extract

import java.util.Locale

/**
 * Decides how well a product name matches the user's query. Simple, transparent rules;
 * when an AI provider is set, the engine refines these labels (see AiClient.classify).
 *
 *  CORE    - the item itself ("Bananas, 1.36 kg", "Bananas - Yellow, Each")       -> shown first
 *  DIRECT  - contains the words and probably is the item (variety, brand, size)
 *  RELATED - made from / flavoured with it ("Banana Muffin Bars", "Peach Yogurt") -> hidden by default
 *  NONE    - not a match, or a different thing sharing the word ("Banana Republic Sweater")
 */
object Relevance {
    private val stop = setOf("the", "a", "an", "of", "and", "or", "for", "with", "fresh", "some", "any")

    /** Words that usually mean "a product made from X" rather than X itself. */
    private val derived = setOf(
        "flavour", "flavor", "flavoured", "flavored", "scented", "scent", "yogurt", "yoghurt", "candy",
        "candies", "juice", "gum", "tea", "drink", "jam", "jelly", "cup", "cups", "rings", "gummies",
        "gummy", "pie", "syrup", "sauce", "chips", "bar", "bars", "soda", "smoothie", "ice", "cream",
        "pudding", "puree", "freezie", "lip", "candle", "cocktail", "nectar", "energy", "beverage",
        "cooler", "vodka", "dessert", "cake", "muffin", "muffins", "loaf", "bread", "oatmeal", "cereal",
        "kombucha", "sparkling", "shake", "shakes", "protein", "cookie", "cookies", "snack", "snacks",
        "bites", "pouch", "pouches", "mix", "blend", "dried", "freeze", "chocolate", "granola", "liquid",
        "powder", "supplement", "vitamin", "vitamins", "spread", "dip", "dressing", "salsa", "chutney",
        "marmalade", "wafer", "wafers", "crisps", "popsicle", "popsicles", "sorbet", "gelato", "frozen"
    )

    /** Words that mean it isn't food/the product at all (clothing, toys, cosmetics, brands). */
    private val unrelated = setOf(
        "republic", "sweater", "sweaters", "vest", "jacket", "shirt", "shirts", "pant", "pants", "jeans",
        "socks", "boxer", "boxers", "dress", "hoodie", "crewneck", "jersey", "knit", "shorts", "leggings",
        "bra", "underwear", "tee", "blouse", "skirt", "coat", "shoe", "shoes", "sneaker",
        "sandal", "sandals", "boot", "boots", "hat", "toy", "toys", "plush", "costume", "sunscreen",
        "spf", "lotion", "shampoo", "conditioner", "soap", "deodorant", "perfume", "cologne", "air",
        "freshener", "detergent", "tylenol", "advil", "reliever", "medicine", "pain", "children's", "ornament",
        "decor", "pillow", "blanket", "towel", "mug", "keychain", "sticker", "stickers", "book", "game",
        "puzzle", "lego", "nail", "polish", "lipstick", "phone", "case", "charger", "seeds", "plant", "pot"
    )

    /** Cues that a name is the plain item (produce/basic grocery listing). */
    private val plainCues = setOf(
        "each", "ea", "bunch", "bag", "kg", "lb", "lbs", "g", "organic", "fresh", "yellow", "green", "red",
        "large", "small", "medium", "fairtrade", "bulk", "loose", "case", "box", "dozen", "count", "pack", "ct"
    )

    fun stem(w: String): String {
        var s = w.lowercase(Locale.ROOT)
        if (s.length > 4 && s.endsWith("ies")) s = s.dropLast(3) + "y"
        else if (s.length > 4 && (s.endsWith("ches") || s.endsWith("shes") || s.endsWith("xes") || s.endsWith("oes"))) s = s.dropLast(2)
        else if (s.length > 3 && s.endsWith("s") && !s.endsWith("ss")) s = s.dropLast(1)
        return s
    }

    fun words(s: String): List<String> =
        s.lowercase(Locale.ROOT).split(Regex("[^a-z0-9éèàçô']+")).map { it.trim('\'', '-') }.filter { it.isNotBlank() }

    fun queryTerms(query: String): List<String> = words(query).filter { it !in stop }.map(::stem)

    enum class Match(val rank: Int) { CORE(0), DIRECT(1), RELATED(2), NONE(9) }

    fun match(query: String, productName: String): Match {
        val q = queryTerms(query)
        if (q.isEmpty()) return Match.NONE
        val nameWords = words(productName)
        val nameStems = nameWords.map(::stem)
        fun hit(t: String, w: String) = w == t || (t.length >= 5 && w.startsWith(t))
        if (!q.all { t -> nameStems.any { hit(t, it) } }) return Match.NONE
        val queryWords = words(query).toSet()
        if (nameWords.any { it in unrelated && it !in queryWords }) return Match.NONE
        if (nameWords.any { it in derived && it !in queryWords }) return Match.RELATED

        // CORE: the main part of the name (before " - " brand separators / commas) is basically just the item.
        val head = productName.split(" - ", ",", "(").map { it.trim() }.firstOrNull { seg ->
            val st = words(seg).map(::stem); q.all { t -> st.any { hit(t, it) } }
        } ?: productName
        val headWords = words(head).filter { it !in stop }
        val extra = headWords.filter { w -> q.none { hit(it, stem(w)) } && stem(w) !in plainCues && w !in plainCues && !w.any(Char::isDigit) }
        return if (extra.size <= 1) Match.CORE else Match.DIRECT
    }
}
