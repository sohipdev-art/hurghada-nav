package com.hurghadanav.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EgyptianTextNormalizerTest {

    @Test
    fun normalizesFrancoArabDeliveryTerms() {
        val out = EgyptianTextNormalizer.normalizeForSpeech("ana 2odam bawabah 3mara 3 gamb saydalia")
        assertTrue(out.contains("قدام"))
        assertTrue(out.contains("بوابة"))
        assertTrue(out.contains("عمارة"))
        assertTrue(out.contains("تلاتة"))
        assertTrue(out.contains("جنب"))
        assertTrue(out.contains("صيدلية"))
    }

    @Test
    fun replacesLinksWithSpokenArabic() {
        val out = EgyptianTextNormalizer.normalizeForSpeech("المكان أهو https://maps.app.goo.gl/abc123")
        assertTrue(out.contains("رابط موقع"))
        assertTrue(!out.contains("https://"))
    }

    @Test
    fun handlesArabicAbbreviationsAndEmptyInput() {
        assertEquals("", EgyptianTextNormalizer.normalizeForSpeech("   "))
        val out = EgyptianTextNormalizer.normalizeForSpeech("ش النصر ع 5 ب 2")
        assertTrue(out.contains("شارع"))
        assertTrue(out.contains("عمارة"))
        assertTrue(out.contains("خمسة"))
        assertTrue(out.contains("بوابة"))
        assertTrue(out.contains("اتنين"))
    }
}
