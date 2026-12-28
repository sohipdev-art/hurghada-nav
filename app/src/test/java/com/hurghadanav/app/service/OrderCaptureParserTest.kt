package com.hurghadanav.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderCaptureParserTest {

    @Test
    fun scopesStrictlyToWorkApps() {
        assertTrue(OrderCaptureParser.isSupportedWorkPackage("com.talabat.rider"))
        assertTrue(OrderCaptureParser.isSupportedWorkPackage("sinet.startup.inDriver"))
        assertTrue(OrderCaptureParser.isSupportedWorkPackage("com.didiglobal.driver"))
        assertFalse(OrderCaptureParser.isSupportedWorkPackage("com.whatsapp"))
        assertFalse(OrderCaptureParser.isSupportedWorkPackage("com.android.mms"))
        assertFalse(OrderCaptureParser.isSupportedWorkPackage("com.facebook.orca"))
    }

    @Test
    fun rejectsGenericVagueAddressesAndCasualChat() {
        assertNull(OrderCaptureParser.parseWorkAppText("com.talabat.rider", "الغردقة"))
        assertNull(OrderCaptureParser.parseWorkAppText("com.talabat.rider", "الدهار، قسم أول الغردقة، البحر الأحمر"))
        assertNull(OrderCaptureParser.parseWorkAppText("sinet.startup.inDriver", "تمام يا فندم"))
        assertNull(OrderCaptureParser.parseWorkAppText("com.didiglobal.driver", "شكرا وصلت"))
    }

    @Test
    fun extractsGateLandmarkFromCustomerMessage() {
        val ev = OrderCaptureParser.parseWorkAppText("com.talabat.rider", "أنا مستنيك قدام بوابة فندق هيلتون بلازا")
        assertNotNull(ev)
        assertEquals("طلبات", ev!!.sourceApp)
        assertNotNull(ev.extractedLandmark)
        assertTrue(ev.extractedLandmark!!.contains("بوابة فندق هيلتون"))
        assertNull(ev.extractedUrl)
    }

    @Test
    fun extractsMapsUrlFromRideAppMessage() {
        val ev = OrderCaptureParser.parseWorkAppText(
            "sinet.startup.inDriver",
            "الموقع هنا https://maps.app.goo.gl/xyz987 قدام مول سينزو"
        )
        assertNotNull(ev)
        assertEquals("إن درايف", ev!!.sourceApp)
        assertEquals("https://maps.app.goo.gl/xyz987", ev.extractedUrl)
        assertNotNull(ev.extractedLandmark)
    }
}
