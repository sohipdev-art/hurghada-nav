package com.hurghadanav.app.util

import com.hurghadanav.app.data.AppDatabase
import com.hurghadanav.app.data.CustomShortcut
import com.hurghadanav.app.data.LatLon
import com.hurghadanav.app.data.LiveLocationState
import com.hurghadanav.app.data.TripRecord
import com.hurghadanav.app.map.HurghadaMapData
import java.util.Calendar
import kotlin.math.abs

/**
 * Tracks trip breadcrumbs, stops, and manual/voice shortcut recording in RAM only,
 * deferring all SQLite writes until trip end / Work Mode stop to preserve battery and flash wear.
 */
class RouteLearningManager {

    companion object {
        const val DEFAULT_KM_PER_LITER = 32f   // Typical Hurghada delivery motorcycle/scooter
        const val DEFAULT_FUEL_PRICE_EGP = 15.75f

        /**
         * 0 = Late night (00–05:59)
         * 1 = Morning (06–11:59)
         * 2 = Midday / Market peak (12–17:59)
         * 3 = Evening rush (18–23:59)
         */
        fun timeBucketFor(timestampMs: Long = System.currentTimeMillis()): Int {
            val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
            return when (cal.get(Calendar.HOUR_OF_DAY)) {
                in 0..5 -> 0
                in 6..11 -> 1
                in 12..17 -> 2
                else -> 3
            }
        }

        fun timeBucketLabelAr(bucket: Int): String = when (bucket) {
            0 -> "ليل (سالك)"
            1 -> "صباح (مدارس)"
            2 -> "ضهر (سوق)"
            else -> "مساء (زحمة)"
        }

        fun polylineDistanceM(points: List<LatLon>): Float {
            if (points.size < 2) return 0f
            var total = 0f
            for (i in 1 until points.size) {
                total += GeoMath.fastDistanceMeters(
                    points[i - 1].lat, points[i - 1].lon,
                    points[i].lat, points[i].lon
                )
            }
            return total
        }

        /** Simplifies dense GPS points using minimum spacing so stored JSON stays tiny. */
        fun downsamplePoints(raw: List<LatLon>, minStepM: Float = 10f): List<LatLon> {
            if (raw.size <= 2) return raw
            val out = ArrayList<LatLon>(raw.size / 2 + 2)
            out.add(raw.first())
            for (i in 1 until raw.lastIndex) {
                val prev = out.last()
                val cur = raw[i]
                if (GeoMath.fastDistanceMeters(prev.lat, prev.lon, cur.lat, cur.lon) >= minStepM) {
                    out.add(cur)
                }
            }
            out.add(raw.last())
            return out
        }
    }

    private data class Breadcrumb(
        val lat: Double,
        val lon: Double,
        val speedKmh: Float,
        val timestampMs: Long
    )

    private val breadcrumbs = ArrayList<Breadcrumb>(256)
    private var tripStartMs: Long = 0L
    private var tripDistM: Float = 0f
    private var baselineDistM: Float = 0f
    private var stopsCount: Int = 0
    private var wasMovingFast = false
    private var stoppedSinceMs = 0L
    private var lastStopCounted = false

    // Manual / Voice shortcut recording state
    var isRecordingShortcut: Boolean = false
        private set
    private val shortcutPoints = ArrayList<LatLon>(64)

    fun resetTrip(plannedBaselineDistM: Float = 0f) {
        breadcrumbs.clear()
        tripStartMs = System.currentTimeMillis()
        tripDistM = 0f
        baselineDistM = plannedBaselineDistM.coerceAtLeast(0f)
        stopsCount = 0
        wasMovingFast = false
        stoppedSinceMs = 0L
        lastStopCounted = false
    }

    fun setPlannedBaselineDistance(distM: Float) {
        if (distM > baselineDistM) baselineDistM = distM
    }

