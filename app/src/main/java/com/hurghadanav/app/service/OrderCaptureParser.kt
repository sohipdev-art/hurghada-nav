package com.hurghadanav.app.service

import com.hurghadanav.app.data.CapturedOrderEvent
import kotlinx.coroutines.flow.MutableSharedFlow

object OrderCaptureBus {
    val events = MutableSharedFlow<CapturedOrderEvent>(extraBufferCapacity = 8)
}

/**
 * Lightweight regex filter & landmark extractor for Talabat, inDrive, and DiDi notifications/chats.
 * Strictly ignores casual chat ("تمام", "وصلت", "شكرا") and vague generic Hurghada area names
 * ("الدهار", "قسم أول", "الغردقة") so only real gates, landmarks, and location links surface.
 */
object OrderCaptureParser {

    val SUPPORTED_PACKAGES: Set<String> = setOf(
        // Talabat
        "com.talabat",
        "com.talabat.rider",
        "com.logistics.rider.talabat",
        "com.deliveryhero.roadrunner",
        // inDrive
        "sinet.startup.inDriver",
        "com.indrive",
        // DiDi
        "com.didiglobal.passenger",
        "com.sdu.didi.gsui",
        "com.didiglobal.driver"
    )

    private val URL_REGEX = Regex("""(https?://[^\s<>"']+|geo:[^\s<>"']+)""", RegexOption.IGNORE_CASE)

    private val VAGUE_EXACT = setOf(
        "الغردقة", "الغردقه", "غردقة", "غردقه", "البحر الأحمر", "البحر الاحمر",
        "قسم أول", "قسم اول", "قسم ثان", "قسم تان", "قسم ثان الغردقة", "قسم أول الغردقة",
        "الدهار", "دهار", "السقالة", "السقاله", "الكوثر", "كوثر", "الأحياء", "الاحياء",
        "hurghada", "red sea", "red sea governorate", "egypt", "el dahar", "dahar",
        "sakkala", "el kawther", "el ahyaa", "مصر", "تمام", "شكرا", "شكراً", "وصلت",
        "ماشي", "اوك", "ok", "okay", "thanks", "thank you", "السلام عليكم", "الو", "ألو", "فندم", "يا فندم", "حاضر"
    )

    private val DELIVERY_KEYWORD_REGEX = Regex(
        """(بواب[ةه]|مدخل|عمارة|عماره|برج|فيلا|شاليه|فندق|منتجع|قرية|قريه|كمبوند|مول|مستشفى|مستشفي|عيادة|عياده|صيدلية|صيدليه|مسجد|جامع|كنيسة|كنيسه|مدرسة|مدرسه|نادي|ماركت|بنزينة|بنزينه|ميدان|موقف|محطة|محطه|قدام|أمام|امام|جنب|بجوار|خلف|وراء|ناصية|ناصيه|تقاطع|شارع|gate|entrance|lobby|hotel|resort|mall|hospital|pharmacy|mosque|compound|building|tower|villa|front of|next to|beside|behind|near|opposite|street)""",
        RegexOption.IGNORE_CASE
    )

    private val LANDMARK_CAPTURE_REGEX = Regex(
        """((?:بواب[ةه]|مدخل|فندق|منتجع|مول|مستشفى|مستشفي|صيدلية|صيدليه|مسجد|جامع|كنيسة|كنيسه|كمبوند|عمارة|عماره|برج|فيلا|نادي|ميدان|موقف|ماركت|gate|hotel|resort|mall|hospital|pharmacy|mosque|compound|tower|building)\s+[^\n،,؛;|.!?]{2,42})""",
        RegexOption.IGNORE_CASE
    )

    fun appDisplayName(pkg: String): String = when {
        pkg.contains("talabat", ignoreCase = true) || pkg.contains("roadrunner", ignoreCase = true) -> "طلبات"
        pkg.contains("indriv", ignoreCase = true) -> "إن درايف"
        pkg.contains("didi", ignoreCase = true) -> "DiDi"
        else -> "تطبيق شغل"
    }

    fun isSupportedWorkPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return SUPPORTED_PACKAGES.contains(pkg) ||
            pkg.contains("talabat", ignoreCase = true) ||
            pkg.contains("indriv", ignoreCase = true) ||
            pkg.contains("didi", ignoreCase = true)
    }

    fun isGenericVagueAddress(raw: String): Boolean {
        val clean = raw.trim().lowercase()
            .replace(Regex("""[،,.\-_/]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (clean.length < 3) return true
        if (VAGUE_EXACT.contains(clean)) return true
        // Strip digits/postal code and re-check (e.g. "الغردقة، البحر الأحمر 1972404")
        val noNums = clean.replace(Regex("""\d+"""), "").trim()
        val parts = noNums.split(" ").filter { it.isNotEmpty() }
        if (parts.isEmpty()) return true
        return parts.all { VAGUE_EXACT.contains(it) || it in setOf("قسم", "أول", "اول", "ثان", "البحر", "الأحمر", "الاحمر", "محافظة", "محافظه", "governorate", "first", "second") }
    }

    fun parseWorkAppText(sourcePkg: String, rawText: String): CapturedOrderEvent? {
        val trimmed = rawText.trim()
        if (trimmed.length < 3) return null

        val url = URL_REGEX.find(trimmed)?.value?.trimEnd('.', ',', ';', ')')
        if (url != null) {
            val hint = extractLandmarkHint(trimmed.replace(url, " "))
            return CapturedOrderEvent(
                sourceApp = appDisplayName(sourcePkg),
                rawText = trimmed.take(260),
                extractedLandmark = hint,
                extractedUrl = url
            )
        }

        if (isGenericVagueAddress(trimmed)) return null
        if (!DELIVERY_KEYWORD_REGEX.containsMatchIn(trimmed)) return null

        val landmark = extractLandmarkHint(trimmed)
        if (landmark != null && isGenericVagueAddress(landmark)) return null

        return CapturedOrderEvent(
            sourceApp = appDisplayName(sourcePkg),
            rawText = trimmed.take(260),
            extractedLandmark = landmark ?: trimmed.take(48),
            extractedUrl = null
        )
    }

    fun extractLandmarkHint(text: String): String? {
        val clean = text.replace(Regex("""\s+"""), " ").trim()
        if (clean.length < 3) return null
        LANDMARK_CAPTURE_REGEX.find(clean)?.let { m ->
            val candidate = m.groupValues[1].trim()
            if (!isGenericVagueAddress(candidate)) return candidate.take(52)
        }
        val firstChunk = clean.substringBefore("\n").substringBefore("،").substringBefore(",").trim()
        return if (firstChunk.length >= 4 && !isGenericVagueAddress(firstChunk)) firstChunk.take(52) else null
    }
}
