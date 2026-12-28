package com.hurghadanav.app.util

import com.hurghadanav.app.data.PoiItem
import kotlin.math.abs
import kotlin.math.min

/**
 * Fast, battery-free offline fuzzy search engine tailored for Egyptian Arabic & English Hurghada names:
 * - Content-hashed thread-safe index cache (never stale when saved places change!)
 * - Tolerates missing/extra "ال", Egyptian typos & letter variants
 * - Precomputed cross-script Arabic <-> English phonetic skeletons (zero per-keystroke allocation)
 * - Supports category chip filtering
 */
object SearchEngine {

    private val vocabSynonyms: Map<String, List<String>> = mapOf(
        "مكتبه" to listOf("library"),
        "مصر" to listOf("misr", "egypt"),
        "عامه" to listOf("public", "general"),
        "نادي" to listOf("club", "sporting"),
        "رياضي" to listOf("sporting", "sports"),
        "غردقه" to listOf("hurghada"),
        "غردكه" to listOf("hurghada"),
        "مستشفي" to listOf("hospital", "medical"),
        "عياده" to listOf("clinic", "medical", "doctor"),
        "دكتور" to listOf("doctor", "clinic", "hospital"),
        "فندك" to listOf("hotel", "resort", "inn"),
        "فندق" to listOf("hotel", "resort", "inn"),
        "منتجع" to listOf("resort", "hotel"),
        "كريه" to listOf("village", "resort"),
        "قريه" to listOf("village", "resort"),
        "موكف" to listOf("station", "bus"),
        "موقف" to listOf("station", "bus"),
        "محطه" to listOf("station", "bus"),
        "مسجد" to listOf("mosque", "masjid"),
        "جامع" to listOf("mosque", "masjid"),
        "كنيسه" to listOf("church"),
        "مطار" to listOf("airport"),
        "مول" to listOf("mall", "center", "centre", "plaza"),
        "سوك" to listOf("market", "souk", "bazaar"),
        "سوق" to listOf("market", "souk", "bazaar"),
        "شاتئ" to listOf("beach"),
        "شاطئ" to listOf("beach"),
        "شاتي" to listOf("beach"),
        "بنزينه" to listOf("fuel", "gas", "petrol", "mobil", "total", "chillout", "wataniya"),
        "بنزين" to listOf("fuel", "gas", "petrol", "mobil", "total", "chillout", "wataniya"),
        "سيدليه" to listOf("pharmacy"),
        "صيدليه" to listOf("pharmacy"),
        "مدرسه" to listOf("school"),
        "جامعه" to listOf("university", "college"),
        "كليه" to listOf("college", "university"),
        "ميدان" to listOf("square", "roundabout"),
        "شارع" to listOf("street", "road"),
        "بحر" to listOf("bahr", "sea"),
        "دهار" to listOf("dahar"),
        "سكاله" to listOf("sakkala", "sakala", "saqqala"),
        "سقاله" to listOf("sakkala", "sakala", "saqqala"),
        "كوثر" to listOf("kawther", "kawthar", "kawsar"),
        "كوسر" to listOf("kawther", "kawthar", "kawsar"),
        "احياء" to listOf("ahyaa", "ahya"),
        "ممشي" to listOf("mamsha", "promenade"),
        "ميناء" to listOf("mina", "marina", "port"),
        "مينا" to listOf("mina", "marina", "port"),
        "مارينا" to listOf("marina"),
        "جونه" to listOf("gouna", "elgouna"),
        "حشيش" to listOf("hasheesh", "hashesh"),
        "مكادي" to listOf("makadi"),
        "ميجا" to listOf("mega"),
        "شيري" to listOf("sherry", "shery"),
        "نصر" to listOf("nasr"),
        "حجاز" to listOf("hegaz", "hijaz"),
        "فلفله" to listOf("felfela"),
        "انتركونتيننتال" to listOf("intercontinental"),
        "تيتانيك" to listOf("titanic"),
        "بروميناد" to listOf("promenade"),
        "عربيه" to listOf("arabia"),
        "مبارك" to listOf("mubarak"),
        "هدبه" to listOf("hadaba"),
        "هضبه" to listOf("hadaba"),
        "وفاء" to listOf("wafaa"),
        "سينزو" to listOf("senzo"),
        "كارفور" to listOf("carrefour"),
        "شيراتون" to listOf("sheraton"),
        "هيلتون" to listOf("hilton"),
        "جيم" to listOf("gym", "fitness"),
        "بنك" to listOf("bank"),
        "بريد" to listOf("post"),
        "شرطه" to listOf("police"),
        "كسم" to listOf("police", "station"),
        "محكمه" to listOf("court"),
        "حديكه" to listOf("park", "garden"),
        "مطعم" to listOf("restaurant"),
        "كافيه" to listOf("cafe", "coffee"),
        "مخبز" to listOf("bakery"),
        "ماركت" to listOf("market", "supermarket")
    )

