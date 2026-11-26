package com.moostafia.pricefinder.engine.util

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Minimal blocking HTTP helper (call from Dispatchers.IO). No third-party dependency. */
object Http {
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; SM-S921W) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/129.0.0.0 Mobile Safari/537.36 LocalPriceFinder/0.1"

    data class Response(val code: Int, val body: String, val finalUrl: String)

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 15000): Response =
        request("GET", url, null, headers, timeoutMs)

    fun post(
        url: String, body: String, contentType: String,
        headers: Map<String, String> = emptyMap(), timeoutMs: Int = 60000
    ): Response = request("POST", url, body, headers + ("Content-Type" to contentType), timeoutMs)

    private fun request(
        method: String, url: String, body: String?, headers: Map<String, String>, timeoutMs: Int
    ): Response {
        var current = url
        repeat(5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept-Language", "en-CA,en;q=0.9")
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                if (body != null) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("Redirect without Location")
                    current = URL(URL(current), loc).toString()
                    return@repeat
                }
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { r ->
                    // cap at 2 MB to avoid huge pages
                    val sb = StringBuilder()
                    val buf = CharArray(8192)
                    while (sb.length < 2_000_000) {
                        val n = r.read(buf); if (n < 0) break
                        sb.append(buf, 0, n)
                    }
                    sb.toString()
                } ?: ""
                return Response(code, text, current)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
}
