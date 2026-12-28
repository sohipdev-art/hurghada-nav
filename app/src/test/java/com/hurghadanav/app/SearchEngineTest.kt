package com.hurghadanav.app

import com.hurghadanav.app.data.PoiItem
import com.hurghadanav.app.util.SearchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEngineTest {

    private val basePois = listOf(
        PoiItem(27.257, 33.811, "Hurghada Marina", "Hurghada Marina", "مارينا", 1, "marina"),
        PoiItem(27.217, 33.817, "Senzo Mall", "Senzo Mall", "مول", 1, "shopping"),
        PoiItem(27.255, 33.830, "Carrefour Hurghada", "Carrefour", "سوبر ماركت", 1, ""),
        PoiItem(27.240, 33.820, "Hilton Hurghada Plaza", "Hilton Hurghada Plaza", "فندق", 1, ""),
        PoiItem(27.235, 33.825, "Mobil Station", "Mobil", "بنزينة", 1, "fuel"),
        PoiItem(27.260, 33.815, "Al Mina Mosque", "Al Mina Mosque", "مسجد", 1, "")
    )

    @Test
    fun arabicQueriesMatchEnglishPoisViaSynonymsAndPhonetics() {
        val senzo = SearchEngine.search(basePois, "سينزو مول", 27.25, 33.81, true)
        assertEquals("Senzo Mall", senzo.first().nameAr)

        val hilton = SearchEngine.search(basePois, "فندق هيلتون", 27.25, 33.81, true)
        assertEquals("Hilton Hurghada Plaza", hilton.first().nameAr)

        val carrefour = SearchEngine.search(basePois, "كارفور", 27.25, 33.81, true)
        assertEquals("Carrefour Hurghada", carrefour.first().nameAr)

        val fuel = SearchEngine.search(basePois, "بنزينة", 27.25, 33.81, true)
        assertEquals("Mobil Station", fuel.first().nameAr)
    }

    @Test
    fun categoryFilterWorksProperly() {
        val hotels = SearchEngine.search(basePois, "", 27.25, 33.81, true, categoryFilter = "hotel")
        assertEquals(1, hotels.size)
        assertEquals("Hilton Hurghada Plaza", hotels.first().nameAr)

        val mosques = SearchEngine.search(basePois, "", 27.25, 33.81, true, categoryFilter = "mosque")
        assertEquals(1, mosques.size)
        assertEquals("Al Mina Mosque", mosques.first().nameAr)
    }

    @Test
    fun cacheInvalidatesWhenSavedPlaceRenamedWithSameListSize() {
        val saved1 = listOf(PoiItem(27.25, 33.81, "بيتي القديم", "", "⭐ محفوظ", 0, isCustomSaved = true)) + basePois
        val r1 = SearchEngine.search(saved1, "بيتي القديم", 27.25, 33.81, true)
        assertTrue(r1.any { it.nameAr == "بيتي القديم" })

        val saved2 = listOf(PoiItem(27.25, 33.81, "الورشة الجديدة", "", "⭐ محفوظ", 0, isCustomSaved = true)) + basePois
        val r2 = SearchEngine.search(saved2, "الورشة الجديدة", 27.25, 33.81, true)
        assertTrue(r2.any { it.nameAr == "الورشة الجديدة" })
        val rOld = SearchEngine.search(saved2, "بيتي القديم", 27.25, 33.81, true)
        assertTrue(rOld.none { it.nameAr == "بيتي القديم" })
    }
}