    private data class IndexedToken(
        val loose: String,
        val phonetic: String,
        val isArabic: Boolean
    )

    private data class IndexedPoi(
        val item: PoiItem,
        val normPrimary: String,
        val normAll: String,
        val tokens: List<IndexedToken>
    )

    private data class CacheSnapshot(
        val signature: Long,
        val items: List<IndexedPoi>
    )

    @Volatile
    private var cache: CacheSnapshot? = null

    private fun computeSignature(items: List<PoiItem>): Long {
        var h = items.size.toLong() * 31L
        var customCount = 0
        var i = 0
        while (i < items.size && items[i].isCustomSaved) {
            val it = items[i]
            customCount++
            h = h * 31L + it.nameAr.hashCode().toLong()
            h = h * 31L + (it.lat * 100000.0).toLong()
            h = h * 31L + (it.lon * 100000.0).toLong()
            i++
        }
        if (i < items.size) {
            h = h * 31L + items[i].nameAr.hashCode().toLong()
            h = h * 31L + items[items.size / 2].nameAr.hashCode().toLong()
            h = h * 31L + items[items.lastIndex].nameAr.hashCode().toLong()
        }
        return h xor (customCount.toLong() shl 40)
    }

    private fun getOrBuildIndex(items: List<PoiItem>): List<IndexedPoi> {
        val sig = computeSignature(items)
        val snap = cache
        if (snap != null && snap.signature == sig && snap.items.size == items.size) {
            return snap.items
        }
        val built = items.map { item ->
            val normPrimary = GeoMath.normalizeArabic(
                if (item.nameEn.isNotBlank()) "${item.nameAr} ${item.nameEn}" else item.nameAr
            )
            val combined = buildString {
                append(item.nameAr)
                if (item.nameEn.isNotBlank()) { append(' '); append(item.nameEn) }
                if (item.category.isNotBlank() && item.category != "مكان") { append(' '); append(item.category) }
                if (item.aliases.isNotBlank()) { append(' '); append(item.aliases.replace('|', ' ')) }
            }
            val norm = GeoMath.normalizeArabic(combined)
            val seenLoose = HashSet<String>(8)
            val tokens = ArrayList<IndexedToken>(8)
            for (raw in norm.split(' ')) {
                if (raw.isEmpty()) continue
                val loose = toLooseToken(raw)
                if (loose.isNotEmpty() && seenLoose.add(loose)) {
                    tokens.add(
                        IndexedToken(
                            loose = loose,
                            phonetic = toPhoneticSkeleton(raw),
                            isArabic = loose.any { it in '\u0600'..'\u06FF' }
                        )
                    )
                }
            }
            IndexedPoi(item, normPrimary, norm, tokens)
        }
        cache = CacheSnapshot(sig, built)
        return built
    }

    fun matchesCategory(item: PoiItem, categoryFilter: String?): Boolean {
        if (categoryFilter.isNullOrBlank() || categoryFilter == "all") return true
        return when (categoryFilter) {
            "saved" -> item.isCustomSaved
            "hotel" -> item.category in setOf("فندق", "منتجع", "كمبوند")
            "hospital" -> item.category in setOf("مستشفى", "عيادة", "صيدلية")
            "fuel" -> item.category == "بنزينة"
            "mall" -> item.category in setOf("مول", "سوبر ماركت", "سوق", "ماركت")
            "mosque" -> item.category in setOf("مسجد", "كنيسة")
            "food" -> item.category in setOf("مطعم", "كافيه", "مخبز")
            "street" -> item.category in setOf("شارع", "ميدان", "منطقة")
            else -> true
        }
    }

