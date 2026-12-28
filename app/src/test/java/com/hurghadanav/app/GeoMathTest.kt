package com.hurghadanav.app

import com.hurghadanav.app.util.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GeoMathTest {

    @Test
    fun distanceAndOffsetAreConsistent() {
        val startLat = 27.2579
        val startLon = 33.8116
        val target = GeoMath.offsetPoint(startLat, startLon, 90f, 100.0)
        val dist = GeoMath.fastDistanceMeters(startLat, startLon, target.lat, target.lon)
        assertEquals(100f, dist, 0.5f)
        val bearing = GeoMath.bearingDegrees(startLat, startLon, target.lat, target.lon)
        assertEquals(90f, bearing, 0.5f)
    }

    @Test
    fun angleDeltaWrapsCorrectlyAcrossNorth() {
        assertEquals(20f, GeoMath.angleDelta(350f, 10f), 0.01f)
        assertEquals(-20f, GeoMath.angleDelta(10f, 350f), 0.01f)
        assertEquals(180f, abs(GeoMath.angleDelta(0f, 180f)), 0.01f)
    }

    @Test
    fun projectOntoSegmentClampsAndMeasuresPerpendicular() {
        val aLat = 27.2500
        val aLon = 33.8100
        val bLat = 27.2500
        val bLon = 33.8200
        val midOffset = GeoMath.offsetPoint(27.2500, 33.8150, 0f, 25.0)
        val proj = GeoMath.projectOntoSegment(midOffset.lat, midOffset.lon, aLat, aLon, bLat, bLon)
        assertEquals(25f, proj.distM, 0.5f)
        assertEquals(0.5, proj.t, 0.01)

        val before = GeoMath.projectOntoSegment(27.2500, 33.8000, aLat, aLon, bLat, bLon)
        assertEquals(0.0, before.t, 0.0001)
    }

    @Test
    fun normalizeArabicHandlesVariantsAndDiacritics() {
        assertEquals("المكتبه", GeoMath.normalizeArabic("المَكتَبة"))
        assertEquals("احمد علي", GeoMath.normalizeArabic("أحمد   على"))
        assertEquals("الشارع العام", GeoMath.normalizeArabic("الشارع/العام"))
        assertTrue(GeoMath.normalizeArabic("إبراهيم").startsWith("اب"))
    }
}