    fun onLocationTick(loc: LiveLocationState) {
        if (!loc.hasGpsFix || loc.isCoarseNetworkFix || loc.accuracyM > 35f) return
        val now = if (loc.timestampMs > 0L) loc.timestampMs else System.currentTimeMillis()
        if (tripStartMs == 0L) tripStartMs = now

        // Track stops cleanly (moving >= 10 km/h -> stopped < 3 km/h for >= 10s)
        if (loc.speedKmh >= 10f) {
            wasMovingFast = true
            stoppedSinceMs = 0L
            lastStopCounted = false
        } else if (wasMovingFast && loc.speedKmh < 3f) {
            if (stoppedSinceMs == 0L) {
                stoppedSinceMs = now
            } else if (!lastStopCounted && now - stoppedSinceMs >= 10_000L) {
                stopsCount++
                lastStopCounted = true
            }
        }

        val last = breadcrumbs.lastOrNull()
        val movedM = if (last != null) {
            GeoMath.fastDistanceMeters(last.lat, last.lon, loc.lat, loc.lon)
        } else {
            999f
        }

        if (last == null || movedM >= 12f || (now - last.timestampMs >= 5000L && movedM >= 5f)) {
            if (last != null && movedM in 2f..250f) {
                tripDistM += movedM
            }
            if (breadcrumbs.size >= 1500) {
                // Keep buffer bounded during ultra-long shifts
                breadcrumbs.removeAt(0)
            }
            breadcrumbs.add(Breadcrumb(loc.lat, loc.lon, loc.speedKmh, now))
        }

        if (isRecordingShortcut) {
            val spLast = shortcutPoints.lastOrNull()
            if (spLast == null || GeoMath.fastDistanceMeters(spLast.lat, spLast.lon, loc.lat, loc.lon) >= 6f) {
                if (shortcutPoints.size < 400) {
                    shortcutPoints.add(LatLon(loc.lat, loc.lon))
                }
            }
        }
    }

    fun startShortcutRecording(currentLoc: LiveLocationState? = null) {
        shortcutPoints.clear()
        isRecordingShortcut = true
        if (currentLoc != null && currentLoc.hasGpsFix) {
            shortcutPoints.add(LatLon(currentLoc.lat, currentLoc.lon))
        }
    }

    fun cancelShortcutRecording() {
        isRecordingShortcut = false
        shortcutPoints.clear()
    }

    fun finishShortcutRecording(
        db: AppDatabase,
        name: String,
        tags: String = "",
        currentLoc: LiveLocationState? = null
    ): CustomShortcut? {
        if (!isRecordingShortcut) return null
        if (currentLoc != null && currentLoc.hasGpsFix) {
            val last = shortcutPoints.lastOrNull()
            if (last == null || GeoMath.fastDistanceMeters(last.lat, last.lon, currentLoc.lat, currentLoc.lon) >= 4f) {
                shortcutPoints.add(LatLon(currentLoc.lat, currentLoc.lon))
            }
        }
        isRecordingShortcut = false
        val simplified = downsamplePoints(shortcutPoints, 8f)
        shortcutPoints.clear()
        if (simplified.size < 2) return null
        val distM = polylineDistanceM(simplified)
        if (distM < 25f) return null

        val bucketBit = 1 shl timeBucketFor()
        val shortcut = CustomShortcut(
            name = name.trim().ifBlank { "اختصار محفوظ" },
            points = simplified,
            distanceM = distM,
            tags = tags.trim(),
            timeBucketMask = bucketBit or 0b1111, // manually recorded shortcuts default usable all day
            hitCount = 1,
            confirmed = true
        )
        val id = db.insertShortcut(shortcut)
        return shortcut.copy(id = id)
    }

