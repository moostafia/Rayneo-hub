package io.github.phoneapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where the phone is, for the price list: its GPS position, the town it's in, and how far a store's address is.
 * Without the location permission (or no fix) the price list falls back to the town typed in Phone App.
 */
object Where {
    private const val TAG = "XrLink"

    /** A position and the name of the place there ("Parksville, BC"; "" when it couldn't be named). */
    class Here(val lat: Double, val lon: Double, val place: String)

    /** Where the phone is now, or null (no permission, no fix). Blocking (up to about 8 s): not for the main thread. */
    fun now(context: Context): Here? {
        val allowed = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!allowed) { Log.i(TAG, "where: no location permission: using the town from Phone App"); return null }
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = lm.getProviders(true)
        @Suppress("MissingPermission")
        var best: Location? = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.elapsedRealtimeNanos }
        val ageMs = best?.let { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000 } ?: Long.MAX_VALUE
        if ((best == null || ageMs > 20 * 60_000L) && Build.VERSION.SDK_INT >= 30) {
            val provider = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull { it in providers }
            if (provider != null) {
                val done = CountDownLatch(1)
                val pool = Executors.newSingleThreadExecutor()
                var fresh: Location? = null
                @Suppress("MissingPermission")
                runCatching { lm.getCurrentLocation(provider, null, pool) { fresh = it; done.countDown() } }.onFailure { done.countDown() }
                done.await(8, TimeUnit.SECONDS)
                pool.shutdown()
                fresh?.let { best = it }
            }
        }
        val at = best ?: return null
        val name = runCatching {
            @Suppress("DEPRECATION")
            Geocoder(context, Locale.getDefault()).getFromLocation(at.latitude, at.longitude, 1)?.firstOrNull()?.let { a ->
                listOfNotNull(a.locality ?: a.subAdminArea, a.adminArea).joinToString(", ")
            }
        }.getOrNull().orEmpty()
        Log.i(TAG, "where: %.3f, %.3f (%s)".format(Locale.US, at.latitude, at.longitude, name.ifEmpty { "no place name" }))
        return Here(at.latitude, at.longitude, name)
    }

    private var lastLookup = 0L

    /**
     * Where an address is (OpenStreetMap's free geocoder), or null. [near] helps with a short address. With
     * [wait], keeps to the geocoder's rule of one request a second. Blocking.
     */
    fun place(address: String, near: String, wait: Boolean): Pair<Double, Double>? {
        for (q in listOf(address, "$address, $near").distinct()) {
            if (wait || lastLookup != 0L) {
                val pause = 1100 - (SystemClock.elapsedRealtime() - lastLookup)
                if (pause > 0) Thread.sleep(pause)
            }
            lastLookup = SystemClock.elapsedRealtime()
            val found = try {
                val c = URI("https://nominatim.openstreetmap.org/search?format=json&limit=1&q=" + URLEncoder.encode(q, "UTF-8")).toURL().openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 10_000
                c.setRequestProperty("User-Agent", "RayNeo-PhoneApp/0.1 (A Eye price list)")
                val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                c.disconnect()
                JSONArray(text).optJSONObject(0)?.let { it.getString("lat").toDouble() to it.getString("lon").toDouble() }
            } catch (e: Exception) {
                Log.w(TAG, "where: couldn't place \"$q\": $e")
                null
            }
            if (found != null) return found
        }
        return null
    }

    /** Kilometres between two points (as the crow flies). */
    fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * asin(sqrt(a))
    }
}
