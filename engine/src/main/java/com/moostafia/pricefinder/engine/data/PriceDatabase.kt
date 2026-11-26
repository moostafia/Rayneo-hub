package com.moostafia.pricefinder.engine.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.moostafia.pricefinder.engine.model.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local on-device database:
 *  - stores:   physical stores discovered near the user (from OpenStreetMap)
 *  - catalogs: one row per retailer/chain with its saved catalog search URL
 *  - results:  short-lived cache of price results per (query, chain)
 *  - areas:    which areas have already been scanned for stores (avoid re-querying)
 */
class PriceDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "pricefinder.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE stores(
                id TEXT PRIMARY KEY, name TEXT NOT NULL, brand TEXT, chain_key TEXT NOT NULL,
                lat REAL NOT NULL, lon REAL NOT NULL, address TEXT, website TEXT, category TEXT, updated INTEGER NOT NULL)"""
        )
        db.execSQL("CREATE INDEX idx_stores_chain ON stores(chain_key)")
        db.execSQL(
            """CREATE TABLE catalogs(
                chain_key TEXT PRIMARY KEY, display_name TEXT NOT NULL, search_url TEXT,
                scope TEXT NOT NULL, source TEXT NOT NULL, fail_count INTEGER NOT NULL DEFAULT 0,
                last_checked INTEGER NOT NULL DEFAULT 0, note TEXT, branch_confirmed INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL(
            """CREATE TABLE results(
                query TEXT NOT NULL, chain_key TEXT NOT NULL, json TEXT NOT NULL, created INTEGER NOT NULL,
                PRIMARY KEY(query, chain_key))"""
        )
        db.execSQL(
            """CREATE TABLE areas(
                key TEXT PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL, radius_km REAL NOT NULL,
                scanned INTEGER NOT NULL)"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v2: stricter catalog discovery (v1 sometimes saved directory/tourism sites) and new ranking fields.
            db.execSQL("DELETE FROM catalogs WHERE source='DISCOVERED'")
            db.execSQL("DELETE FROM results")
        }
    }

    // ---------- stores ----------
    fun upsertStores(stores: List<Store>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            for (s in stores) {
                val cv = ContentValues().apply {
                    put("id", s.id); put("name", s.name); put("brand", s.brand); put("chain_key", s.chainKey)
                    put("lat", s.location.lat); put("lon", s.location.lon); put("address", s.address)
                    put("website", s.website); put("category", s.category); put("updated", now)
                }
                db.insertWithOnConflict("stores", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** All saved stores (distance is filled in by the caller). */
    fun allStores(): List<Store> {
        val out = mutableListOf<Store>()
        readableDatabase.rawQuery("SELECT id,name,brand,chain_key,lat,lon,address,website,category FROM stores", null).use { c ->
            while (c.moveToNext()) {
                out += Store(
                    id = c.getString(0), name = c.getString(1), brand = c.getString(2),
                    chainKey = c.getString(3), location = GeoPoint(c.getDouble(4), c.getDouble(5)),
                    address = c.getString(6), website = c.getString(7), distanceKm = 0.0, category = c.getString(8)
                )
            }
        }
        return out
    }

    // ---------- scanned areas ----------
    fun markAreaScanned(center: GeoPoint, radiusKm: Double) {
        val cv = ContentValues().apply {
            put("key", areaKey(center, radiusKm)); put("lat", center.lat); put("lon", center.lon)
            put("radius_km", radiusKm); put("scanned", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("areas", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** True if an earlier scan (within maxAgeMs) fully covers the requested circle. */
    fun isAreaCovered(center: GeoPoint, radiusKm: Double, maxAgeMs: Long): Boolean {
        val minTime = System.currentTimeMillis() - maxAgeMs
        readableDatabase.rawQuery("SELECT lat,lon,radius_km FROM areas WHERE scanned > ?", arrayOf(minTime.toString())).use { c ->
            while (c.moveToNext()) {
                val d = com.moostafia.pricefinder.engine.util.Geo.distanceKm(center, GeoPoint(c.getDouble(0), c.getDouble(1)))
                if (d + radiusKm <= c.getDouble(2) + 0.5) return true
            }
        }
        return false
    }

    private fun areaKey(p: GeoPoint, r: Double) = "%.2f,%.2f,%.0f".format(java.util.Locale.ROOT, p.lat, p.lon, r)

    // ---------- catalogs ----------
    fun getCatalog(chainKey: String): Catalog? =
        readableDatabase.rawQuery(
            "SELECT $CATALOG_COLS FROM catalogs WHERE chain_key=?",
            arrayOf(chainKey)
        ).use { c -> if (c.moveToFirst()) c.toCatalog() else null }

    fun allCatalogs(): List<Catalog> {
        val out = mutableListOf<Catalog>()
        readableDatabase.rawQuery(
            "SELECT $CATALOG_COLS FROM catalogs ORDER BY display_name",
            null
        ).use { c -> while (c.moveToNext()) out += c.toCatalog() }
        return out
    }

    private fun android.database.Cursor.toCatalog() = Catalog(
        chainKey = getString(0), displayName = getString(1), searchUrlTemplate = getString(2),
        scope = PriceScope.valueOf(getString(3)), source = CatalogSource.valueOf(getString(4)),
        failCount = getInt(5), lastCheckedMillis = getLong(6), note = getString(7), branchConfirmed = getInt(8) != 0
    )

    fun saveCatalog(c: Catalog) {
        val cv = ContentValues().apply {
            put("chain_key", c.chainKey); put("display_name", c.displayName); put("search_url", c.searchUrlTemplate)
            put("scope", c.scope.name); put("source", c.source.name); put("fail_count", c.failCount)
            put("last_checked", c.lastCheckedMillis); put("note", c.note)
            put("branch_confirmed", if (c.branchConfirmed) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("catalogs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteCatalog(chainKey: String) {
        writableDatabase.delete("catalogs", "chain_key=?", arrayOf(chainKey))
    }

    fun recordCatalogOutcome(chainKey: String, ok: Boolean) {
        val now = System.currentTimeMillis()
        if (ok) writableDatabase.execSQL("UPDATE catalogs SET fail_count=0,last_checked=? WHERE chain_key=?", arrayOf<Any>(now, chainKey))
        else writableDatabase.execSQL("UPDATE catalogs SET fail_count=fail_count+1,last_checked=? WHERE chain_key=?", arrayOf<Any>(now, chainKey))
    }

    // ---------- result cache ----------
    fun cacheResults(query: String, chainKey: String, results: List<PriceResult>) {
        val arr = JSONArray()
        results.forEach { arr.put(it.toJson()) }
        val cv = ContentValues().apply {
            put("query", query.lowercase()); put("chain_key", chainKey); put("json", arr.toString())
            put("created", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("results", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun cachedResults(query: String, chainKey: String, maxAgeMs: Long): List<PriceResult>? {
        val minTime = System.currentTimeMillis() - maxAgeMs
        readableDatabase.rawQuery(
            "SELECT json FROM results WHERE query=? AND chain_key=? AND created>?",
            arrayOf(query.lowercase(), chainKey, minTime.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val arr = JSONArray(c.getString(0))
            return (0 until arr.length()).map { priceResultFromJson(arr.getJSONObject(it)) }
        }
    }

    fun clearResultCache() { writableDatabase.delete("results", null, null) }

    fun clearStores() {
        writableDatabase.delete("stores", null, null)
        writableDatabase.delete("areas", null, null)
    }

    companion object {
        private const val CATALOG_COLS =
            "chain_key,display_name,search_url,scope,source,fail_count,last_checked,note,branch_confirmed"

        fun PriceResult.toJson(): JSONObject = JSONObject().apply {
            put("chainKey", chainKey); put("storeName", storeName); put("productName", productName)
            put("price", price); put("regularPrice", regularPrice ?: JSONObject.NULL); put("onSale", onSale)
            put("quantityText", quantityText ?: JSONObject.NULL)
            put("unitValue", unitPrice?.value ?: JSONObject.NULL); put("unitUnit", unitPrice?.unit ?: JSONObject.NULL)
            put("url", url); put("scope", scope.name); put("distanceKm", distanceKm ?: JSONObject.NULL)
            put("extractedBy", extractedBy); put("related", related); put("branchLabel", branchLabel ?: JSONObject.NULL)
            put("matchRank", matchRank)
        }

        fun priceResultFromJson(o: JSONObject) = PriceResult(
            chainKey = o.getString("chainKey"), storeName = o.getString("storeName"),
            productName = o.getString("productName"), price = o.getDouble("price"),
            regularPrice = if (o.isNull("regularPrice")) null else o.getDouble("regularPrice"),
            onSale = o.optBoolean("onSale"),
            quantityText = if (o.isNull("quantityText")) null else o.getString("quantityText"),
            unitPrice = if (o.isNull("unitValue")) null else UnitPrice(o.getDouble("unitValue"), o.getString("unitUnit")),
            url = o.getString("url"), scope = PriceScope.valueOf(o.getString("scope")),
            distanceKm = if (o.isNull("distanceKm")) null else o.getDouble("distanceKm"),
            extractedBy = o.optString("extractedBy", "page"),
            related = o.optBoolean("related"),
            branchLabel = if (o.isNull("branchLabel")) null else o.optString("branchLabel"),
            matchRank = o.optInt("matchRank", 1)
        )
    }
}
