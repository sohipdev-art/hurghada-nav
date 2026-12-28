package com.hurghadanav.app.util

import com.hurghadanav.app.data.PoiItem

enum class QuickStopKind(val labelAr: String) {
    FUEL("بنزينة"),
    PHARMACY("صيدلية"),
    MECHANIC("ميكانيكي"),
    MOSQUE("مسجد")
}

object QuickStopFinder {

    private val NON_VEHICLE_REPAIR = listOf("phone", "موبايل", "تليفون", "shoe", "حذاء", "bag", "شنط", "air conditioner", "تكييف", "ac ")
    private val VEHICLE_REPAIR_KEYS = listOf("ميكانيك", "ورشة", "إطارات", "اطارات", "كاوتش", "موتوسيكل", "honda", "auto", "garage", "غبور", "سيارات", "motorcycle", "tire", "tyre")

    fun matches(poi: PoiItem, kind: QuickStopKind): Boolean {
        val cat = poi.category.lowercase()
        val blob = "${poi.nameAr} ${poi.nameEn} ${poi.category} ${poi.aliases}".lowercase()
        return when (kind) {
            QuickStopKind.FUEL -> cat.contains("بنزين") || cat.contains("وقود") || blob.contains("fuel") || blob.contains("petrol")
            QuickStopKind.PHARMACY -> cat.contains("صيدل") || blob.contains("pharmacy")
            QuickStopKind.MOSQUE -> cat.contains("مسجد") || cat.contains("جامع") || blob.contains("mosque") || blob.contains("moschee")
            QuickStopKind.MECHANIC -> {
                if (NON_VEHICLE_REPAIR.any { blob.contains(it) }) return false
                VEHICLE_REPAIR_KEYS.any { blob.contains(it) }
            }
        }
    }

    fun findNearest(
        pois: List<PoiItem>,
        kind: QuickStopKind,
        refLat: Double,
        refLon: Double,
        limit: Int = 12
    ): List<PoiItem> {
        return pois
            .asSequence()
            .filter { matches(it, kind) }
            .sortedBy { GeoMath.fastDistanceMeters(refLat, refLon, it.lat, it.lon) }
            .take(limit)
            .toList()
    }
}
