package com.hurghadanav.app.util

import android.content.Intent
import com.hurghadanav.app.data.LatLon
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.regex.Pattern
import kotlin.math.abs

sealed class ParsedLocationIntent {
    data class Coordinates(val latLon: LatLon, val label: String) : ParsedLocationIntent()
    data class NeedsWebView(
        val url: String,
        val hintLabel: String?,
        val fallbackCameraCoords: LatLon? = null
    ) : ParsedLocationIntent()
    data class NeedsManualPick(val query: String, val message: String) : ParsedLocationIntent()
    data class SearchText(val query: String, val networkHint: String? = null) : ParsedLocationIntent()
}

object LocationIntentParser {
    private const val PREVIEW_BOT_UA = "WhatsApp/2.24.16.76"
    private const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val CURL_UA = "curl/8.7.1"
    private const val GOOGLE_CONSENT_COOKIE =
        "CONSENT=YES+cb.20240101-00-p0.en+FX+999; SOCS=CAESHAgBEhJnd3NfMjAyNDAxMDEtMF9SQzIaAmVuIAEaBgiA_LyaBg"

    private const val MAX_HTML_CHARS = 950_000

    private val COORD_PAIR = Pattern.compile("""(-?\d{1,2}\.\d{4,})\s*,\s*(-?\d{1,3}\.\d{4,})""")
    private val URL_PATTERN = Pattern.compile("""(https?://[^\s<>"']+)""")
    private val FTID_HEX_PATTERN = Regex("""(?:ftid=|!1s)(0x[0-9a-fA-F]{8,}:0x[0-9a-fA-F]{8,})""")
    private val RAW_HEX_PAIR_PATTERN = Regex("""(0x[0-9a-fA-F]{10,}:0x[0-9a-fA-F]{10,})""")
    private val CID_PARAM_PATTERN = Regex("""[?&]cid=(\d{8,})""")
    private val AT_COORD_PATTERN = Regex("""@(-?\d{1,2}\.\d{4,})\s*,\s*(-?\d{1,3}\.\d{4,})(?:\s*,\s*(\d+(?:\.\d+)?)z)?""")
    private val STATICMAP_URL_PATTERN = Regex("""staticmap\?[^"'<>\s\\]+""", RegexOption.IGNORE_CASE)

