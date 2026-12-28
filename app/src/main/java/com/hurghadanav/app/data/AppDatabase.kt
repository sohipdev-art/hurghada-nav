package com.hurghadanav.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.hurghadanav.app.util.GeoMath
import org.json.JSONArray
import java.util.Calendar

class AppDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "hurghada_nav.db", null, 3) {

    companion object {
        const val PERMANENT_EXPIRES_AT = 4_102_444_800_000L // Year 2100

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: AppDatabase(context).also { instance = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE speed_bumps (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                bearing REAL DEFAULT -1,
                note TEXT DEFAULT 'مطب',
                confirmed INTEGER DEFAULT 1,
                created_at INTEGER NOT NULL,
                hazard_type TEXT DEFAULT 'BUMP',
                hit_count INTEGER DEFAULT 1
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE saved_places (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                note TEXT DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE avoided_ways (
                way_id INTEGER PRIMARY KEY,
                reason TEXT DEFAULT 'تجنب',
                expires_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        createV3Tables(db)
        createIndexes(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createIndexes(db)
        }
        if (oldVersion < 3) {
            try { db.execSQL("ALTER TABLE speed_bumps ADD COLUMN hazard_type TEXT DEFAULT 'BUMP'") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE speed_bumps ADD COLUMN hit_count INTEGER DEFAULT 1") } catch (_: Exception) {}
            createV3Tables(db)
            createIndexes(db)
        }
    }

    private fun createV3Tables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS trips (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                started_at INTEGER NOT NULL,
                ended_at INTEGER NOT NULL,
                distance_m REAL NOT NULL,
                baseline_dist_m REAL NOT NULL,
                duration_sec INTEGER NOT NULL,
                stops_count INTEGER DEFAULT 0,
                avg_speed_kmh REAL DEFAULT 0,
                fuel_liters REAL DEFAULT 0,
                fuel_cost_egp REAL DEFAULT 0,
                time_bucket INTEGER DEFAULT 1
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS custom_shortcuts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                points_json TEXT NOT NULL,
                distance_m REAL NOT NULL,
                tags TEXT DEFAULT '',
                time_bucket_mask INTEGER DEFAULT 15,
                hit_count INTEGER DEFAULT 1,
                confirmed INTEGER DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS edge_stats (
                way_id INTEGER NOT NULL,
                time_bucket INTEGER NOT NULL,
                sample_count INTEGER NOT NULL,
                avg_speed_kmh REAL NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (way_id, time_bucket)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pending_gates (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source_app TEXT NOT NULL,
                landmark_name TEXT NOT NULL,
                raw_text TEXT DEFAULT '',
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                status INTEGER DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bumps_created ON speed_bumps(created_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bumps_lat_lon ON speed_bumps(lat, lon)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_saved_created ON saved_places(created_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_avoided_expires ON avoided_ways(expires_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trips_ended ON trips(ended_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_gates_status ON pending_gates(status, created_at DESC)")
    }

    fun <T> runInTransaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    // --- Speed Bumps & Potholes ---

    fun insertBump(bump: SpeedBump): Long {
        val cv = ContentValues().apply {
            put("lat", bump.lat)
            put("lon", bump.lon)
            put("bearing", bump.bearing)
            put("note", bump.note)
            put("confirmed", if (bump.confirmed) 1 else 0)
            put("created_at", bump.createdAt)
            put("hazard_type", bump.hazardType.dbKey)
            put("hit_count", bump.hitCount)
        }
        return writableDatabase.insert("speed_bumps", null, cv)
    }

    fun promoteBumpHit(id: Long, newNote: String? = null) {
        writableDatabase.execSQL(
            "UPDATE speed_bumps SET hit_count = hit_count + 1, confirmed = 1${if (newNote != null) ", note = ?" else ""} WHERE id = ?",
            if (newNote != null) arrayOf(newNote, id.toString()) else arrayOf(id.toString())
        )
    }

    fun deleteBump(id: Long): Boolean {
        return writableDatabase.delete("speed_bumps", "id=?", arrayOf(id.toString())) > 0
    }

    fun clearAllBumps() {
        writableDatabase.delete("speed_bumps", null, null)
    }

    fun findNearbyBump(lat: Double, lon: Double, radiusM: Float = 15f): SpeedBump? {
        val dDeg = radiusM / 95_000.0
        readableDatabase.rawQuery(
            """
            SELECT id, lat, lon, bearing, note, confirmed, created_at, hazard_type, hit_count
            FROM speed_bumps
            WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?
            """.trimIndent(),
            arrayOf(
                (lat - dDeg).toString(),
                (lat + dDeg).toString(),
                (lon - dDeg).toString(),
                (lon + dDeg).toString()
            )
        ).use { c ->
            var best: SpeedBump? = null
            var bestDist = Float.MAX_VALUE
            while (c.moveToNext()) {
                val b = SpeedBump(
                    id = c.getLong(0),
                    lat = c.getDouble(1),
                    lon = c.getDouble(2),
                    bearing = c.getFloat(3),
                    note = c.getString(4) ?: "مطب",
                    confirmed = c.getInt(5) == 1,
                    createdAt = c.getLong(6),
                    hazardType = HazardType.fromDb(c.getString(7)),
                    hitCount = c.getInt(8).coerceAtLeast(1)
                )
                val d = GeoMath.fastDistanceMeters(lat, lon, b.lat, b.lon)
                if (d <= radiusM && d < bestDist) {
                    bestDist = d
                    best = b
                }
            }
            return best
        }
    }

    fun getBumpCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM speed_bumps", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun getAllBumps(): List<SpeedBump> {
        val list = ArrayList<SpeedBump>()
        readableDatabase.rawQuery(
            "SELECT id, lat, lon, bearing, note, confirmed, created_at, hazard_type, hit_count FROM speed_bumps ORDER BY created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SpeedBump(
                        id = c.getLong(0),
                        lat = c.getDouble(1),
                        lon = c.getDouble(2),
                        bearing = c.getFloat(3),
                        note = c.getString(4) ?: "مطب",
                        confirmed = c.getInt(5) == 1,
                        createdAt = c.getLong(6),
                        hazardType = HazardType.fromDb(c.getString(7)),
                        hitCount = c.getInt(8).coerceAtLeast(1)
                    )
                )
            }
        }
        return list
    }

    // --- Saved Places & Gates ---

    fun insertSavedPlace(place: SavedPlace): Long {
        val cv = ContentValues().apply {
            put("name", place.name)
            put("lat", place.lat)
            put("lon", place.lon)
            put("note", place.note)
            put("created_at", place.createdAt)
        }
        return writableDatabase.insert("saved_places", null, cv)
    }

    fun updateSavedPlace(id: Long, name: String, note: String = "") {
        val cv = ContentValues().apply {
            put("name", name)
            put("note", note)
        }
        writableDatabase.update("saved_places", cv, "id=?", arrayOf(id.toString()))
    }

    fun deleteSavedPlace(id: Long) {
        writableDatabase.delete("saved_places", "id=?", arrayOf(id.toString()))
    }

    fun getAllSavedPlaces(): List<SavedPlace> {
        val list = ArrayList<SavedPlace>()
        readableDatabase.rawQuery(
            "SELECT id, name, lat, lon, note, created_at FROM saved_places ORDER BY created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    SavedPlace(
                        id = c.getLong(0),
                        name = c.getString(1),
                        lat = c.getDouble(2),
                        lon = c.getDouble(3),
                        note = c.getString(4) ?: "",
                        createdAt = c.getLong(5)
                    )
                )
            }
        }
        return list
    }

    fun insertPendingGate(gate: PendingGate): Long {
        val cv = ContentValues().apply {
            put("source_app", gate.sourceApp)
            put("landmark_name", gate.landmarkName)
            put("raw_text", gate.rawText)
            put("lat", gate.lat)
            put("lon", gate.lon)
            put("status", gate.status)
            put("created_at", gate.createdAt)
        }
        return writableDatabase.insert("pending_gates", null, cv)
    }

    fun getPendingGates(): List<PendingGate> {
        val list = ArrayList<PendingGate>()
        readableDatabase.rawQuery(
            "SELECT id, source_app, landmark_name, raw_text, lat, lon, status, created_at FROM pending_gates WHERE status = 0 ORDER BY created_at DESC LIMIT 60",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    PendingGate(
                        id = c.getLong(0),
                        sourceApp = c.getString(1) ?: "",
                        landmarkName = c.getString(2) ?: "",
                        rawText = c.getString(3) ?: "",
                        lat = c.getDouble(4),
                        lon = c.getDouble(5),
                        status = c.getInt(6),
                        createdAt = c.getLong(7)
                    )
                )
            }
        }
        return list
    }

    fun setPendingGateStatus(id: Long, status: Int) {
        val cv = ContentValues().apply { put("status", status) }
        writableDatabase.update("pending_gates", cv, "id=?", arrayOf(id.toString()))
    }

    // --- Avoided Ways ---

    fun addAvoidedWay(wayId: Long, reason: String = "شارع متكسر/مقفول", days: Int = 7) {
        val expiresAt = if (days <= 0) PERMANENT_EXPIRES_AT else System.currentTimeMillis() + days * 24L * 3600L * 1000L
        addAvoidedWayAt(wayId, reason, expiresAt)
    }

    fun addAvoidedWayAt(wayId: Long, reason: String, expiresAt: Long) {
        val cv = ContentValues().apply {
            put("way_id", wayId)
            put("reason", reason)
            put("expires_at", expiresAt)
        }
        writableDatabase.insertWithOnConflict("avoided_ways", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun removeAvoidedWay(wayId: Long) {
        writableDatabase.delete("avoided_ways", "way_id=?", arrayOf(wayId.toString()))
    }

    fun getActiveAvoidedWayIds(): Set<Long> {
        val now = System.currentTimeMillis()
        writableDatabase.delete("avoided_ways", "expires_at < ?", arrayOf(now.toString()))
        val set = HashSet<Long>()
        readableDatabase.rawQuery(
            "SELECT way_id FROM avoided_ways WHERE expires_at >= ?",
            arrayOf(now.toString())
        ).use { c ->
            while (c.moveToNext()) set.add(c.getLong(0))
        }
        return set
    }

    fun getAllAvoidedWays(): List<AvoidedWay> {
        val now = System.currentTimeMillis()
        writableDatabase.delete("avoided_ways", "expires_at < ?", arrayOf(now.toString()))
        val list = ArrayList<AvoidedWay>()
        readableDatabase.rawQuery(
            "SELECT way_id, reason, expires_at FROM avoided_ways WHERE expires_at >= ? ORDER BY expires_at DESC",
            arrayOf(now.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(AvoidedWay(c.getLong(0), c.getString(1) ?: "", c.getLong(2)))
            }
        }
        return list
    }

    fun clearAvoidedWays() {
        writableDatabase.delete("avoided_ways", null, null)
    }

    // --- Trips & Daily Savings Stats ---

    fun insertTrip(trip: TripRecord): Long {
        val cv = ContentValues().apply {
            put("started_at", trip.startedAt)
            put("ended_at", trip.endedAt)
            put("distance_m", trip.distanceM)
            put("baseline_dist_m", trip.baselineDistM)
            put("duration_sec", trip.durationSec)
            put("stops_count", trip.stopsCount)
            put("avg_speed_kmh", trip.avgSpeedKmh)
            put("fuel_liters", trip.fuelLiters)
            put("fuel_cost_egp", trip.fuelCostEgp)
            put("time_bucket", trip.timeBucket)
        }
        return writableDatabase.insert("trips", null, cv)
    }

    fun getDailyStatsSummary(kmPerLiter: Float, fuelPriceEgp: Float): DailyStatsSummary {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStartMs = cal.timeInMillis

        var tripsToday = 0; var distTodayM = 0f; var savedTodayM = 0f; var litersToday = 0f; var costToday = 0f
        var totalTrips = 0; var totalDistM = 0f; var totalSavedM = 0f; var totalCost = 0f

        readableDatabase.rawQuery(
            "SELECT ended_at, distance_m, baseline_dist_m, fuel_liters, fuel_cost_egp FROM trips",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val endedAt = c.getLong(0)
                val dist = c.getFloat(1)
                val base = c.getFloat(2)
                val liters = c.getFloat(3)
                val cost = c.getFloat(4)
                val saved = (base - dist).coerceAtLeast(0f)

                totalTrips++
                totalDistM += dist
                totalSavedM += saved
                totalCost += cost
                if (endedAt >= dayStartMs) {
                    tripsToday++
                    distTodayM += dist
                    savedTodayM += saved
                    litersToday += liters
                    costToday += cost
                }
            }
        }

        val savedKmToday = savedTodayM / 1000f
        val safeKmPerL = kmPerLiter.coerceAtLeast(5f)
        val savedEgpToday = (savedKmToday / safeKmPerL) * fuelPriceEgp

        var confirmedBumps = 0
        var pendingBumps = 0
        readableDatabase.rawQuery("SELECT confirmed, COUNT(*) FROM speed_bumps GROUP BY confirmed", null).use { c ->
            while (c.moveToNext()) {
                if (c.getInt(0) == 1) confirmedBumps = c.getInt(1) else pendingBumps = c.getInt(1)
            }
        }

        var confirmedShortcuts = 0
        readableDatabase.rawQuery("SELECT COUNT(*) FROM custom_shortcuts WHERE confirmed = 1", null).use { c ->
            if (c.moveToFirst()) confirmedShortcuts = c.getInt(0)
        }

        return DailyStatsSummary(
            tripsToday = tripsToday,
            distanceKmToday = distTodayM / 1000f,
            savedKmToday = savedKmToday,
            fuelLitersToday = litersToday,
            fuelCostEgpToday = costToday,
            savedEgpToday = savedEgpToday,
            totalTrips = totalTrips,
            totalDistanceKm = totalDistM / 1000f,
            totalSavedKm = totalSavedM / 1000f,
            totalFuelCostEgp = totalCost,
            confirmedBumps = confirmedBumps,
            pendingBumps = pendingBumps,
            confirmedShortcuts = confirmedShortcuts
        )
    }

    // --- Custom & Learned Shortcuts ---

    private fun encodePoints(points: List<LatLon>): String {
        val arr = JSONArray()
        for (p in points) {
            arr.put(JSONArray().put(p.lat).put(p.lon))
        }
        return arr.toString()
    }

    private fun decodePoints(json: String): List<LatLon> {
        return try {
            val arr = JSONArray(json)
            val out = ArrayList<LatLon>(arr.length())
            for (i in 0 until arr.length()) {
                val pair = arr.getJSONArray(i)
                out.add(LatLon(pair.getDouble(0), pair.getDouble(1)))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun insertShortcut(shortcut: CustomShortcut): Long {
        val cv = ContentValues().apply {
            put("name", shortcut.name)
            put("points_json", encodePoints(shortcut.points))
            put("distance_m", shortcut.distanceM)
            put("tags", shortcut.tags)
            put("time_bucket_mask", shortcut.timeBucketMask)
            put("hit_count", shortcut.hitCount)
            put("confirmed", if (shortcut.confirmed) 1 else 0)
            put("created_at", shortcut.createdAt)
        }
        return writableDatabase.insert("custom_shortcuts", null, cv)
    }

    fun promoteShortcut(id: Long, timeBucketBit: Int) {
        writableDatabase.execSQL(
            "UPDATE custom_shortcuts SET hit_count = hit_count + 1, confirmed = 1, time_bucket_mask = time_bucket_mask | ? WHERE id = ?",
            arrayOf(timeBucketBit.toString(), id.toString())
        )
    }

    fun deleteShortcut(id: Long) {
        writableDatabase.delete("custom_shortcuts", "id=?", arrayOf(id.toString()))
    }

    fun getAllShortcuts(): List<CustomShortcut> {
        val list = ArrayList<CustomShortcut>()
        readableDatabase.rawQuery(
            "SELECT id, name, points_json, distance_m, tags, time_bucket_mask, hit_count, confirmed, created_at FROM custom_shortcuts ORDER BY confirmed DESC, created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val pts = decodePoints(c.getString(2) ?: "[]")
                if (pts.size < 2) continue
                list.add(
                    CustomShortcut(
                        id = c.getLong(0),
                        name = c.getString(1) ?: "اختصار",
                        points = pts,
                        distanceM = c.getFloat(3),
                        tags = c.getString(4) ?: "",
                        timeBucketMask = c.getInt(5),
                        hitCount = c.getInt(6),
                        confirmed = c.getInt(7) == 1,
                        createdAt = c.getLong(8)
                    )
                )
            }
        }
        return list
    }

    // --- Learned Street Speed Weights by Time Bucket ---

    fun recordEdgeSpeedSample(wayId: Long, timeBucket: Int, speedKmh: Float) {
        if (wayId <= 0L || speedKmh !in 5f..110f) return
        val now = System.currentTimeMillis()
        readableDatabase.rawQuery(
            "SELECT sample_count, avg_speed_kmh FROM edge_stats WHERE way_id=? AND time_bucket=?",
            arrayOf(wayId.toString(), timeBucket.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                val cnt = c.getInt(0).coerceAtLeast(1)
                val oldAvg = c.getFloat(1)
                val newAvg = (oldAvg * minOf(cnt, 20) + speedKmh) / (minOf(cnt, 20) + 1)
                val cv = ContentValues().apply {
                    put("sample_count", cnt + 1)
                    put("avg_speed_kmh", newAvg)
                    put("updated_at", now)
                }
                writableDatabase.update("edge_stats", cv, "way_id=? AND time_bucket=?", arrayOf(wayId.toString(), timeBucket.toString()))
            } else {
                val cv = ContentValues().apply {
                    put("way_id", wayId)
                    put("time_bucket", timeBucket)
                    put("sample_count", 1)
                    put("avg_speed_kmh", speedKmh)
                    put("updated_at", now)
                }
                writableDatabase.insertWithOnConflict("edge_stats", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    fun getEdgeSpeedMap(timeBucket: Int): Map<Long, Float> {
        val map = HashMap<Long, Float>()
        readableDatabase.rawQuery(
            "SELECT way_id, avg_speed_kmh FROM edge_stats WHERE time_bucket=? AND sample_count >= 2",
            arrayOf(timeBucket.toString())
        ).use { c ->
            while (c.moveToNext()) map[c.getLong(0)] = c.getFloat(1)
        }
        return map
    }
}
