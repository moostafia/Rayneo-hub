package com.moostafia.pricefinder.engine.ai

import com.moostafia.pricefinder.engine.util.Http
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Talks to the user's chosen AI provider. The AI only interprets requests and helps read pages;
 * arithmetic, unit prices and sorting are always done by ordinary code.
 */
class AiClient(private val config: AiConfig) {

    /** Send one prompt, get plain text back. Blocking: call from Dispatchers.IO. */
    fun complete(system: String, user: String, maxTokens: Int = 800): String {
        val base = config.baseUrl.ifBlank { config.type.defaultBaseUrl }.trimEnd('/')
        val model = config.model.ifBlank { config.type.defaultModel }
        return when (config.type) {
            AiProviderType.NONE -> throw IOException("No AI provider selected")
            AiProviderType.ANTHROPIC -> {
                val body = JSONObject()
                    .put("model", model).put("max_tokens", maxTokens).put("system", system)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
                val r = Http.post("$base/messages", body.toString(), "application/json",
                    mapOf("x-api-key" to config.apiKey, "anthropic-version" to "2023-06-01"))
                check(r)
                val content = JSONObject(r.body).getJSONArray("content")
                (0 until content.length()).map { content.getJSONObject(it) }
                    .filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
            }
            AiProviderType.GEMINI -> {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                    .put("contents", JSONArray().put(JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", user)))))
                    .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens).put("temperature", 0))
                val r = Http.post("$base/models/$model:generateContent", body.toString(), "application/json",
                    mapOf("x-goog-api-key" to config.apiKey))
                check(r)
                val parts = JSONObject(r.body).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts")
                (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
            }
            else -> { // OpenAI, OpenRouter, custom OpenAI-compatible
                if (base.isBlank()) throw IOException("Enter the endpoint base URL")
                val body = JSONObject().put("model", model).put("max_tokens", maxTokens).put("temperature", 0)
                    .put("messages", JSONArray()
                        .put(JSONObject().put("role", "system").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", user)))
                val headers = mutableMapOf<String, String>()
                if (config.apiKey.isNotBlank()) headers["Authorization"] = "Bearer ${config.apiKey}"
                if (config.type == AiProviderType.OPENROUTER) headers["X-Title"] = "Local Price Finder"
                val r = Http.post("$base/chat/completions", body.toString(), "application/json", headers)
                check(r)
                JSONObject(r.body).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").optString("content")
            }
        }
    }

    private fun check(r: Http.Response) {
        if (r.code !in 200..299) {
            val msg = try {
                val o = JSONObject(r.body)
                o.optJSONObject("error")?.optString("message") ?: o.optString("message").ifEmpty { r.body.take(200) }
            } catch (e: Exception) { r.body.take(200) }
            throw IOException("HTTP ${r.code}: $msg")
        }
    }

    /** Used by the Settings "Test connection" button. */
    fun test(): String = complete("Reply with exactly: OK", "Connection test", 10).trim()

    /** "Find the cheapest peaches near me" -> "peaches". Returns null if the AI can't help. */
    fun interpretQuery(spoken: String): String? = try {
        val out = complete(
            "You turn shopping requests into a short product search term for a grocery website search box. " +
                "Reply with only the search term (1-5 words, no quotes, no store names, no locations).",
            spoken, 30
        ).trim().trim('"', '\'', '.').lines().firstOrNull()?.trim()
        out?.takeIf { it.isNotEmpty() && it.length <= 60 }
    } catch (e: Exception) { null }

    /**
     * Label each product name for the shopper's search: "item" (the thing itself, e.g. fresh bananas for "bananas"),
     * "related" (made from / flavoured with it), "other" (unrelated, e.g. Banana Republic clothing).
     * Returns index -> label; empty map if the AI can't help.
     */
    fun classify(query: String, names: List<String>): Map<Int, String> {
        if (names.isEmpty()) return emptyMap()
        val list = names.take(60).mapIndexed { i, n -> "$i. $n" }.joinToString("\n")
        val out = try {
            complete(
                "A shopper searched a grocery/retail site. For each numbered product decide: " +
                    "\"item\" = it IS what they asked for (any brand, size, variety or organic version; for produce the fresh produce itself), " +
                    "\"related\" = a different product made from or flavoured with it, " +
                    "\"other\" = unrelated (clothing, brands that only share the word, medicine, etc.). " +
                    "Reply with only a JSON object mapping number to label, e.g. {\"0\":\"item\",\"1\":\"other\"}.",
                "Search: $query\n\nProducts:\n$list", 600
            )
        } catch (e: Exception) { return emptyMap() }
        val s = out.indexOf('{'); val e = out.lastIndexOf('}')
        if (s < 0 || e <= s) return emptyMap()
        return try {
            val o = JSONObject(out.substring(s, e + 1))
            o.keys().asSequence().mapNotNull { k ->
                val i = k.toIntOrNull() ?: return@mapNotNull null
                val v = o.optString(k).lowercase()
                if (i in names.indices && v in setOf("item", "related", "other")) i to v else null
            }.toMap()
        } catch (ex: Exception) { emptyMap() }
    }

    data class AiProduct(val name: String, val priceText: String, val regularPriceText: String?, val sizeText: String?)

    /**
     * Read products from a page's visible text when the page structure couldn't be parsed.
     * Every price returned is later checked to literally appear in the page text, so nothing is invented.
     */
    fun extractProducts(query: String, pageText: String): List<AiProduct> {
        val out = complete(
            "You extract product listings from the visible text of a store's search results page. " +
                "Only use text that is present. Never guess or calculate prices. " +
                "Return a JSON array: [{\"name\":..., \"price\":\"exact price text as shown e.g. $3.99 or $1.99/lb\", " +
                "\"regular\":\"was/regular price text or null\", \"size\":\"size text or null\"}]. " +
                "Only include products matching the search. Return [] if none. No commentary.",
            "Search: $query\n\nPage text:\n" + pageText.take(9000), 1500
        )
        val start = out.indexOf('['); val end = out.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val arr = try { JSONArray(out.substring(start, end + 1)) } catch (e: Exception) { return emptyList() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim(); val price = o.optString("price").trim()
            if (name.isEmpty() || price.isEmpty()) null
            else AiProduct(name, price, o.optString("regular").takeIf { it.isNotBlank() && it != "null" },
                o.optString("size").takeIf { it.isNotBlank() && it != "null" })
        }
    }
}
