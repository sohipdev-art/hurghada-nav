package com.hurghadanav.app

import com.hurghadanav.app.data.SpeedBump
import com.hurghadanav.app.data.TurnType
import com.hurghadanav.app.map.HurghadaMapData
import com.hurghadanav.app.map.HurghadaRouter
import com.hurghadanav.app.util.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HurghadaRouterTest {

    /**
     * Builds a small diamond road network:
     *   0 (south) -> 1 (west, way 101, primary) -> 3 (north)
     *   0 (south) -> 2 (east, way 102, primary) -> 3 (north)
     * Optional oneway on west leg (0 -> 1) and bump on east leg.
     */
    private fun buildGraph(
        westOneway: Byte = 0,
        eastOneway: Byte = 0,
        westClass: Byte = 1,
        eastClass: Byte = 1
    ): HurghadaMapData {
        val nodeLat = doubleArrayOf(27.2500, 27.2520, 27.2520, 27.2540)
        val nodeLon = doubleArrayOf(33.8100, 33.8090, 33.8115, 33.8100)
        val names = arrayOf("", "شارع غرب", "شارع شرق")

        // 4 segments: 0-1, 1-3, 0-2, 2-3
        val segN1 = intArrayOf(0, 1, 0, 2)
        val segN2 = intArrayOf(1, 3, 2, 3)
        val segClass = byteArrayOf(westClass, westClass, eastClass, eastClass)
        val segOneway = byteArrayOf(westOneway, westOneway, eastOneway, eastOneway)
        val segIsRb = BooleanArray(4)
        val segNameIdx = intArrayOf(1, 1, 2, 2)
        val segWayId = longArrayOf(101L, 101L, 102L, 102L)

        val head = IntArray(4) { -1 }
        val edgeFrom = IntArray(8)
        val edgeTo = IntArray(8)
        val edgeNext = IntArray(8)
        val edgeDistM = FloatArray(8)
        val edgeClass = ByteArray(8)
        val edgeWayId = LongArray(8)
        val edgeNameIdx = IntArray(8)
        val edgeWrongWay = BooleanArray(8)
        val edgeIsRb = BooleanArray(8)
        var ei = 0
        fun addE(u: Int, v: Int, rc: Byte, wid: Long, nIdx: Int, wrong: Boolean) {
            edgeFrom[ei] = u
            edgeTo[ei] = v
            edgeDistM[ei] = GeoMath.fastDistanceMeters(nodeLat[u], nodeLon[u], nodeLat[v], nodeLon[v])
            edgeClass[ei] = rc
            edgeWayId[ei] = wid
            edgeNameIdx[ei] = nIdx
            edgeWrongWay[ei] = wrong
            edgeIsRb[ei] = false
            edgeNext[ei] = head[u]
            head[u] = ei
            ei++
        }
        for (s in 0 until 4) {
            val u = segN1[s]; val v = segN2[s]; val ow = segOneway[s].toInt()
            addE(u, v, segClass[s], segWayId[s], segNameIdx[s], ow == -1)
            addE(v, u, segClass[s], segWayId[s], segNameIdx[s], ow == 1)
        }

        val segGrid = HashMap<Long, IntArray>()
        val nodeGrid = HashMap<Long, IntArray>()
        for (i in 0 until 4) {
            val k = HurghadaMapData.cellKey(nodeLat[i], nodeLon[i])
            nodeGrid[k] = (nodeGrid[k] ?: IntArray(0)) + i
        }
        for (s in 0 until 4) {
            val k1 = HurghadaMapData.cellKey(nodeLat[segN1[s]], nodeLon[segN1[s]])
            val k2 = HurghadaMapData.cellKey(nodeLat[segN2[s]], nodeLon[segN2[s]])
            segGrid[k1] = ((segGrid[k1] ?: IntArray(0)).toSet() + s).toIntArray()
            segGrid[k2] = ((segGrid[k2] ?: IntArray(0)).toSet() + s).toIntArray()
        }

        return HurghadaMapData(
            nodeCount = 4, nodeLat = nodeLat, nodeLon = nodeLon, names = names,
            pois = emptyList(), districts = emptyList(), coastLines = emptyList(), islands = emptyList(),
            segCount = 4, segN1 = segN1, segN2 = segN2, segClass = segClass, segOneway = segOneway,
            segIsRoundabout = segIsRb, segNameIdx = segNameIdx, segWayId = segWayId,
            head = head, edgeFrom = edgeFrom, edgeTo = edgeTo, edgeNext = edgeNext,
            edgeDistM = edgeDistM, edgeClass = edgeClass, edgeWayId = edgeWayId,
            edgeNameIdx = edgeNameIdx, edgeWrongWay = edgeWrongWay, edgeIsRoundabout = edgeIsRb,
            segGrid = segGrid, nodeGrid = nodeGrid, poiGrid = HashMap()
        )
    }

    @Test
    fun avoidsBlockedWayAndPicksAlternative() {
        val map = buildGraph()
        val normal = HurghadaRouter.computeRoute(map, 27.2500, 33.8100, 27.2540, 33.8100, "الشمال", emptySet())
        assertNotNull(normal)
        assertTrue(normal!!.nodeIndices.contains(1)) // west is slightly shorter

        val detoured = HurghadaRouter.computeRoute(map, 27.2500, 33.8100, 27.2540, 33.8100, "الشمال", setOf(101L))
        assertNotNull(detoured)
        assertTrue(detoured!!.nodeIndices.contains(2)) // detours via east
    }

    @Test
    fun respectsOnewayDirection() {
        val map = buildGraph(westOneway = -1) // west is south-bound only, cannot travel 0->1
        val route = HurghadaRouter.computeRoute(map, 27.2500, 33.8100, 27.2540, 33.8100, "الشمال", emptySet())
        assertNotNull(route)
        assertTrue(route!!.nodeIndices.contains(2))
        assertEquals(TurnType.ARRIVED, route.maneuvers.last().turnType)
        assertEquals(route.points.size, route.pointCumDist.size)
        assertEquals(route.totalDistanceM, route.pointCumDist.last(), 0.01f)
    }

    @Test
    fun detectsSpeedBumpsAlongRoute() {
        val map = buildGraph()
        val route = HurghadaRouter.computeRoute(map, 27.2500, 33.8100, 27.2540, 33.8100, "الشمال", emptySet())!!
        val onRouteBump = SpeedBump(id = 1L, lat = 27.2520, lon = 33.8090, bearing = -1f)
        val offRouteBump = SpeedBump(id = 2L, lat = 27.2600, lon = 33.8250, bearing = -1f)
        val hits = HurghadaRouter.findBumpsAlongRoute(route, listOf(onRouteBump, offRouteBump))
        assertEquals(1, hits.size)
        assertEquals(1L, hits.first().bump.id)
    }

    @Test
    fun biasesRouteUsingLearnedEdgeSpeeds() {
        val map = buildGraph()
        // West way (101) heavily congested at 10 km/h; east way (102) flowing at 45 km/h
        val speeds = mapOf(101L to 10f, 102L to 45f)
        val route = HurghadaRouter.computeRoute(
            map, 27.2500, 33.8100, 27.2540, 33.8100, "الشمال",
            emptySet(), edgeSpeeds = speeds
        )
        assertNotNull(route)
        assertTrue(route!!.nodeIndices.contains(2))
    }

    @Test
    fun splicesConfirmedShortcutWhenShorter() {
        val map = buildGraph()
        val base = HurghadaRouter.computeRoute(map, 27.2500, 33.8100, 27.2540, 33.8100, "الشمال", emptySet())!!
        val shortcut = com.hurghadanav.app.data.CustomShortcut(
            id = 7L,
            name = "اختصار النص",
            points = listOf(
                com.hurghadanav.app.data.LatLon(27.2500, 33.8100),
                com.hurghadanav.app.data.LatLon(27.2520, 33.8100),
                com.hurghadanav.app.data.LatLon(27.2540, 33.8100)
            ),
            distanceM = 445f,
            timeBucketMask = 0b1111,
            confirmed = true
        )
        val routed = HurghadaRouter.computeRoute(
            map, 27.2500, 33.8100, 27.2540, 33.8100, "الشمال",
            emptySet(), customShortcuts = listOf(shortcut), currentTimeBucket = 1
        )!!
        assertTrue(routed.totalDistanceM < base.totalDistanceM - 25f)
        assertTrue(routed.maneuvers.any { it.streetName.contains("اختصارك: اختصار النص") })
    }
}
