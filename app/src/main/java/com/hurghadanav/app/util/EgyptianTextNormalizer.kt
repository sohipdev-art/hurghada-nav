package com.hurghadanav.app.util

/**
 * Normalizes Egyptian Arabic delivery/ride-hailing chat messages (abbreviations, numbers, Franco-Arab words)
 * into clean, natural spoken Arabic for offline TTS playback.
 */
object EgyptianTextNormalizer {

    private val wordMap = mapOf(
        "bawabah" to "بوابة",
        "bawaba" to "بوابة",
        "bwaba" to "بوابة",
        "gate" to "بوابة",
        "emara" to "عمارة",
        "3mara" to "عمارة",
        "3emara" to "عمارة",
        "sha2a" to "شقة",
        "shaqa" to "شقة",
        "dor" to "دور",
        "door" to "دور",
        "gamb" to "جنب",
        "ganb" to "جنب",
        "odam" to "قدام",
        "2odam" to "قدام",
        "fandoq" to "فندق",
        "hotel" to "فندق",
        "mall" to "مول",
        "madkhal" to "مدخل",
        "share3" to "شارع",
        "sh" to "شارع",
        "st" to "شارع",
        "midan" to "ميدان",
        "saydalia" to "صيدلية",
        "pharmacy" to "صيدلية",
        "masged" to "مسجد",
        "mosque" to "مسجد",
        "mostashfa" to "مستشفى",
        "hospital" to "مستشفى",
        "market" to "ماركت",
        "supermarket" to "سوبر ماركت",
        "w" to "و",
        "fi" to "في",
        "fe" to "في",
        "el" to "ال",
        "al" to "ال",
        "hurghada" to "الغردقة",
        "dahar" to "الدهار",
        "kawther" to "الكوثر",
        "sakkala" to "السقالة",
        "mamsha" to "الممشى",
        "marina" to "المارينا",
        "senzo" to "سينزو",
        "carrefour" to "كارفور",
        "hilton" to "هيلتون",
        "sheraton" to "شيراتون",
        "كم" to "كيلو متر",
        "م" to "متر",
        "ش" to "شارع",
        "ع" to "عمارة",
        "ب" to "بوابة",
        "د" to "دور"
    )

    private val numWords = mapOf(
        "0" to "صفر", "1" to "واحد", "2" to "اتنين", "3" to "تلاتة",
        "4" to "أربعة", "5" to "خمسة", "6" to "ستة", "7" to "سبعة",
        "8" to "تمانية", "9" to "تسعة", "10" to "عشرة"
    )

    fun normalizeForSpeech(raw: String): String {
        val cleaned = raw
            .replace(Regex("""https?://\S+"""), "رابط موقع")
            .replace(Regex("""geo:\S+"""), "إحداثيات موقع")
            .replace(Regex("""[•|/_\\]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isEmpty()) return ""

        val tokens = cleaned.split(' ')
        val out = ArrayList<String>(tokens.size)
        for (t in tokens) {
            val low = t.lowercase().trim(',', '.', '!', '?', ':', ';')
            when {
                wordMap.containsKey(low) -> out.add(wordMap[low]!!)
                numWords.containsKey(low) -> out.add(numWords[low]!!)
                else -> out.add(t)
            }
        }
        return out.joinToString(" ")
    }
}