    fun parseIntent(intent: Intent?): ParsedLocationIntent? {
        if (intent == null) return null

        val parts = ArrayList<String>()
        intent.dataString?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        if (intent.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
            intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
            val clip = intent.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    val ct = clip.getItemAt(i)?.text?.toString()
                    if (!ct.isNullOrBlank() && !parts.contains(ct)) parts.add(ct)
                }
            }
        }
        if (parts.isEmpty()) return null
        return parseText(parts.joinToString("\n").trim(), allowNetwork = true)
    }

    fun parseText(text: String, allowNetwork: Boolean = true): ParsedLocationIntent? {
        val hintName = extractHumanLabel(text)
        val urlMatcher = URL_PATTERN.matcher(text)
        val rawUrl = if (urlMatcher.find()) {
            (urlMatcher.group(1) ?: "").trimEnd('.', ',', ';', ')')
        } else {
            ""
        }
        val hasUrl = rawUrl.isNotEmpty()
        val hasGoogleUrl = hasUrl && isGoogleMapsUrl(rawUrl)

        // 1. Direct EXACT pin coordinates in text/URI (NEVER treats @viewport camera as an exact pin!)
        extractExactPinFromUrl(text)?.let { ll ->
            val label = shortenAddressLabel(hintName ?: extractUrlPlaceName(text)) ?: "الموقع المستلم"
            return ParsedLocationIntent.Coordinates(ll, label)
        }

        // 2. If there is NO URL at all (e.g. raw "27.244909, 33.826248" copied/shared), accept raw pair
        if (!hasUrl) {
            extractEgyptCoords(text)?.let { ll ->
                return ParsedLocationIntent.Coordinates(ll, shortenAddressLabel(hintName) ?: "الموقع المستلم")
            }
        }

        var resolvedPlaceName: String? = hintName
        var finalResolvedUrl: String? = rawUrl.ifEmpty { null }
        var discoveredFtid: String? = extractFtid(text)
        var discoveredCid: String? = extractCidDecimal(text)
        var tightPlaceCamera: LatLon? = extractTightPlaceCameraCoords(rawUrl)

        // 3. Resolve shared link over HTTP strictly seeking EXACT pin coordinates
        if (hasUrl && allowNetwork) {
            // If URL itself carries ftid/cid (e.g. maps.google.com/?q=Vodafone&ftid=0x...:0x...), resolve authoritative pin first!
            if (discoveredFtid != null || discoveredCid != null) {
                resolvePlaceIdOnline(discoveredFtid, discoveredCid)?.let { ll ->
                    return ParsedLocationIntent.Coordinates(
                        ll,
                        shortenAddressLabel(resolvedPlaceName ?: extractUrlPlaceName(rawUrl)) ?: "الموقع المستلم"
                    )
                }
            }

            for (ua in listOf(PREVIEW_BOT_UA, DESKTOP_CHROME_UA, CURL_UA)) {
                val res = resolveUrlWithUa(rawUrl, ua)
                if (!res.finalUrl.isNullOrBlank()) finalResolvedUrl = res.finalUrl
                if (!res.placeName.isNullOrBlank() && resolvedPlaceName.isNullOrBlank()) {
                    resolvedPlaceName = res.placeName
                }
                if (res.ftid != null && discoveredFtid == null) discoveredFtid = res.ftid
                if (res.cid != null && discoveredCid == null) discoveredCid = res.cid
                if (res.tightCamera != null && tightPlaceCamera == null) tightPlaceCamera = res.tightCamera

                if (res.exactCoords != null) {
                    return ParsedLocationIntent.Coordinates(
                        res.exactCoords,
                        shortenAddressLabel(resolvedPlaceName) ?: "الموقع المستلم"
                    )
                }
            }

            // Second-chance authoritative lookup using any ftid/cid found during HTTP hops or HTML
            if (discoveredFtid != null || discoveredCid != null) {
                resolvePlaceIdOnline(discoveredFtid, discoveredCid)?.let { ll ->
                    return ParsedLocationIntent.Coordinates(
                        ll,
                        shortenAddressLabel(resolvedPlaceName) ?: "الموقع المستلم"
                    )
                }
            }
        }

        // 4. Extract ?q= / ?query= text label (only as search hint — NEVER auto-route to a random branch!)
        val queryParamLabel = extractQueryParamText(finalResolvedUrl ?: text)
        if (resolvedPlaceName.isNullOrBlank() && !queryParamLabel.isNullOrBlank()) {
            resolvedPlaceName = queryParamLabel
        }
        val cleanPlace = shortenAddressLabel(resolvedPlaceName)

        // 5. If it's a Google Maps link without exact coords yet, hand off to silent WebView resolver
        //    (Wait for !3d!4d or ftid/cid — NEVER silently geocode a chain name like "Vodafone"!)
        if (hasGoogleUrl) {
            return ParsedLocationIntent.NeedsWebView(
                url = finalResolvedUrl ?: rawUrl,
                hintLabel = cleanPlace,
                fallbackCameraCoords = tightPlaceCamera
            )
        }

        if (hasUrl) {
            return ParsedLocationIntent.NeedsWebView(rawUrl, cleanPlace, tightPlaceCamera)
        }

        // 6. Plain place name (no URL, no coords) -> open Search Dialog so rider picks the exact branch
        if (!cleanPlace.isNullOrBlank()) {
            return ParsedLocationIntent.SearchText(cleanPlace, "اختار المكان الصح: $cleanPlace")
        }

        return null
    }

    private fun isGoogleMapsUrl(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("goo.gl") || low.contains("google.com/maps") ||
            low.contains("maps.google.") || low.contains("g.page") ||
            low.contains("share.google") || low.contains("g.co/maps")
    }

    private fun isHttpScheme(url: String): Boolean {
        return url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
    }

    private data class HttpResolveResult(
        val exactCoords: LatLon?,
        val placeName: String?,
        val finalUrl: String?,
        val ftid: String? = null,
        val cid: String? = null,
        val tightCamera: LatLon? = null
    )

    private fun resolveUrlWithUa(startUrl: String, userAgent: String): HttpResolveResult {
        var current = startUrl
        var bestName: String? = extractUrlPlaceName(startUrl)
        var bestFtid: String? = extractFtid(startUrl)
        var bestCid: String? = extractCidDecimal(startUrl)
        var bestCamera: LatLon? = extractTightPlaceCameraCoords(startUrl)

        try {
            for (hop in 0..8) {
                // Only stop immediately on an EXACT pin (!3d!4d or q=/ll=/query=/geo: coords) — NEVER on @camera!
                extractExactPinFromUrl(current)?.let { ll ->
                    return HttpResolveResult(
                        exactCoords = ll,
                        placeName = bestName ?: extractUrlPlaceName(current),
                        finalUrl = current,
                        ftid = bestFtid ?: extractFtid(current),
                        cid = bestCid ?: extractCidDecimal(current),
                        tightCamera = bestCamera
                    )
                }
                if (bestName.isNullOrBlank()) bestName = extractUrlPlaceName(current)
                if (bestFtid == null) bestFtid = extractFtid(current)
                if (bestCid == null) bestCid = extractCidDecimal(current)
                if (bestCamera == null) bestCamera = extractTightPlaceCameraCoords(current)

                if (!isHttpScheme(current)) break

                if (current.contains("consent.google.") && current.contains("continue=")) {
                    val cont = current.substringAfter("continue=").substringBefore("&")
                    val decodedCont = safeDecode(cont)
                    if (isHttpScheme(decodedCont)) {
                        current = decodedCont
                        continue
                    }
                }

                val conn = URL(current).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 5000
                conn.readTimeout = 6000
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", userAgent)
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.9")
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9,ar;q=0.8")
                conn.setRequestProperty("Cookie", GOOGLE_CONSENT_COOKIE)

                val code = conn.responseCode
                val locHeader = conn.getHeaderField("Location")

                if (code in 300..399 && !locHeader.isNullOrBlank()) {
                    conn.disconnect()
                    val resolvedLoc = if (locHeader.startsWith("http", ignoreCase = true) || locHeader.contains("://")) {
                        locHeader
                    } else {
                        URL(URL(current), locHeader).toString()
                    }
                    extractExactPinFromUrl(resolvedLoc)?.let { ll ->
                        return HttpResolveResult(
                            exactCoords = ll,
                            placeName = bestName ?: extractUrlPlaceName(resolvedLoc),
                            finalUrl = resolvedLoc,
                            ftid = bestFtid ?: extractFtid(resolvedLoc),
                            cid = bestCid ?: extractCidDecimal(resolvedLoc),
                            tightCamera = bestCamera
                        )
                    }
                    if (bestFtid == null) bestFtid = extractFtid(resolvedLoc)
                    if (bestCid == null) bestCid = extractCidDecimal(resolvedLoc)
                    if (bestCamera == null) bestCamera = extractTightPlaceCameraCoords(resolvedLoc)
                    if (!isHttpScheme(resolvedLoc)) {
                        current = resolvedLoc
                        break
                    }
                    current = resolvedLoc
                    continue
                }

                val html = try {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    if (stream != null) {
                        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { br ->
                            val sb = StringBuilder(65536)
                            val buf = CharArray(8192)
                            var total = 0
                            while (total < MAX_HTML_CHARS) {
                                val n = br.read(buf)
                                if (n <= 0) break
                                sb.append(buf, 0, n)
                                total += n
                            }
                            sb.toString()
                        }
                    } else ""
                } catch (_: Exception) {
                    ""
                } finally {
                    conn.disconnect()
                }

                if (html.isNotEmpty()) {
                    if (bestName.isNullOrBlank()) bestName = extractHtmlTitle(html)
                    if (bestFtid == null) bestFtid = extractFtid(html)
                    if (bestCid == null) bestCid = extractCidDecimal(html)

                    val urlAtCam = extractAnyAtCameraCoords(current)
                    extractExactPinFromHtml(html, cameraToIgnore = urlAtCam)?.let { ll ->
                        return HttpResolveResult(ll, bestName, current, bestFtid, bestCid, bestCamera)
                    }

                    // Follow canonical/meta Google Maps place URL if it carries a pin or ftid
                    val unesc = unescapeHtml(html)
                    val metaUrl = Regex("""https://(?:www\.)?google\.com/maps/place/[^\s"'<>\\]+""").find(unesc)?.value
                        ?: Regex("""https://(?:www\.)?google\.com/maps/[^\s"'<>\\]+""").find(unesc)?.value
                    if (metaUrl != null && metaUrl != current) {
                        extractExactPinFromUrl(metaUrl)?.let { ll ->
                            return HttpResolveResult(ll, bestName ?: extractUrlPlaceName(metaUrl), metaUrl, bestFtid, bestCid, bestCamera)
                        }
                        if (bestFtid == null) bestFtid = extractFtid(metaUrl)
                        if (bestCid == null) bestCid = extractCidDecimal(metaUrl)
                        if (hop < 5) {
                            current = metaUrl
                            continue
                        }
                    }
                }
                break
            }
        } catch (_: Exception) { }

        return HttpResolveResult(
            exactCoords = extractExactPinFromUrl(current),
            placeName = bestName,
            finalUrl = current,
            ftid = bestFtid,
            cid = bestCid,
            tightCamera = bestCamera
        )
    }

    /**
     * Resolves an exact Google Maps branch/place by its authoritative ftid (0x...:0x...) or decimal cid.
     * Google's preview bot response returns staticmap?center=EXACT_LAT,EXACT_LON&zoom=17 for the specific place.
     */
    fun resolvePlaceIdOnline(ftid: String?, cid: String?): LatLon? {
        val candidates = ArrayList<String>(2)
        if (!ftid.isNullOrBlank()) {
            candidates.add("https://www.google.com/maps?ftid=${URLEncoder.encode(ftid, "UTF-8")}")
        }
        val cidDecimal = cid?.takeIf { it.isNotBlank() } ?: ftidToCidDecimal(ftid)
        if (!cidDecimal.isNullOrBlank()) {
            candidates.add("https://www.google.com/maps?cid=$cidDecimal")
        }

        for (target in candidates) {
            try {
                val conn = URL(target).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 5000
                conn.readTimeout = 6000
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", PREVIEW_BOT_UA)
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.9")
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9,ar;q=0.8")
                conn.setRequestProperty("Cookie", GOOGLE_CONSENT_COOKIE)

                val code = conn.responseCode
                val finalUrl = conn.url?.toString() ?: target
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val html = if (stream != null) {
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { br ->
                        val sb = StringBuilder(65536)
                        val buf = CharArray(8192)
                        var total = 0
                        while (total < 350_000) {
                            val n = br.read(buf)
                            if (n <= 0) break
                            sb.append(buf, 0, n)
                            total += n
                        }
                        sb.toString()
                    }
                } else ""
                conn.disconnect()

                extractExactPinFromUrl(finalUrl)?.let { return it }
                if (html.isNotEmpty()) {
                    extractExactPinFromHtml(html, cameraToIgnore = null)?.let { return it }
                }
            } catch (_: Exception) { }
        }
        return null
    }

    /** Public helper reused by MainActivity's silent WebView resolver — strict EXACT pin only! */
    fun extractExactPinFromAnyUrlOrHtml(urlOrHtml: String, currentUrlForCameraCheck: String? = null): LatLon? {
        extractExactPinFromUrl(urlOrHtml)?.let { return it }
        val cam = currentUrlForCameraCheck?.let { extractAnyAtCameraCoords(it) }
        return extractExactPinFromHtml(urlOrHtml, cameraToIgnore = cam)
    }

    /** Extracts exact Google Place pin (!8m2!3d!4d, !3d!4d, geo:, q=, query=, ll=, daddr=, destination=, sll=). Never returns @camera! */
    fun extractExactPinFromUrl(raw: String): LatLon? {
        val decoded = unescapeHtml(safeDecode(safeDecode(raw)))

        // 1. Authoritative Google Maps place-data pin (!8m2!3dLAT!4dLON)
        Regex("""!8m2!3d(-?\d{1,2}\.\d{3,})!4d(-?\d{1,3}\.\d{3,})""").find(decoded)?.let { m ->
            validEgyptLatLon(m.groupValues[1], m.groupValues[2])?.let { return it }
        }

        // 2. General !3dLAT!4dLON pin (for /maps/dir/, take the LAST one = destination, not origin!)
        val pinMatches = Regex("""!3d(-?\d{1,2}\.\d{3,})!4d(-?\d{1,3}\.\d{3,})""").findAll(decoded).toList()
        if (pinMatches.isNotEmpty()) {
            val chosen = if (decoded.contains("/maps/dir/")) pinMatches.last() else pinMatches.first()
            validEgyptLatLon(chosen.groupValues[1], chosen.groupValues[2])?.let { return it }
        }

        // 3. Explicit coordinate query params / geo URI (NOT center= which is a viewport parameter!)
        Regex(
            """(?:[?&](?:q|query|ll|daddr|destination|sll|viewpoint)=|geo:)\s*\+?(-?\d{1,2}\.\d{3,})\s*,\s*\+?(-?\d{1,3}\.\d{3,})""",
            RegexOption.IGNORE_CASE
        ).find(decoded)?.let { ex ->
            validEgyptLatLon(ex.groupValues[1], ex.groupValues[2])?.let { return it }
        }

        return null
    }

    /**
     * Extracts ONLY high-confidence pin coordinates from Google Maps HTML:
     *  1. !8m2!3dLAT!4dLON or !3dLAT!4dLON
     *  2. Staticmap preview with EXACTLY 1 marker, OR zoom >= 15 without multi-markers
     *     (and NOT just echoing the camera @lat,lon of an unpinned /maps/place/ URL!)
     * Deliberately rejects viewport/JS-bundle guesses like [scale,lon,lat], [null,null,lat,lon], @lat,lon, or random 27.x,33.x!
     */
    fun extractExactPinFromHtml(html: String, cameraToIgnore: LatLon? = null): LatLon? {
        val text = unescapeHtml(html)

        // Priority 1: Authoritative !8m2!3dLAT!4dLON or !3dLAT!4dLON
        Regex("""!8m2!3d(2\d\.\d{4,})!4d(3\d\.\d{4,})""").find(text)?.let { m ->
            validEgyptLatLon(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        Regex("""!3d(2\d\.\d{4,})!4d(3\d\.\d{4,})""").find(text)?.let { m ->
            validEgyptLatLon(m.groupValues[1], m.groupValues[2])?.let { return it }
        }

        // Priority 2: High-confidence Google staticmap preview URL (single pin OR zoom >= 15)
        for (match in STATICMAP_URL_PATTERN.findAll(text)) {
            val smUrl = safeDecode(match.value)
            val markersMatch = Regex("""[?&]markers=([^&]+)""", RegexOption.IGNORE_CASE).find(smUrl)
            if (markersMatch != null) {
                val rawMarkers = markersMatch.groupValues[1]
                // Multiple markers separated by '|' means a search results list (e.g. 10 Vodafone branches!) -> SKIP!
                if (rawMarkers.contains("|")) continue
                Regex("""(2\d\.\d{4,})\s*,\s*(3\d\.\d{4,})""").find(rawMarkers)?.let { mm ->
                    validEgyptLatLon(mm.groupValues[1], mm.groupValues[2])?.let { return it }
                }
                continue
            }

            // No markers= param: accept center= ONLY when zoomed tightly on a single place (zoom >= 15)
            val zoom = Regex("""[?&]zoom=(\d+)""", RegexOption.IGNORE_CASE).find(smUrl)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (zoom < 15) continue

            val centerMatch = Regex("""[?&]center=(2\d\.\d{4,})\s*,\s*(3\d\.\d{4,})""", RegexOption.IGNORE_CASE)
                .find(smUrl) ?: continue
            val candidate = validEgyptLatLon(centerMatch.groupValues[1], centerMatch.groupValues[2]) ?: continue

            // Ignore if Google just echoed back the camera @lat,lon from an unpinned URL
            if (cameraToIgnore != null && isNearlySameCoord(candidate, cameraToIgnore)) continue
            return candidate
        }

        return null
    }

    /** Backwards-compatible helper for raw user-pasted coordinate pairs (NOT used for Google Maps URLs). */
    fun extractEgyptCoords(text: String): LatLon? {
        extractExactPinFromUrl(text)?.let { return it }
        val decoded = unescapeHtml(safeDecode(safeDecode(text)))
        val m = COORD_PAIR.matcher(decoded)
        while (m.find()) {
            validEgyptLatLon(m.group(1), m.group(2))?.let { return it }
        }
        return null
    }

    /** Extracts ftid (0x...:0x...) from a Google Maps URL or HTML payload. */
    fun extractFtid(text: String): String? {
        val decoded = unescapeHtml(safeDecode(safeDecode(text)))
        FTID_HEX_PATTERN.find(decoded)?.let { return it.groupValues[1] }
        if (decoded.contains("google.com/maps") || decoded.contains("maps.google.")) {
            RAW_HEX_PAIR_PATTERN.find(decoded)?.let { return it.groupValues[1] }
        }
        return null
    }

    /** Extracts decimal CID from ?cid=... or converts the second hex part of ftid (0x...:0xCID). */
    fun extractCidDecimal(text: String): String? {
        val decoded = unescapeHtml(safeDecode(safeDecode(text)))
        CID_PARAM_PATTERN.find(decoded)?.let { return it.groupValues[1] }
        return ftidToCidDecimal(extractFtid(decoded))
    }

    private fun ftidToCidDecimal(ftid: String?): String? {
        if (ftid.isNullOrBlank() || !ftid.contains(":0x")) return null
        val hexPart = ftid.substringAfter(":0x").takeWhile {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
        }
        if (hexPart.isEmpty()) return null
        return try {
            BigInteger(hexPart, 16).toString(10)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractAnyAtCameraCoords(url: String): LatLon? {
        val decoded = unescapeHtml(safeDecode(url))
        val m = AT_COORD_PATTERN.find(decoded) ?: return null
        return validEgyptLatLon(m.groupValues[1], m.groupValues[2])
    }

    /** Only returns @lat,lon on a /maps/place/ URL when zoomed tightly (>= 17.5z) as a last-resort WebView fallback. */
    fun extractTightPlaceCameraCoords(url: String): LatLon? {
        val decoded = unescapeHtml(safeDecode(url))
        if (!decoded.contains("/maps/place/")) return null
        val m = AT_COORD_PATTERN.find(decoded) ?: return null
        val zoom = m.groupValues.getOrNull(3)?.toFloatOrNull() ?: return null
        if (zoom < 17.5f) return null
        return validEgyptLatLon(m.groupValues[1], m.groupValues[2])
    }

    private fun isNearlySameCoord(a: LatLon, b: LatLon): Boolean {
        return abs(a.lat - b.lat) < 0.00015 && abs(a.lon - b.lon) < 0.00015
    }

    private fun extractQueryParamText(text: String): String? {
        val m = Regex("""[?&](?:q|query)=([^&\s#]+)""").find(text) ?: return null
        val q = safeDecode(m.groupValues[1]).replace("+", " ").trim()
        return cleanLabel(q)
    }

    private fun unescapeHtml(s: String): String {
        return s
            .replace("\\\\", "\\")
            .replace("\\u0025", "%")
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\u003D", "=")
            .replace("\\u002c", ",")
            .replace("\\u002C", ",")
            .replace("\\u0021", "!")
            .replace("\\u003c", "<")
            .replace("\\u003C", "<")
            .replace("\\u003e", ">")
            .replace("\\u003E", ">")
            .replace("\\u007c", "|")
            .replace("\\u007C", "|")
            .replace("\\x25", "%")
            .replace("\\x26", "&")
            .replace("\\x3d", "=")
            .replace("\\x3D", "=")
            .replace("\\x2c", ",")
            .replace("\\x2C", ",")
            .replace("\\x21", "!")
            .replace("\\/", "/")
            .replace("\\\"", "\"")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("%252C", ",")
            .replace("%252c", ",")
            .replace("%2C", ",")
            .replace("%2c", ",")
            .replace("%7C", "|")
            .replace("%7c", "|")
            .replace("%21", "!")
    }

    private fun safeDecode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private fun validEgyptLatLon(latStr: String?, lonStr: String?): LatLon? {
        val lat = latStr?.toDoubleOrNull() ?: return null
        val lon = lonStr?.toDoubleOrNull() ?: return null
        return if (lat in 22.0..32.0 && lon in 24.0..37.0) LatLon(lat, lon) else null
    }

    private fun validHurghadaLatLon(latStr: String?, lonStr: String?): LatLon? {
        val lat = latStr?.toDoubleOrNull() ?: return null
        val lon = lonStr?.toDoubleOrNull() ?: return null
        return if (lat in 26.95..27.40 && lon in 33.68..33.95) LatLon(lat, lon) else null
    }

    /** Strips noisy Egyptian postal suffixes like ", Hurghada 2, Red Sea Governorate 1972404" */
    fun shortenAddressLabel(raw: String?): String? {
        val s = cleanLabel(raw) ?: return null
        val firstPart = s.substringBefore(",").substringBefore("،").trim()
        return if (firstPart.length >= 2) firstPart.take(60) else s
    }

    private fun cleanLabel(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s.length < 2) return null
        if (COORD_PAIR.matcher(s).find()) return null
        return s.take(80)
    }

    private fun extractHumanLabel(fullText: String): String? {
        val cleaned = fullText
            .replace(Regex("""https?://[^\s]+"""), "")
            .replace(Regex("""geo:[^\s]+"""), "")
            .trim()
        val firstLine = cleaned.lines().map { it.trim() }.firstOrNull { it.length >= 2 } ?: return null
        return cleanLabel(firstLine)
    }

    private fun extractUrlPlaceName(url: String): String? {
        val m = Regex("""/maps/place/([^/@?]+)""").find(url) ?: return null
        return cleanLabel(safeDecode(m.groupValues[1]).replace("+", " "))
    }

    private fun extractHtmlTitle(html: String): String? {
        val og = Regex("""property="og:title"\s+content="([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: Regex("""content="([^"]+)"\s+property="og:title"""").find(html)?.groupValues?.get(1)
            ?: Regex("""<title>([^<]+)</title>""").find(html)?.groupValues?.get(1)
            ?: return null
        val clean = og.replace(" - Google Maps", "").replace("· Google Maps", "").trim()
        return if (clean.length >= 2 && !clean.equals("Google Maps", ignoreCase = true)) clean.take(60) else null
    }

    fun geocodeInHurghadaOnline(placeName: String): LatLon? {
        val shortName = shortenAddressLabel(placeName) ?: return null
        try {
            val enc = URLEncoder.encode(shortName, "UTF-8")
            val urlStr = "https://photon.komoot.io/api/?q=$enc&lat=27.2579&lon=33.8116&limit=3"
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", "HurghadaNav/2.0.1")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            conn.disconnect()
            val features = JSONObject(body).optJSONArray("features")
            if (features != null) {
                for (i in 0 until features.length()) {
                    val coords = features.getJSONObject(i).optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                    val lon = coords.optDouble(0, 0.0)
                    val lat = coords.optDouble(1, 0.0)
                    if (lat in 26.95..27.40 && lon in 33.68..33.95) {
                        return LatLon(lat, lon)
                    }
                }
            }
        } catch (_: Exception) { }

        return try {
            val encoded = URLEncoder.encode("$shortName, Hurghada", "UTF-8")
            val urlStr = "https://nominatim.openstreetmap.org/search?format=json&limit=1&bounded=1&viewbox=33.70,27.37,33.93,26.97&q=$encoded"
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", "HurghadaNav/2.0.1 (personal navigation)")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            conn.disconnect()
            val arr = JSONArray(body)
            if (arr.length() > 0) {
                val obj = arr.getJSONObject(0)
                validHurghadaLatLon(obj.optString("lat"), obj.optString("lon"))
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
