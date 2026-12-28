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
    fun parsesSearchApiQueryCoordinates() {
        val url = "https://www.google.com/maps/search/?api=1&query=27.244909%2C33.826248"
        val coords = LocationIntentParser.extractExactPinFromUrl(url)
        assertNotNull(coords)
        assertEquals(27.244909, coords!!.lat, 0.0001)
        assertEquals(33.826248, coords.lon, 0.0001)
    }

    @Test
    fun prefersExactPin8m2And3d4dOverCameraAtPair() {
        val url = "https://www.google.com/maps/place/Vodafone/@27.2560,33.8270,15z/data=!4m7!3m6!1s0x1452876775c15f17:0x7e4d12f1d6c92c12!8m2!3d27.244909!4d33.826248"
        val coords = LocationIntentParser.extractExactPinFromUrl(url)
        assertNotNull(coords)
        assertEquals(27.244909, coords!!.lat, 0.0001)
        assertEquals(33.826248, coords.lon, 0.0001)
    }

    @Test
    fun neverTreatsCameraViewportAsExactPin() {
        val url = "https://www.google.com/maps/place/Vodafone/@27.2560,33.8270,15z/data=!4m2!3m1!1s0x1452876775c15f17:0x7e4d12f1d6c92c12"
        assertNull(LocationIntentParser.extractExactPinFromUrl(url))
        assertNull(LocationIntentParser.extractTightPlaceCameraCoords(url))
        assertEquals("0x1452876775c15f17:0x7e4d12f1d6c92c12", LocationIntentParser.extractFtid(url))
        assertEquals("9100951251885566994", LocationIntentParser.extractCidDecimal(url))
    }

    @Test
    fun handlesUnsignedHighBitCidUsingBigInteger() {
        val url = "https://maps.google.com/?q=Vodafone&ftid=0x1452876775c15f17:0x8e4d12f1d6c92c12"
        assertEquals("10253872756492413970", LocationIntentParser.extractCidDecimal(url))
    }

    @Test
    fun sharedShortGoogleLinkNeverSilentlyGeocodesByName() {
        val parsed = LocationIntentParser.parseText("Vodafone\nhttps://maps.app.goo.gl/AbCdEf123", allowNetwork = false)
        assertTrue(parsed is ParsedLocationIntent.NeedsWebView)
        assertEquals("Vodafone", (parsed as ParsedLocationIntent.NeedsWebView).hintLabel)
    }

    @Test
    fun rejectsMultiMarkerSearchStaticmapMidpoint() {
        val html = """
            <meta content="https://maps.google.com/maps/api/staticmap?center=27.25169359%2C33.79590001&amp;zoom=12&amp;size=200x200&amp;markers=27.244909,33.826248%7C27.2523788,33.8145228%7C27.2578192,33.8185238&amp;sensor=false" property="og:image">
        """.trimIndent()
        assertNull(LocationIntentParser.extractExactPinFromHtml(html))
    }

    @Test
    fun rejectsRandomBundleCoordsAndCameraEchoInHtml() {
        val html = """
            <script>window.APP_INITIALIZATION_STATE=[[[12345.0,33.8270,27.2560],[null,null,27.2560,33.8270]]];
            var other="27.25740,33.82767";</script>
            <meta content="https://maps.google.com/maps/api/staticmap?center=27.2560%2C33.8270&amp;zoom=17&amp;size=900x900" property="og:image">
        """.trimIndent()
        val cam = LocationIntentParser.extractEgyptCoords("27.2560,33.8270")
        assertNull(LocationIntentParser.extractExactPinFromHtml(html, cameraToIgnore = cam))
    }

    @Test
    fun acceptsAuthoritativeZoom17SinglePlaceStaticmap() {
        val html = """
            <meta content="https://maps.google.com/maps/api/staticmap?center=27.244909%2C33.826248&amp;zoom=17&amp;size=900x900&amp;language=en&amp;sensor=false" property="og:image">
        """.trimIndent()
        val coords = LocationIntentParser.extractExactPinFromHtml(html)
        assertNotNull(coords)
        assertEquals(27.244909, coords!!.lat, 0.0001)
        assertEquals(33.826248, coords.lon, 0.0001)
    }

    @Test
    fun parsesJsEscapedWebViewPayload() {
        val payload = """"https:\/\/www.google.com\/maps\/search\/?api\u003d1\u0026query\u003d27.23456%2C33.81234""""
        val coords = LocationIntentParser.extractExactPinFromAnyUrlOrHtml(payload)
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
