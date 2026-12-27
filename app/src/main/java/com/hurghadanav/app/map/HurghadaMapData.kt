package com.hurghadanav.app.map

import android.content.Context
import android.util.JsonReader
import com.hurghadanav.app.data.DistrictLabel
import com.hurghadanav.app.data.PoiItem
import com.hurghadanav.app.data.WayHit
import com.hurghadanav.app.util.GeoMath
import java.io.BufferedInputStream
import java.io.FileNotFoundException
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

class HurghadaMapData(
    val nodeCount: Int,
    val nodeLat: DoubleArray,
    val nodeLon: DoubleArray,
    val names: Array<String>,
    val pois: List<PoiItem>,
    val districts: List<DistrictLabel>,
    val coastLines: List<DoubleArray>,
    val islands: List<DoubleArray>,
    val segCount: Int,
    val segN1: IntArray,
    val segN2: IntArray,
    val segClass: ByteArray,
    val segOneway: ByteArray,
    val segIsRoundabout: BooleanArray,
    val segNameIdx: IntArray,
    val segWayId: LongArray,
    val head: IntArray,
    val edgeFrom: IntArray,
    val edgeTo: IntArray,
    val edgeNext: IntArray,
    val edgeDistM: FloatArray,
    val edgeClass: ByteArray,
    val edgeWayId: LongArray,
    val edgeNameIdx: IntArray,
    val edgeWrongWay: BooleanArray,
    val edgeIsRoundabout: BooleanArray,
    val segGrid: HashMap<Long, IntArray>,
    val nodeGrid: HashMap<Long, IntArray>,
    val poiGrid: HashMap<Long, IntArray>
) {
    private val wayNameCache: HashMap<Long, String> by lazy {
        val m = HashMap<Long, String>(segCount / 4 + 16)
        for (s in 0 until segCount) {
            val wid = segWayId[s]
            if (!m.containsKey(wid)) {
                val nIdx = segNameIdx[s]
                val name = if (nIdx in names.indices) names[nIdx] else ""
                if (name.isNotBlank()) m[wid] = name
            }
        }
        m
    }

    private val waySegsCache: HashMap<Long, IntArray> by lazy {
        val buckets = HashMap<Long, ArrayList<Int>>(segCount / 4 + 16)
        for (s in 0 until segCount) {
            buckets.getOrPut(segWayId[s]) { ArrayList(4) }.add(s)
        }
        val out = HashMap<Long, IntArray>(buckets.size)
        for ((k, v) in buckets) out[k] = v.toIntArray()
        out
    }

    fun getWayName(wayId: Long): String = wayNameCache[wayId] ?: ""

    fun getSegmentsForWay(wayId: Long): IntArray = waySegsCache[wayId] ?: IntArray(0)

    companion object {
        const val GRID_CELL_DEG = 0.0025

        fun cellKey(lat: Double, lon: Double): Long {
            val gx = floor(lon / GRID_CELL_DEG).toInt()
            val gy = floor(lat / GRID_CELL_DEG).toInt()
            return (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)
        }

        private class RawWay(
            val wayId: Long,
            val rclass: Byte,
            val oneway: Int,
            val nameIdx: Int,
            val flags: Int,
            val nodes: IntArray
        )

        private fun openMapAssetReader(context: Context): JsonReader {
            val candidates = listOf("hurghada_map.bin", "hurghada_map.json.gz", "hurghada_map.json")
            for (name in candidates) {
                try {
                    val raw = context.assets.open(name)
                    val bis = BufferedInputStream(raw, 32 * 1024)
                    bis.mark(2)
                    val b0 = bis.read()
                    val b1 = bis.read()
                    bis.reset()
                    val stream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(bis, 32 * 1024) else bis
                    return JsonReader(InputStreamReader(stream, Charsets.UTF_8))
                } catch (_: FileNotFoundException) { }
            }
            val found = context.assets.list("")?.joinToString(", ") ?: "none"
            throw FileNotFoundException("hurghada_map.bin غير موجود في الـ APK (الموجود: $found)")
        }

        private class DynamicLongList(initialCapacity: Int = 65536) {
            var data = LongArray(initialCapacity)
            var size = 0
            fun add(v: Long) {
                if (size == data.size) data = data.copyOf(data.size * 2)
                data[size++] = v
            }
        }

        private class DynamicIntList(initialCapacity: Int = 16) {
            var data = IntArray(initialCapacity)
            var size = 0
            fun add(v: Int) {
                if (size == data.size) data = data.copyOf(data.size * 2)
                data[size++] = v
            }
            fun toArray(): IntArray = data.copyOf(size)
        }

        fun loadFromAssets(context: Context): HurghadaMapData {
            var coordScale = 1_000_000.0
            var hasWayFlags = true
            var sawMetaCoordScale = false

            val rawNodes = DynamicLongList(65536)
            val rawWays = ArrayList<RawWay>(16384)
            val namesList = ArrayList<String>(4096)
            val pois = ArrayList<PoiItem>(4096)
            val districts = ArrayList<DistrictLabel>(64)
            val rawCoast = ArrayList<LongArray>(8)
            val rawIslands = ArrayList<LongArray>(16)

            fun readPolyList(reader: JsonReader, target: ArrayList<LongArray>) {
                val buf = DynamicLongList(256)
                reader.beginArray()
                while (reader.hasNext()) {
                    buf.size = 0
                    reader.beginArray()
                    while (reader.hasNext()) buf.add(reader.nextLong())
                    reader.endArray()
                    if (buf.size >= 6) target.add(buf.data.copyOf(buf.size))
                }
                reader.endArray()
            }

            openMapAssetReader(context).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "meta" -> {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "coordScale" -> {
                                        coordScale = reader.nextDouble()
                                        sawMetaCoordScale = true
                                    }
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject()
                        }
                        "nodes" -> {
                            reader.beginArray()
                            while (reader.hasNext()) rawNodes.add(reader.nextLong())
                            reader.endArray()
                        }
                        "names" -> {
                            reader.beginArray()
                            while (reader.hasNext()) namesList.add(reader.nextString())
                            reader.endArray()
                        }
                        "ways" -> {
                            val nodeBuf = DynamicIntList(16)
                            reader.beginArray()
                            while (reader.hasNext()) {
                                reader.beginArray()
                                val wid = reader.nextLong()
                                val rc = reader.nextInt().toByte()
                                val ow = reader.nextInt()
                                val nIdx = reader.nextInt()
                                val flags = if (sawMetaCoordScale) reader.nextInt() else 0
                                nodeBuf.size = 0
                                while (reader.hasNext()) nodeBuf.add(reader.nextInt())
                                reader.endArray()
                                if (nodeBuf.size >= 2) {
                                    rawWays.add(RawWay(wid, rc, ow, nIdx, flags, nodeBuf.toArray()))
                                }
                            }
                            reader.endArray()
                        }
                        "pois" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                reader.beginArray()
                                val latRaw = reader.nextLong()
                                val lonRaw = reader.nextLong()
                                val nameAr = reader.nextString()
                                val nameEn = reader.nextString()
                                val cat = reader.nextString()
                                var prio = 2
                                var aliases = ""
                                if (reader.hasNext()) prio = reader.nextInt()
                                if (reader.hasNext()) aliases = reader.nextString()
                                while (reader.hasNext()) reader.skipValue()
                                reader.endArray()
                                pois.add(
                                    PoiItem(
                                        lat = latRaw / coordScale,
                                        lon = lonRaw / coordScale,
                                        nameAr = nameAr,
                                        nameEn = nameEn,
                                        category = cat,
                                        priority = prio,
                                        aliases = aliases
                                    )
                                )
                            }
                            reader.endArray()
                        }
                        "districts" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                reader.beginArray()
                                val latRaw = reader.nextLong()
                                val lonRaw = reader.nextLong()
                                val name = reader.nextString()
                                while (reader.hasNext()) reader.skipValue()
                                reader.endArray()
                                districts.add(DistrictLabel(latRaw / coordScale, lonRaw / coordScale, name))
                            }
                            reader.endArray()
                        }
                        "coast" -> readPolyList(reader, rawCoast)
                        "islands" -> readPolyList(reader, rawIslands)
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }

            if (!sawMetaCoordScale) {
                coordScale = 100_000.0
                hasWayFlags = false
            }

            val nodeCount = rawNodes.size / 2
            val nodeLat = DoubleArray(nodeCount)
            val nodeLon = DoubleArray(nodeCount)
            val nodeBuckets = HashMap<Long, ArrayList<Int>>(2048)

            for (i in 0 until nodeCount) {
                val lat = rawNodes.data[i * 2] / coordScale
                val lon = rawNodes.data[i * 2 + 1] / coordScale
                nodeLat[i] = lat
                nodeLon[i] = lon
                nodeBuckets.getOrPut(cellKey(lat, lon)) { ArrayList(4) }.add(i)
            }

            val names = namesList.toTypedArray()

            var totalSegs = 0
            for (w in rawWays) {
                totalSegs += (w.nodes.size - 1).coerceAtLeast(0)
            }
            val totalDirEdges = totalSegs * 2

            val segN1 = IntArray(totalSegs)
            val segN2 = IntArray(totalSegs)
            val segClass = ByteArray(totalSegs)
            val segOneway = ByteArray(totalSegs)
            val segIsRoundabout = BooleanArray(totalSegs)
            val segNameIdx = IntArray(totalSegs)
            val segWayId = LongArray(totalSegs)
            val segBuckets = HashMap<Long, ArrayList<Int>>(4096)

            val head = IntArray(nodeCount) { -1 }
            val edgeFrom = IntArray(totalDirEdges)
            val edgeTo = IntArray(totalDirEdges)
            val edgeNext = IntArray(totalDirEdges)
            val edgeDistM = FloatArray(totalDirEdges)
            val edgeClass = ByteArray(totalDirEdges)
            val edgeWayId = LongArray(totalDirEdges)
            val edgeNameIdx = IntArray(totalDirEdges)
            val edgeWrongWay = BooleanArray(totalDirEdges)
            val edgeIsRoundabout = BooleanArray(totalDirEdges)

            var sIdx = 0
            var eIdx = 0

            fun addDirEdge(u: Int, v: Int, dist: Float, rc: Byte, wid: Long, nIdx: Int, wrongWay: Boolean, isRb: Boolean) {
                edgeFrom[eIdx] = u
                edgeTo[eIdx] = v
                edgeDistM[eIdx] = dist
                edgeClass[eIdx] = rc
                edgeWayId[eIdx] = wid
                edgeNameIdx[eIdx] = nIdx
                edgeWrongWay[eIdx] = wrongWay
                edgeIsRoundabout[eIdx] = isRb
                edgeNext[eIdx] = head[u]
                head[u] = eIdx
                eIdx++
            }

            fun registerSegAlongCells(lat1: Double, lon1: Double, lat2: Double, lon2: Double, segId: Int) {
                val gx1 = floor(lon1 / GRID_CELL_DEG).toInt()
                val gy1 = floor(lat1 / GRID_CELL_DEG).toInt()
                val gx2 = floor(lon2 / GRID_CELL_DEG).toInt()
                val gy2 = floor(lat2 / GRID_CELL_DEG).toInt()
                val steps = max(abs(gx2 - gx1), abs(gy2 - gy1)).coerceAtLeast(1)
                var prevKey = Long.MIN_VALUE
                for (step in 0..steps) {
                    val t = step.toDouble() / steps.toDouble()
                    val lat = lat1 + (lat2 - lat1) * t
                    val lon = lon1 + (lon2 - lon1) * t
                    val k = cellKey(lat, lon)
                    if (k != prevKey) {
                        segBuckets.getOrPut(k) { ArrayList(4) }.add(segId)
                        prevKey = k
                    }
                }
            }

            for (w in rawWays) {
                val isRb = hasWayFlags && (w.flags and 1) != 0
                val nds = w.nodes
                for (k in 0 until nds.size - 1) {
                    val u = nds[k]
                    val v = nds[k + 1]
                    if (u == v || u < 0 || v < 0 || u >= nodeCount || v >= nodeCount) continue
                    val uLat = nodeLat[u]
                    val uLon = nodeLon[u]
                    val vLat = nodeLat[v]
                    val vLon = nodeLon[v]
                    val dist = GeoMath.fastDistanceMeters(uLat, uLon, vLat, vLon).coerceAtLeast(1f)

                    segN1[sIdx] = u
                    segN2[sIdx] = v
                    segClass[sIdx] = w.rclass
                    segOneway[sIdx] = w.oneway.toByte()
                    segIsRoundabout[sIdx] = isRb
                    segNameIdx[sIdx] = w.nameIdx
                    segWayId[sIdx] = w.wayId

                    registerSegAlongCells(uLat, uLon, vLat, vLon, sIdx)
                    sIdx++

                    when (w.oneway) {
                        1 -> {
                            addDirEdge(u, v, dist, w.rclass, w.wayId, w.nameIdx, false, isRb)
                            addDirEdge(v, u, dist, w.rclass, w.wayId, w.nameIdx, true, isRb)
                        }
                        -1 -> {
                            addDirEdge(v, u, dist, w.rclass, w.wayId, w.nameIdx, false, isRb)
                            addDirEdge(u, v, dist, w.rclass, w.wayId, w.nameIdx, true, isRb)
                        }
                        else -> {
                            addDirEdge(u, v, dist, w.rclass, w.wayId, w.nameIdx, false, isRb)
                            addDirEdge(v, u, dist, w.rclass, w.wayId, w.nameIdx, false, isRb)
                        }
                    }
                }
            }

            val poiBuckets = HashMap<Long, ArrayList<Int>>(1024)
            for (i in pois.indices) {
                val item = pois[i]
                if (item.priority <= 2 && item.category != "شارع") {
                    poiBuckets.getOrPut(cellKey(item.lat, item.lon)) { ArrayList(4) }.add(i)
                }
            }

            val coastLines = rawCoast.map { arr -> DoubleArray(arr.size) { j -> arr[j] / coordScale } }
            val islands = rawIslands.map { arr -> DoubleArray(arr.size) { j -> arr[j] / coordScale } }

            val segGrid = HashMap<Long, IntArray>(segBuckets.size)
            for ((k, list) in segBuckets) segGrid[k] = list.toIntArray()

            val nodeGrid = HashMap<Long, IntArray>(nodeBuckets.size)
            for ((k, list) in nodeBuckets) nodeGrid[k] = list.toIntArray()

            val poiGrid = HashMap<Long, IntArray>(poiBuckets.size)
            for ((k, list) in poiBuckets) poiGrid[k] = list.toIntArray()

            return HurghadaMapData(
                nodeCount = nodeCount,
                nodeLat = nodeLat,
                nodeLon = nodeLon,
                names = names,
                pois = pois,
                districts = districts,
                coastLines = coastLines,
                islands = islands,
                segCount = sIdx,
                segN1 = segN1,
                segN2 = segN2,
                segClass = segClass,
                segOneway = segOneway,
                segIsRoundabout = segIsRoundabout,
                segNameIdx = segNameIdx,
                segWayId = segWayId,
                head = head,
                edgeFrom = edgeFrom,
                edgeTo = edgeTo,
                edgeNext = edgeNext,
                edgeDistM = edgeDistM,
                edgeClass = edgeClass,
                edgeWayId = edgeWayId,
                edgeNameIdx = edgeNameIdx,
                edgeWrongWay = edgeWrongWay,
                edgeIsRoundabout = edgeIsRoundabout,
                segGrid = segGrid,
                nodeGrid = nodeGrid,
                poiGrid = poiGrid
            )
        }
    }

    /** Collects nearby road segment indices around (lat, lon) within cell radius without HashSet boxing churn. */
    fun collectNearbySegments(lat: Double, lon: Double, cellRadius: Int = 1): IntArray {
        val baseGx = floor(lon / GRID_CELL_DEG).toInt()
        val baseGy = floor(lat / GRID_CELL_DEG).toInt()
        val buf = IntArray(128)
        var out = buf
        var count = 0
        for (dx in -cellRadius..cellRadius) {
            for (dy in -cellRadius..cellRadius) {
                val key = ((baseGx + dx).toLong() shl 32) or ((baseGy + dy).toLong() and 0xFFFFFFFFL)
                val segs = segGrid[key] ?: continue
                for (s in segs) {
                    var dup = false
                    for (j in 0 until count) {
                        if (out[j] == s) { dup = true; break }
                    }
                    if (!dup) {
                        if (count == out.size) out = out.copyOf(out.size * 2)
                        out[count++] = s
                    }
                }
            }
        }
        return if (count == out.size) out else out.copyOf(count)
    }

    fun findNearestNode(lat: Double, lon: Double): Int {
        val baseGx = floor(lon / GRID_CELL_DEG).toInt()
        val baseGy = floor(lat / GRID_CELL_DEG).toInt()
        var bestNode = -1
        var bestDist = Float.MAX_VALUE

        for (radius in 0..6) {
            for (dx in -radius..radius) {
                for (dy in -radius..radius) {
                    if (radius > 0 && abs(dx) < radius && abs(dy) < radius) continue
                    val key = ((baseGx + dx).toLong() shl 32) or ((baseGy + dy).toLong() and 0xFFFFFFFFL)
                    val nodes = nodeGrid[key] ?: continue
                    for (idx in nodes) {
                        val d = GeoMath.fastDistanceMeters(lat, lon, nodeLat[idx], nodeLon[idx])
                        if (d < bestDist) {
                            bestDist = d
                            bestNode = idx
                        }
                    }
                }
            }
            if (bestNode != -1) return bestNode
        }
        for (i in 0 until nodeCount) {
            val d = GeoMath.fastDistanceMeters(lat, lon, nodeLat[i], nodeLon[i])
            if (d < bestDist) {
                bestDist = d
                bestNode = i
            }
        }
        return bestNode
    }

    fun findNearestWayInfo(lat: Double, lon: Double): WayHit? {
        val segs = collectNearbySegments(lat, lon, 1)
        var bestWay = -1L
        var bestName = ""
        var bestDist = Float.MAX_VALUE
        for (s in segs) {
            val u = segN1[s]
            val v = segN2[s]
            val proj = GeoMath.projectOntoSegment(lat, lon, nodeLat[u], nodeLon[u], nodeLat[v], nodeLon[v])
            if (proj.distM < bestDist) {
                bestDist = proj.distM
                bestWay = segWayId[s]
                bestName = names.getOrElse(segNameIdx[s]) { "" }
            }
        }
        if (bestWay > 0L) return WayHit(bestWay, bestName, bestDist)
        val node = findNearestNode(lat, lon)
        if (node < 0) return null
        val e = head[node]
        if (e < 0) return null
        return WayHit(
            edgeWayId[e],
            names.getOrElse(edgeNameIdx[e]) { "" },
            GeoMath.fastDistanceMeters(lat, lon, nodeLat[node], nodeLon[node])
        )
    }

    fun findNearestWayId(lat: Double, lon: Double): Long = findNearestWayInfo(lat, lon)?.wayId ?: -1L
}
