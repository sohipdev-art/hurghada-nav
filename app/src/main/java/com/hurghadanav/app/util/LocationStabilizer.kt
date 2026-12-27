package com.hurghadanav.app.util

import android.location.Location
import android.location.LocationManager
import android.os.Build
import com.hurghadanav.app.data.LiveLocationState
import kotlin.math.max

/**
 * Eliminates GPS/Network ping-pong jumps, indoor drift, and ghost speedometer readings (1-11 km/h while stopped).
 * Combines GPS speed accuracy noise floor, monotonic anchor displacement verification, and EMA smoothing.
 */
class LocationStabilizer {
    private var lastPureGpsFixMs: Long = 0L
    private var lastAnchorLoc: Location? = null
    private var lastAnchorElapsedMs: Long = 0L
    private var smoothedSpeedKmh: Float = 0f

    fun filter(loc: Location, current: LiveLocationState): LiveLocationState? {
        val now = System.currentTimeMillis()
        val locElapsedMs = if (loc.elapsedRealtimeNanos > 0L) loc.elapsedRealtimeNanos / 1_000_000L else now

        val isPureGps = loc.provider == LocationManager.GPS_PROVIDER ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                loc.provider == LocationManager.FUSED_PROVIDER && loc.accuracy <= 25f)

        if (isPureGps) {
            if (current.hasGpsFix && !current.isCoarseNetworkFix && loc.accuracy > 60f) {
                return null
            }
            // Only lock out network fallback if pure GPS accuracy is actually usable (<= 45m)
            if (loc.accuracy <= 45f) {
                lastPureGpsFixMs = now
            }
        } else {
            if (lastPureGpsFixMs > 0L) {
                val gpsAgeMs = now - lastPureGpsFixMs
                if (gpsAgeMs < 180_000L) return null
                val distFromPrev = GeoMath.fastDistanceMeters(current.lat, current.lon, loc.latitude, loc.longitude)
                if (distFromPrev < loc.accuracy.coerceAtLeast(120f)) return null
            } else if (current.hasGpsFix && loc.accuracy > current.accuracyM + 20f) {
                val distFromPrev = GeoMath.fastDistanceMeters(current.lat, current.lon, loc.latitude, loc.longitude)
                if (distFromPrev < loc.accuracy) return null
            }
        }

        val cleanSpeedKmh = computeCleanSpeedKmh(loc, locElapsedMs, isPureGps)

        // Stationary anti-drift filter: when speed is 0, hold position steady inside GPS jitter bubble
        if (lastAnchorLoc != null && current.hasGpsFix && !current.isCoarseNetworkFix && isPureGps && cleanSpeedKmh == 0f) {
            val movedM = GeoMath.fastDistanceMeters(current.lat, current.lon, loc.latitude, loc.longitude)
            val jitterThresholdM = (loc.accuracy * 0.80f).coerceIn(10f, 32f)
            if (movedM < jitterThresholdM) {
                return current.copy(
                    speedKmh = 0f,
                    accuracyM = minOf(current.accuracyM, loc.accuracy),
                    isCoarseNetworkFix = false,
                    timestampMs = now
                )
            }
        }

        // Advance kinematic displacement anchor once >= 0.9s elapsed (prevents dual-provider GPS+FUSED < 0.4s bypass!)
        if (isPureGps && (lastAnchorLoc == null || (locElapsedMs - lastAnchorElapsedMs) >= 900L || (locElapsedMs < lastAnchorElapsedMs))) {
            lastAnchorLoc = loc
            lastAnchorElapsedMs = locElapsedMs
        }

        val bearing = if (isPureGps && loc.hasBearing() && cleanSpeedKmh >= 7f) loc.bearing else current.bearing

        return LiveLocationState(
            lat = loc.latitude,
            lon = loc.longitude,
            bearing = bearing,
            speedKmh = cleanSpeedKmh,
            accuracyM = loc.accuracy,
            hasGpsFix = true,
            isCoarseNetworkFix = !isPureGps,
            isAdaptiveLowPower = current.isAdaptiveLowPower,
            timestampMs = now
        )
    }

    private fun computeCleanSpeedKmh(loc: Location, locElapsedMs: Long, isPureGps: Boolean): Float {
        if (!isPureGps || !loc.hasSpeed()) {
            smoothedSpeedKmh = 0f
            return 0f
        }

        val rawSpeedMs = loc.speed.coerceAtLeast(0f)
        var rawKmh = rawSpeedMs * 3.6f

        // 1. Reject GPS Doppler noise using Android's reported speed accuracy (API 26+)
        if (loc.hasSpeedAccuracy() && rawKmh < 12f) {
            val errMs = loc.speedAccuracyMetersPerSecond
            if (errMs > 0f && rawSpeedMs <= errMs * 1.2f) {
                rawKmh = 0f
            }
        }

        // 2. Dead-zone below 3.8 km/h (eliminates 1-3 km/h ghost readings while stationary)
        if (rawKmh < 3.8f) {
            rawKmh = 0f
        }

        // 3. Physical displacement verification for low speeds (3.8 - 11.5 km/h) using monotonic anchor >= 0.9s old
        if (rawKmh in 3.8f..11.5f) {
            val anchor = lastAnchorLoc
            if (anchor == null) {
                rawKmh = 0f
            } else {
                val dtSec = (locElapsedMs - lastAnchorElapsedMs) / 1000f
                if (dtSec in 0.4f..20f) {
                    val movedM = GeoMath.fastDistanceMeters(
                        anchor.latitude, anchor.longitude,
                        loc.latitude, loc.longitude
                    )
                    val dispKmh = (movedM / dtSec) * 3.6f
                    val minRealMoveM = max(4.5f, loc.accuracy * 0.40f).coerceAtMost(14f)
                    if (movedM < minRealMoveM || dispKmh < 3.0f) {
                        rawKmh = 0f
                    }
                } else if (dtSec < 0.4f) {
                    // Dual-provider burst before anchor aged: keep prior smoothed speed instead of admitting spikes
                    return if (smoothedSpeedKmh < 3.5f) 0f else smoothedSpeedKmh
                }
            }
        }

        // 4. Reject impossible single-frame GPS spikes (>160 km/h on Hurghada city roads)
        if (rawKmh > 160f) {
            return smoothedSpeedKmh
        }

        // 5. Smooth EMA when moving, instant snap to 0 when stopped
        smoothedSpeedKmh = when {
            rawKmh == 0f -> 0f
            smoothedSpeedKmh == 0f -> rawKmh
            else -> smoothedSpeedKmh * 0.35f + rawKmh * 0.65f
        }
        return if (smoothedSpeedKmh < 3.5f) 0f else smoothedSpeedKmh
    }

    fun reset() {
        lastPureGpsFixMs = 0L
        lastAnchorLoc = null
        lastAnchorElapsedMs = 0L
        smoothedSpeedKmh = 0f
    }
}
