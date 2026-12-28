package com.hurghadanav.app.util

import com.hurghadanav.app.data.PoiItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickStopFinderTest {

    @Test
    fun findsNearestFuelAndFiltersOutPhoneRepairFromMechanic() {
        val pois = listOf(
            PoiItem(27.2500, 33.8100, "طوطال النصر", "Total", "بنزينة"),
            PoiItem(27.2700, 33.8100, "موبيل الأحياء", "Mobil", "بنزينة"),
            PoiItem(27.2480, 33.8100, "Phone Repair", "Phone Repair", "مكان"),
            PoiItem(27.2510, 33.8100, "ميكانيكي موتوسيكل", "Moto Mechanic", "ورشة"),
            PoiItem(27.2490, 33.8110, "سعد أمان للإطارات والبطاريات", "Saad Tires", "مكان")
        )
        val fuels = QuickStopFinder.findNearest(pois, QuickStopKind.FUEL, 27.2490, 33.8100)
        assertEquals(2, fuels.size)
        assertEquals("طوطال النصر", fuels.first().nameAr)

        val mechanics = QuickStopFinder.findNearest(pois, QuickStopKind.MECHANIC, 27.2490, 33.8100)
        assertEquals(2, mechanics.size)
        assertTrue(mechanics.none { it.nameEn.contains("Phone") })
        assertEquals("سعد أمان للإطارات والبطاريات", mechanics.first().nameAr)
    }
}
