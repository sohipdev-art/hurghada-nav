package com.hurghadanav.app.data

data class LatLon(val lat: Double, val lon: Double)

enum class HazardType(val dbKey: String, val labelAr: String) {
    BUMP("BUMP", "مطب"),
    POTHOLE("POTHOLE", "حفرة");

    companion object {
        fun fromDb(raw: String?): HazardType = if (raw == "POTHOLE") POTHOLE else BUMP
    }
}

data class SpeedBump(
    val id: Long = 0L,
    val lat: Double,
    val lon: Double,
    val bearing: Float = -1f,
    val note: String = "مطب",
    val confirmed: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val hazardType: HazardType = HazardType.BUMP,
    val hitCount: Int = 1
)

data class SavedPlace(
    val id: Long = 0L,
    val name: String,
    val lat: Double,
    val lon: Double,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

data class AvoidedWay(
    val wayId: Long,
    val reason: String,
    val expiresAt: Long
)

data class TripRecord(
    val id: Long = 0L,
    val startedAt: Long,
    val endedAt: Long,
    val distanceM: Float,
    val baselineDistM: Float,
    val durationSec: Int,
    val stopsCount: Int,
    val avgSpeedKmh: Float,
    val fuelLiters: Float,
    val fuelCostEgp: Float,
    val timeBucket: Int
)

data class DailyStatsSummary(
    val tripsToday: Int,
    val distanceKmToday: Float,
    val savedKmToday: Float,
    val fuelLitersToday: Float,
    val fuelCostEgpToday: Float,
    val savedEgpToday: Float,
    val totalTrips: Int,
    val totalDistanceKm: Float,
    val totalSavedKm: Float,
    val totalFuelCostEgp: Float,
    val confirmedBumps: Int,
    val pendingBumps: Int,
    val confirmedShortcuts: Int
)

data class CustomShortcut(
    val id: Long = 0L,
    val name: String,
    val points: List<LatLon>,
    val distanceM: Float,
    val tags: String = "",
    val timeBucketMask: Int = 0b1111, // bits 0..3 for night/morning/midday/evening
    val hitCount: Int = 1,
    val confirmed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class EdgeStat(
    val wayId: Long,
    val timeBucket: Int,
    val sampleCount: Int,
    val avgSpeedKmh: Float,
    val updatedAt: Long
)

data class PendingGate(
    val id: Long = 0L,
    val sourceApp: String,
    val landmarkName: String,
    val rawText: String,
    val lat: Double,
    val lon: Double,
    val status: Int = 0, // 0=pending, 1=saved, 2=ignored
    val createdAt: Long = System.currentTimeMillis()
)

data class CapturedOrderEvent(
    val sourceApp: String,
    val rawText: String,
    val extractedLandmark: String?,
    val extractedUrl: String?,
    val timestampMs: Long = System.currentTimeMillis()
)

data class WayHit(
    val wayId: Long,
    val name: String,
    val distM: Float
)

data class ImportResult(
    val addedBumps: Int,
    val addedPlaces: Int,
    val addedAvoided: Int,
    val skippedDuplicates: Int,
    val addedShortcuts: Int = 0
)

data class PoiItem(
    val lat: Double,
    val lon: Double,
    val nameAr: String,
    val nameEn: String,
    val category: String,
    val priority: Int = 2,
    val aliases: String = "",
    val isCustomSaved: Boolean = false
)

data class DistrictLabel(
    val lat: Double,
    val lon: Double,
    val name: String
)

enum class TurnType {
    STRAIGHT,
    SLIGHT_RIGHT,
    RIGHT,
    SLIGHT_LEFT,
    LEFT,
    UTURN,
    ROUNDABOUT_STRAIGHT,
    ROUNDABOUT_RIGHT,
    ROUNDABOUT_LEFT,
    ROUNDABOUT_UTURN,
    ARRIVED
}

data class RouteManeuver(
    val nodeIdx: Int,
    val lat: Double,
    val lon: Double,
    val turnType: TurnType,
    val streetName: String,
    val distanceFromStartM: Float,
    val exitNumber: Int = 0
)

data class NavRoute(
    val nodeIndices: IntArray,
    val points: List<LatLon>,
    val pointCumDist: FloatArray,
    val totalDistanceM: Float,
    val estimatedMinutes: Int,
    val maneuvers: List<RouteManeuver>,
    val destinationName: String
)

data class RouteBumpHit(
    val bump: SpeedBump,
    val distanceFromStartM: Float
)

data class LiveLocationState(
    val lat: Double = 27.2579,
    val lon: Double = 33.8116,
    val bearing: Float = 0f,
    val speedKmh: Float = 0f,
    val accuracyM: Float = 999f,
    val hasGpsFix: Boolean = false,
    val isCoarseNetworkFix: Boolean = false,
    val isAdaptiveLowPower: Boolean = false,
    val timestampMs: Long = 0L
)
