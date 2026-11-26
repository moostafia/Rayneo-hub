package com.moostafia.pricefinder.engine.extract

import java.util.Locale

/** Rule-based fallback for turning "Find the cheapest peaches near me" into "peaches". */
object QueryInterpreter {
    private val leading = listOf(
        "hey", "ok", "okay", "please", "can you", "could you", "would you", "i want to", "i need to",
        "i'm looking for", "im looking for", "i am looking for", "i need", "i want", "find me", "find",
        "search for", "search", "look for", "look up", "show me", "get me", "where can i buy",
        "where can i get", "where is", "where are", "what is", "what's", "whats", "how much is",
        "how much are", "how much does", "compare", "compare prices for", "prices for", "price of",
        "price for", "the", "a", "an", "some", "cheapest", "lowest price", "lowest priced", "best price on",
        "best price for", "best deal on", "cheap", "good deal on", "deals on", "for", "on"
    )
    private val trailing = listOf(
        "near me", "nearby", "around here", "close by", "in my area", "in town", "near here",
        "please", "for me", "right now", "today", "cost", "costs", "on sale", "around me", "locally"
    )

    fun interpret(spoken: String): String {
        var s = spoken.lowercase(Locale.ROOT).trim().trimEnd('?', '.', '!').trim()
        var changed = true
        while (changed) {
            changed = false
            for (p in leading) {
                if (s.startsWith("$p ")) { s = s.removePrefix("$p ").trim(); changed = true }
            }
            for (p in trailing) {
                if (s.endsWith(" $p")) { s = s.removeSuffix(" $p").trim(); changed = true }
            }
        }
        s = s.replace(Regex("""\s+(near|in|around|at)\s+[a-z ]+$"""), "").trim()
        return s.ifBlank { spoken.trim() }
    }
}
