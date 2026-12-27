package com.hurghadanav.app

import com.hurghadanav.app.util.LocationIntentParser
import com.hurghadanav.app.util.ParsedLocationIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationIntentParserTest {

    @Test
    fun parsesDirectGeoUriAndPinCoordinates() {
        val parsed = LocationIntentParser.parseText("geo:27.2579,33.8116?q=Marina", allowNetwork = false)
        assertTrue(parsed is ParsedLocationIntent.Coordinates)
        val c = parsed as ParsedLocationIntent.Coordinates
        assertEquals(27.2579, c.latLon.lat, 0.0001)
        assertEquals(33.8116, c.latLon.lon, 0.0001)
    }

    @Test
    fun prefersExactPin3d4dOverCameraAtPair() {
        val url = "https://www.google.com/maps/place/Senzo+Mall/@27.2500,33.8100,15z/data=!3m1!4b1!3d27.1812!4d33.8224"
        val coords = LocationIntentParser.extractEgyptCoords(url)
        assertNotNull(coords)
        assertEquals(27.1812, coords!!.lat, 0.0001)
        assertEquals(33.8224, coords.lon, 0.0001)
    }

    @Test
    fun parsesJsEscapedWebViewPayload() {
        val payload = """"https:\/\/www.google.com\/maps\/search\/?api\u003d1\u0026query\u003d27.23456%2C33.81234""""
        val coords = LocationIntentParser.extractCoordsFromAnyUrlOrHtml(payload)
        assertNotNull(coords)
        assertEquals(27.23456, coords!!.lat, 0.0001)
        assertEquals(33.81234, coords.lon, 0.0001)
    }

    @Test
    fun rejectsCoordinatesOutsideEgypt() {
        assertNull(LocationIntentParser.extractEgyptCoords("https://maps.google.com/?q=48.8566,2.3522"))
    }

    @Test
    fun shortensAddressRemovingPostalSuffixes() {
        assertEquals(
            "Senzo Mall",
            LocationIntentParser.shortenAddressLabel("Senzo Mall, Hurghada 2, Red Sea Governorate 1972404")
        )
        assertEquals(
            "مسجد الميناء",
            LocationIntentParser.shortenAddressLabel("مسجد الميناء، الغردقة، البحر الأحمر")
        )
    }
}
