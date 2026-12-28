package com.hurghadanav.app.data

import com.hurghadanav.app.util.GeoMath
import org.json.JSONArray
import org.json.JSONObject

object BackupManager {

    private fun isValidCoord(lat: Double, lon: Double): Boolean {
        return lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    }

    fun exportToJson(db: AppDatabase): String {
        val root = JSONObject()
        root.put("version", 3)
        root.put("app", "HurghadaNav")
        root.put("exportedAt", System.currentTimeMillis())

        val bumpsArr = JSONArray()
        for (b in db.getAllBumps()) {
            bumpsArr.put(JSONObject().apply {
                put("lat", b.lat)
                put("lon", b.lon)
                put("bearing", b.bearing.toDouble())
                put("note", b.note)
                put("confirmed", b.confirmed)
                put("createdAt", b.createdAt)
                put("hazardType", b.hazardType.dbKey)
                put("hitCount", b.hitCount)
            })
        }
        root.put("bumps", bumpsArr)

        val placesArr = JSONArray()
        for (p in db.getAllSavedPlaces()) {
            placesArr.put(JSONObject().apply {
                put("name", p.name)
                put("lat", p.lat)
                put("lon", p.lon)
                put("note", p.note)
                put("createdAt", p.createdAt)
            })
        }
        root.put("savedPlaces", placesArr)

        val avoidedArr = JSONArray()
        for (a in db.getAllAvoidedWays()) {
            avoidedArr.put(JSONObject().apply {
                put("wayId", a.wayId)
                put("reason", a.reason)
                put("expiresAt", a.expiresAt)
            })
        }
        root.put("avoidedWays", avoidedArr)

        val shortcutsArr = JSONArray()
        for (s in db.getAllShortcuts()) {
            val ptsArr = JSONArray()
            for (pt in s.points) ptsArr.put(JSONArray().put(pt.lat).put(pt.lon))
            shortcutsArr.put(JSONObject().apply {
                put("name", s.name)
                put("points", ptsArr)
                put("distanceM", s.distanceM.toDouble())
                put("tags", s.tags)
                put("timeBucketMask", s.timeBucketMask)
                put("hitCount", s.hitCount)
                put("confirmed", s.confirmed)
                put("createdAt", s.createdAt)
            })
        }
        root.put("shortcuts", shortcutsArr)

        return root.toString(2)
    }

    fun importFromJson(db: AppDatabase, jsonStr: String): ImportResult {
        val root = JSONObject(jsonStr)
        val now = System.currentTimeMillis()
        var addedBumps = 0
        var addedPlaces = 0
        var addedAvoided = 0
        var addedShortcuts = 0
        var skipped = 0

        db.runInTransaction {
            val existingBumps = db.getAllBumps().toMutableList()
            val bumpsArr = root.optJSONArray("bumps")
            if (bumpsArr != null) {
                for (i in 0 until bumpsArr.length()) {
                    val o = bumpsArr.optJSONObject(i) ?: continue
                    val lat = o.optDouble("lat", Double.NaN)
                    val lon = o.optDouble("lon", Double.NaN)
                    if (!isValidCoord(lat, lon)) { skipped++; continue }
                    val isDup = existingBumps.any {
                        GeoMath.fastDistanceMeters(it.lat, it.lon, lat, lon) < 10f
                    }
                    if (!isDup) {
                        val bump = SpeedBump(
                            lat = lat,
                            lon = lon,
                            bearing = o.optDouble("bearing", -1.0).toFloat(),
                            note = o.optString("note", "مطب").ifBlank { "مطب" },
                            confirmed = o.optBoolean("confirmed", true),
                            createdAt = o.optLong("createdAt", now),
                            hazardType = HazardType.fromDb(o.optString("hazardType", "BUMP")),
                            hitCount = o.optInt("hitCount", 1).coerceAtLeast(1)
                        )
                        val id = db.insertBump(bump)
                        existingBumps.add(bump.copy(id = id))
                        addedBumps++
                    } else skipped++
                }
            }

            val existingPlaces = db.getAllSavedPlaces().toMutableList()
            val placesArr = root.optJSONArray("savedPlaces")
            if (placesArr != null) {
                for (i in 0 until placesArr.length()) {
                    val o = placesArr.optJSONObject(i) ?: continue
                    val name = o.optString("name", "").trim()
                    val lat = o.optDouble("lat", Double.NaN)
                    val lon = o.optDouble("lon", Double.NaN)
                    if (name.isEmpty() || !isValidCoord(lat, lon)) { skipped++; continue }
                    val isDup = existingPlaces.any {
                        it.name == name && GeoMath.fastDistanceMeters(it.lat, it.lon, lat, lon) < 20f
                    }
                    if (!isDup) {
                        val place = SavedPlace(
                            name = name,
                            lat = lat,
                            lon = lon,
                            note = o.optString("note", ""),
                            createdAt = o.optLong("createdAt", now)
                        )
                        val id = db.insertSavedPlace(place)
                        existingPlaces.add(place.copy(id = id))
                        addedPlaces++
                    } else skipped++
                }
            }

            val avoidedArr = root.optJSONArray("avoidedWays")
            if (avoidedArr != null) {
                for (i in 0 until avoidedArr.length()) {
                    val o = avoidedArr.optJSONObject(i) ?: continue
                    val wayId = o.optLong("wayId", -1L)
                    if (wayId <= 0L) { skipped++; continue }
                    val expiresAt = o.optLong("expiresAt", now + 7L * 24L * 3600L * 1000L)
                    if (expiresAt > now) {
                        db.addAvoidedWayAt(wayId, o.optString("reason", "تجنب"), expiresAt)
                        addedAvoided++
                    } else skipped++
                }
            }

            val existingShortcuts = db.getAllShortcuts()
            val shortcutsArr = root.optJSONArray("shortcuts")
            if (shortcutsArr != null) {
                for (i in 0 until shortcutsArr.length()) {
                    val o = shortcutsArr.optJSONObject(i) ?: continue
                    val name = o.optString("name", "اختصار").trim().ifBlank { "اختصار" }
                    val ptsArr = o.optJSONArray("points") ?: continue
                    val pts = ArrayList<LatLon>(ptsArr.length())
                    for (j in 0 until ptsArr.length()) {
                        val pair = ptsArr.optJSONArray(j) ?: continue
                        val lat = pair.optDouble(0, Double.NaN)
                        val lon = pair.optDouble(1, Double.NaN)
                        if (isValidCoord(lat, lon)) pts.add(LatLon(lat, lon))
                    }
                    if (pts.size < 2) { skipped++; continue }
                    val isDup = existingShortcuts.any {
                        it.name == name && GeoMath.fastDistanceMeters(
                            it.points.first().lat, it.points.first().lon, pts.first().lat, pts.first().lon
                        ) < 25f
                    }
                    if (!isDup) {
                        db.insertShortcut(
                            CustomShortcut(
                                name = name,
                                points = pts,
                                distanceM = o.optDouble("distanceM", 0.0).toFloat(),
                                tags = o.optString("tags", ""),
                                timeBucketMask = o.optInt("timeBucketMask", 0b1111),
                                hitCount = o.optInt("hitCount", 1).coerceAtLeast(1),
                                confirmed = o.optBoolean("confirmed", true),
                                createdAt = o.optLong("createdAt", now)
                            )
                        )
                        addedShortcuts++
                    } else skipped++
                }
            }
        }

        return ImportResult(addedBumps, addedPlaces, addedAvoided, skipped, addedShortcuts)
    }
}
