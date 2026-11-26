package com.moostafia.pricefinder.engine.util

import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** Optional robots.txt check (User-agent: * rules only). Call from a background thread. */
class RobotsPolicy {
    private val cache = ConcurrentHashMap<String, List<Pair<Boolean, String>>>()

    fun isAllowed(url: String): Boolean {
        val u = try { URI(url) } catch (e: Exception) { return true }
        val host = "${u.scheme}://${u.host}"
        val rules = cache.getOrPut(host) { load(host) }
        val path = (u.rawPath ?: "/") + (u.rawQuery?.let { "?$it" } ?: "")
        var best: Pair<Boolean, String>? = null
        for (r in rules) {
            if (r.second.isEmpty()) continue
            if (matches(path, r.second) && (best == null || r.second.length > best.second.length)) best = r
        }
        return best?.first ?: true
    }

    private fun matches(path: String, pattern: String): Boolean {
        val rx = Regex("^" + pattern.split("*").joinToString(".*") { Regex.escape(it) }.removeSuffix("\\$") +
            if (pattern.endsWith("$")) "$" else "")
        return rx.containsMatchIn(path)
    }

    private fun load(host: String): List<Pair<Boolean, String>> {
        val body = try {
            val r = Http.get("$host/robots.txt", timeoutMs = 8000); if (r.code != 200) return emptyList(); r.body
        } catch (e: Exception) { return emptyList() }
        val out = mutableListOf<Pair<Boolean, String>>()
        var applies = false
        var lastWasAgent = false
        for (line0 in body.lines()) {
            val line = line0.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val key = line.substringBefore(':').trim().lowercase()
            val value = line.substringAfter(':', "").trim()
            when (key) {
                "user-agent" -> { applies = if (lastWasAgent) applies || value == "*" else value == "*"; lastWasAgent = true }
                "allow" -> { lastWasAgent = false; if (applies) out += true to value }
                "disallow" -> { lastWasAgent = false; if (applies) out += false to value }
                else -> lastWasAgent = false
            }
        }
        return out
    }
}