    /**
     * Flushes the completed trip record, street edge speeds by time bucket,
     * and auto-discovers repeated unmapped shortcuts (>= 2 matching passes).
     */
    fun flushTripAndLearn(
        db: AppDatabase,
        mapData: HurghadaMapData?,
        kmPerLiter: Float = DEFAULT_KM_PER_LITER,
        fuelPriceEgp: Float = DEFAULT_FUEL_PRICE_EGP
    ): Boolean {
        val now = System.currentTimeMillis()
        val durationSec = if (tripStartMs > 0L) ((now - tripStartMs) / 1000L).toInt() else 0
        val recordedDistM = tripDistM
        val crumbs = ArrayList(breadcrumbs)
        resetTrip(0f)

        if (recordedDistM < 150f || durationSec < 20 || crumbs.size < 4) {
            return false
        }

        val bucket = timeBucketFor(now)
        val safeKmPerL = kmPerLiter.coerceAtLeast(5f)
        val distKm = recordedDistM / 1000f
        val liters = distKm / safeKmPerL
        val costEgp = liters * fuelPriceEgp
        val avgSpd = (distKm / (durationSec / 3600f)).coerceIn(0f, 120f)
        // If no explicit route baseline was tracked, estimate conservative 0 saved so we never inflate savings
        val baseDist = if (baselineDistM >= recordedDistM * 0.6f) baselineDistM else recordedDistM

        db.runInTransaction {
            db.insertTrip(
                TripRecord(
                    startedAt = now - durationSec * 1000L,
                    endedAt = now,
                    distanceM = recordedDistM,
                    baselineDistM = baseDist,
                    durationSec = durationSec,
                    stopsCount = stopsCount,
                    avgSpeedKmh = avgSpd,
                    fuelLiters = liters,
                    fuelCostEgp = costEgp,
                    timeBucket = bucket
                )
            )

            // Deferred edge speed learning by time bucket
            if (mapData != null) {
                var offMapRun = ArrayList<LatLon>()
                fun commitOffMapShortcutIfUseful() {
                    if (offMapRun.size >= 4) {
                        val simplified = downsamplePoints(offMapRun, 10f)
                        val d = polylineDistanceM(simplified)
                        val direct = GeoMath.fastDistanceMeters(
                            simplified.first().lat, simplified.first().lon,
                            simplified.last().lat, simplified.last().lon
                        )
                        // Ignore GPS wobble loops; keep genuine cutting paths (120m..900m)
                        if (d in 120f..900f && direct >= d * 0.55f) {
                            val existing = db.getAllShortcuts().firstOrNull { s ->
                                val sStart = s.points.first()
                                val sEnd = s.points.last()
                                (GeoMath.fastDistanceMeters(sStart.lat, sStart.lon, simplified.first().lat, simplified.first().lon) <= 35f &&
                                    GeoMath.fastDistanceMeters(sEnd.lat, sEnd.lon, simplified.last().lat, simplified.last().lon) <= 35f) ||
                                    (GeoMath.fastDistanceMeters(sStart.lat, sStart.lon, simplified.last().lat, simplified.last().lon) <= 35f &&
                                        GeoMath.fastDistanceMeters(sEnd.lat, sEnd.lon, simplified.first().lat, simplified.first().lon) <= 35f)
                            }
                            if (existing != null) {
                                db.promoteShortcut(existing.id, 1 shl bucket)
                            } else {
                                db.insertShortcut(
                                    CustomShortcut(
                                        name = "اختصار مكتشف تلقائياً",
                                        points = simplified,
                                        distanceM = d,
                                        tags = "مكتشف",
                                        timeBucketMask = 1 shl bucket,
                                        hitCount = 1,
                                        confirmed = false
                                    )
                                )
                            }
                        }
                    }
                    offMapRun = ArrayList()
                }

                for (i in crumbs.indices) {
                    val c = crumbs[i]
                    val hit = mapData.findNearestWayInfo(c.lat, c.lon)
                    if (hit != null && hit.distM <= 26f && hit.wayId > 0L) {
                        commitOffMapShortcutIfUseful()
                        if (c.speedKmh in 6f..100f) {
                            db.recordEdgeSpeedSample(hit.wayId, bucket, c.speedKmh)
                        }
                    } else if (hit == null || hit.distM > 32f) {
                        // Off-graph path candidate (alley/dirt shortcut)
                        if (c.speedKmh in 5f..65f) {
                            offMapRun.add(LatLon(c.lat, c.lon))
                        }
                    }
                }
                commitOffMapShortcutIfUseful()
            }
        }
        return true
    }

    /** Computes a simple road cost multiplier biased by the rider's real speed history for this time bucket. */
    fun learnedMultiplier(avgSpeedKmh: Float, nominalSpeedKmh: Float): Float {
        if (avgSpeedKmh <= 1f || nominalSpeedKmh <= 1f) return 1.0f
        val ratio = nominalSpeedKmh / avgSpeedKmh.coerceIn(7f, 65f)
        // Mildly prefer consistently faster streets and penalize congested ones without breaking shortest path
        return ratio.coerceIn(0.82f, 1.55f)
    }

    fun hasMeaningfulTrip(): Boolean = tripDistM >= 150f && breadcrumbs.size >= 4
    fun currentTripDistanceM(): Float = tripDistM
    fun currentShortcutPointCount(): Int = shortcutPoints.size
}