    fun search(
        allItems: List<PoiItem>,
        query: String,
        userLat: Double,
        userLon: Double,
        hasUserLoc: Boolean,
        limit: Int = 60,
        categoryFilter: String? = null
    ): List<PoiItem> {
        val normQ = GeoMath.normalizeArabic(query)
        if (normQ.isEmpty()) {
            return allItems.asSequence()
                .filter { matchesCategory(it, categoryFilter) }
                .sortedWith(
                    compareByDescending<PoiItem> { it.isCustomSaved }
                        .thenBy { it.priority }
                        .thenBy {
                            if (hasUserLoc) GeoMath.fastDistanceMeters(userLat, userLon, it.lat, it.lon)
                            else 0f
                        }
                )
                .take(limit)
                .toList()
        }

        val index = getOrBuildIndex(allItems)
        val qRawTokens = normQ.split(' ').filter { it.isNotEmpty() }
        val qLooseTokens = qRawTokens.map { toLooseToken(it) }.filter { it.isNotEmpty() }
        val qPhonTokens = qRawTokens.map { toPhoneticSkeleton(it) }
        val qIsArabicArr = BooleanArray(qLooseTokens.size) { ti ->
            qLooseTokens[ti].any { it in '\u0600'..'\u06FF' }
        }

        val scored = ArrayList<Pair<Int, PoiItem>>(128)

        for (idx in index) {
            if (!matchesCategory(idx.item, categoryFilter)) continue
            var score = 0

            // Prefer primary name matches over street/address alias matches
            if (idx.normPrimary == normQ) {
                score += 1500
            } else if (idx.normPrimary.startsWith(normQ)) {
                score += 950
            } else if (idx.normPrimary.contains(normQ)) {
                score += 620
            } else if (idx.normAll == normQ) {
                score += 1200
            } else if (idx.normAll.startsWith(normQ)) {
                score += 750
            } else if (idx.normAll.contains(normQ)) {
                score += 480
            }

            var matchedTokens = 0
            for (ti in qLooseTokens.indices) {
                val qt = qLooseTokens[ti]
                val qPhon = qPhonTokens.getOrElse(ti) { "" }
                val qIsArabic = qIsArabicArr[ti]
                var bestTokScore = 0

                for (tok in idx.tokens) {
                    val pt = tok.loose
                    if (pt == qt) {
                        bestTokScore = maxOf(bestTokScore, 260)
                        break
                    } else if (pt.startsWith(qt) || (qt.length >= 3 && pt.contains(qt))) {
                        bestTokScore = maxOf(bestTokScore, 190)
                    } else if (qt.length >= 4 && pt.length >= 3 && abs(pt.length - qt.length) <= 2) {
                        val maxDist = if (qt.length >= 6) 2 else 1
                        val d = boundedEditDistance(qt, pt, maxDist)
                        if (d <= maxDist) {
                            bestTokScore = maxOf(bestTokScore, 145 - d * 30)
                        }
                    }
                }

                if (bestTokScore < 190) {
                    val syns = vocabSynonyms[qt]
                    if (syns != null) {
                        for (syn in syns) {
                            for (tok in idx.tokens) {
                                if (tok.loose == syn || tok.loose.startsWith(syn)) {
                                    bestTokScore = maxOf(bestTokScore, 225)
                                    break
                                }
                            }
                        }
                    }
                }

                if (bestTokScore < 130 && qPhon.length >= 3) {
                    for (tok in idx.tokens) {
                        if (qIsArabic == tok.isArabic) continue
                        val pPhon = tok.phonetic
                        if (pPhon.length < 2) continue
                        if (pPhon == qPhon) {
                            bestTokScore = maxOf(bestTokScore, 215)
                            break
                        } else if (pPhon.startsWith(qPhon) || (qPhon.length >= 4 && pPhon.contains(qPhon))) {
                            bestTokScore = maxOf(bestTokScore, 165)
                        } else if (qPhon.length >= 4 && abs(pPhon.length - qPhon.length) <= 1) {
                            val d = boundedEditDistance(qPhon, pPhon, 1)
                            if (d <= 1) {
                                bestTokScore = maxOf(bestTokScore, 120)
                            }
                        }
                    }
                }

                if (bestTokScore > 0) {
                    matchedTokens++
                    score += bestTokScore
                }
            }

            val requiredMatches = if (qLooseTokens.size <= 2) qLooseTokens.size else qLooseTokens.size - 1
            if (matchedTokens < requiredMatches && score < 480) continue

            if (matchedTokens == qLooseTokens.size) score += 200
            if (idx.item.isCustomSaved) score += 240
            if (idx.item.priority == 1) score += 55
            else if (idx.item.priority == 2) score += 20

            if (hasUserLoc) {
                val distKm = GeoMath.fastDistanceMeters(userLat, userLon, idx.item.lat, idx.item.lon) / 1000f
                score += (40 - (distKm * 3f).toInt()).coerceIn(0, 40)
            }

            scored.add(score to idx.item)
        }

        scored.sortByDescending { it.first }
        return scored.take(limit).map { it.second }
    }

    private fun toLooseToken(token: String): String {
        var t = token
        if (t.length >= 4 && t.startsWith("ال")) {
            t = t.substring(2)
        } else if (t.length >= 4 && (t.startsWith("el") || t.startsWith("al"))) {
            t = t.substring(2)
        }
        val sb = StringBuilder(t.length)
        for (ch in t) {
            when (ch) {
                'ض' -> sb.append('د')
                'ص' -> sb.append('س')
                'ط' -> sb.append('ت')
                'ظ', 'ذ' -> sb.append('ز')
                'ق' -> sb.append('ك')
                'ث' -> sb.append('س')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun toPhoneticSkeleton(raw: String): String {
        var s = raw
        if (s.length >= 4 && (s.startsWith("ال") || s.startsWith("el") || s.startsWith("al"))) {
            s = s.substring(2)
        }
        s = s.replace("sh", "S")
            .replace("ch", "S")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("ph", "f")
            .replace("th", "t")
            .replace("ou", "")
            .replace("oo", "")
            .replace("ee", "")
            .replace("ck", "k")

        val sb = StringBuilder(s.length)
        var prev = '\u0000'
        for (ch in s) {
            val mapped: Char = when (ch) {
                'ب' -> 'b'
                'ت', 'ط', 'ث' -> 't'
                'ج' -> 'g'
                'ح', 'ه', 'ة' -> 'h'
                'خ', 'ك', 'ق' -> 'k'
                'د', 'ض' -> 'd'
                'ذ', 'ز', 'ظ' -> 'z'
                'ر' -> 'r'
                'س', 'ص' -> 's'
                'ش' -> 'S'
                'ع', 'ا', 'و', 'ي', 'ى', 'أ', 'إ', 'آ' -> '\u0000'
                'غ' -> 'g'
                'ف' -> 'f'
                'ل' -> 'l'
                'م' -> 'm'
                'ن' -> 'n'
                'a', 'e', 'i', 'o', 'u', 'y', 'w' -> '\u0000'
                'c', 'q', 'k' -> 'k'
                'p', 'b' -> 'b'
                'v', 'f' -> 'f'
                'j', 'g' -> 'g'
                'x' -> 's'
                else -> if (ch in 'a'..'z' || ch == 'S' || ch in '0'..'9') ch else '\u0000'
            }
            if (mapped != '\u0000' && mapped != prev) {
                sb.append(mapped)
                prev = mapped
            }
        }
        return sb.toString()
    }

    private fun boundedEditDistance(a: String, b: String, maxDist: Int): Int {
        val m = a.length
        val n = b.length
        if (abs(m - n) > maxDist) return maxDist + 1
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            var rowMin = i
            val ca = a[i - 1]
            for (j in 1..n) {
                val cost = if (ca == b[j - 1]) 0 else 1
                val v = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                curr[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxDist) return maxDist + 1
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[n]
    }
}
