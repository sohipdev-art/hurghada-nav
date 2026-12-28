package com.hurghadanav.app.map

import com.hurghadanav.app.data.CustomShortcut
import com.hurghadanav.app.data.LatLon
import com.hurghadanav.app.data.NavRoute
import com.hurghadanav.app.data.RouteBumpHit
import com.hurghadanav.app.data.RouteManeuver
import com.hurghadanav.app.data.SpeedBump
import com.hurghadanav.app.data.TurnType
import com.hurghadanav.app.util.GeoMath
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

object HurghadaRouter {

    private class OpenNode(val idx: Int, val fScore: Float) : Comparable<OpenNode> {
        override fun compareTo(other: OpenNode): Int = fScore.compareTo(other.fScore)
    }

    private data class StartSeed(
        val targetNode: Int,
        val entryEdgeIdx: Int,
        val projPoint: LatLon,
        val seedCost: Float,
        val remDistM: Float
    )

    private data class EndTarget(
        val nodeIdx: Int,
        val extraPenaltyM: Float
    )

    fun computeRoute(
        map: HurghadaMapData,
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        destinationName: String,
        avoidedWayIds: Set<Long>,
        startBearing: Float = -1f,
        hasReliableHeading: Boolean = false,
        edgeSpeeds: Map<Long, Float> = emptyMap(),
        customShortcuts: List<CustomShortcut> = emptyList(),
        currentTimeBucket: Int = -1
    ): NavRoute? {
        val baseRoute = runAStar(
            map, startLat, startLon, endLat, endLon, destinationName,
            avoidedWayIds, startBearing, hasReliableHeading, allowWrongWayFallback = false,
            edgeSpeeds = edgeSpeeds
        ) ?: runAStar(
            map, startLat, startLon, endLat, endLon, destinationName,
            avoidedWayIds, startBearing, hasReliableHeading, allowWrongWayFallback = true,
            edgeSpeeds = edgeSpeeds
        ) ?: return null

        if (customShortcuts.isEmpty()) return baseRoute
        return maybeApplyShortcutBypass(
            map, baseRoute, startLat, startLon, endLat, endLon,
            destinationName, avoidedWayIds, startBearing, hasReliableHeading,
            edgeSpeeds, customShortcuts, currentTimeBucket
        )
    }

    /**
     * Finds best forward-aligned directed edges near the rider so divided dual-carriageways
     * NEVER snap to the opposite lane and skip a roundabout.
     */
    private fun findStartSeeds(
        map: HurghadaMapData,
        startLat: Double,
        startLon: Double,
        startBearing: Float,
        hasReliableHeading: Boolean,
        allowWrongWayFallback: Boolean
    ): List<StartSeed> {
        val segs = map.collectNearbySegments(startLat, startLon, 1)
        val candidates = ArrayList<StartSeed>()

        fun evaluateDirected(u: Int, v: Int, segLen: Float, wrongWay: Boolean) {
            if (wrongWay && !allowWrongWayFallback) return
            val proj = GeoMath.projectOntoSegment(
                startLat, startLon,
                map.nodeLat[u], map.nodeLon[u],
                map.nodeLat[v], map.nodeLon[v]
            )
            if (proj.distM > 65f) return

            // Match exact directed edge including wrongWay flag (handles parallel/opposite segments cleanly)
            var edgeIdx = -1
            var e = map.head[u]
            while (e != -1) {
                if (map.edgeTo[e] == v && map.edgeWrongWay[e] == wrongWay) {
                    edgeIdx = e
                    break
                }
                e = map.edgeNext[e]
            }
            if (edgeIdx == -1) return

            val edgeBearing = GeoMath.bearingDegrees(map.nodeLat[u], map.nodeLon[u], map.nodeLat[v], map.nodeLon[v])
            var dirPenalty = 0f
            if (startBearing >= 0f) {
                val diff = abs(GeoMath.angleDelta(startBearing, edgeBearing))
                dirPenalty = when {
                    diff > 110f -> if (hasReliableHeading) 260f else 110f
                    diff > 70f -> if (hasReliableHeading) 65f else 30f
                    diff < 35f -> -8f
                    else -> 0f
                }
            }
            val remToV = ((1.0 - proj.t) * segLen).toFloat().coerceAtLeast(0f)
            val wrongWayPen = if (wrongWay) 400f else 0f
            val alleyPen = if (map.edgeClass[edgeIdx].toInt() >= 5) 35f else 0f
            val cost = (proj.distM * 2.6f + remToV + dirPenalty + wrongWayPen + alleyPen).coerceAtLeast(0f)
            candidates.add(StartSeed(v, edgeIdx, LatLon(proj.projLat, proj.projLon), cost, remToV))
        }

        for (s in segs) {
            val u = map.segN1[s]
            val v = map.segN2[s]
            val segLen = GeoMath.fastDistanceMeters(map.nodeLat[u], map.nodeLon[u], map.nodeLat[v], map.nodeLon[v]).coerceAtLeast(1f)
            val ow = map.segOneway[s].toInt()
            when (ow) {
                1 -> {
                    evaluateDirected(u, v, segLen, wrongWay = false)
                    evaluateDirected(v, u, segLen, wrongWay = true)
                }
                -1 -> {
                    evaluateDirected(v, u, segLen, wrongWay = false)
                    evaluateDirected(u, v, segLen, wrongWay = true)
                }
                else -> {
                    evaluateDirected(u, v, segLen, wrongWay = false)
                    evaluateDirected(v, u, segLen, wrongWay = false)
                }
            }
        }

        candidates.sortBy { it.seedCost }
        if (candidates.isNotEmpty()) {
            val best = candidates.first().seedCost
            return candidates.filter { it.seedCost <= best + 45f }.take(4)
        }

        val fallbackNode = map.findNearestNode(startLat, startLon)
        return if (fallbackNode >= 0) {
            listOf(StartSeed(fallbackNode, -1, LatLon(map.nodeLat[fallbackNode], map.nodeLon[fallbackNode]), 0f, 0f))
        } else {
            emptyList()
        }
    }

    /**
     * Collects top candidate destination nodes so A* can terminate cleanly on the reachable
     * carriageway instead of forcing unnecessary U-turns around divided boulevards.
     */
    private fun findBestEndTargets(map: HurghadaMapData, endLat: Double, endLon: Double): List<EndTarget> {
        val segs = map.collectNearbySegments(endLat, endLon, 1)
        val bestPerNode = HashMap<Int, Float>(16)

        for (s in segs) {
            val u = map.segN1[s]
            val v = map.segN2[s]
            val proj = GeoMath.projectOntoSegment(endLat, endLon, map.nodeLat[u], map.nodeLon[u], map.nodeLat[v], map.nodeLon[v])
            val segLen = GeoMath.fastDistanceMeters(map.nodeLat[u], map.nodeLon[u], map.nodeLat[v], map.nodeLon[v])
            val distU = proj.distM + (proj.t * segLen).toFloat()
            val distV = proj.distM + ((1.0 - proj.t) * segLen).toFloat()
            val alleyPen = if (map.segClass[s].toInt() >= 5) 20f else 0f

            val prevU = bestPerNode[u]
            if (prevU == null || distU + alleyPen < prevU) bestPerNode[u] = distU + alleyPen
            val prevV = bestPerNode[v]
            if (prevV == null || distV + alleyPen < prevV) bestPerNode[v] = distV + alleyPen
        }

        if (bestPerNode.isNotEmpty()) {
            val sorted = bestPerNode.entries.sortedBy { it.value }
            val minD = sorted.first().value
            return sorted
                .filter { it.value <= minD + 45f }
                .take(4)
                .map { EndTarget(it.key, it.value - minD) }
        }

        val fallback = map.findNearestNode(endLat, endLon)
        return if (fallback >= 0) listOf(EndTarget(fallback, 0f)) else emptyList()
    }

    private fun runAStar(
        map: HurghadaMapData,
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        destinationName: String,
        avoidedWayIds: Set<Long>,
        startBearing: Float,
        hasReliableHeading: Boolean,
        allowWrongWayFallback: Boolean,
        edgeSpeeds: Map<Long, Float> = emptyMap()
    ): NavRoute? {
        val seeds = findStartSeeds(map, startLat, startLon, startBearing, hasReliableHeading, allowWrongWayFallback)
        val endTargets = findBestEndTargets(map, endLat, endLon)
        if (seeds.isEmpty() || endTargets.isEmpty()) return null

        val goalPenalties = HashMap<Int, Float>(endTargets.size * 2)
        for (t in endTargets) goalPenalties[t.nodeIdx] = t.extraPenaltyM

        val n = map.nodeCount
        val gScore = FloatArray(n) { Float.POSITIVE_INFINITY }
        val parentNode = IntArray(n) { -1 }
        val parentEdge = IntArray(n) { -1 }
        val seedForNode = HashMap<Int, StartSeed>()
        val closed = BooleanArray(n)

        val pq = PriorityQueue<OpenNode>(256)
        for (sd in seeds) {
            if (sd.seedCost < gScore[sd.targetNode]) {
                gScore[sd.targetNode] = sd.seedCost
                seedForNode[sd.targetNode] = sd
                pq.add(OpenNode(sd.targetNode, sd.seedCost + heuristic(map, sd.targetNode, endLat, endLon)))
            }
        }

        var reachedNode = -1
        var bestReachedScore = Float.POSITIVE_INFINITY

        while (pq.isNotEmpty()) {
            val cur = pq.poll() ?: break
            val u = cur.idx
            if (closed[u]) continue

            val goalExtra = goalPenalties[u]
            if (goalExtra != null) {
                val total = gScore[u] + goalExtra
                if (total < bestReachedScore) {
                    bestReachedScore = total
                    reachedNode = u
                }
                // Stop once queue's minimum fScore cannot beat bestReachedScore
                val nextMin = pq.peek()?.fScore ?: Float.POSITIVE_INFINITY
                if (bestReachedScore <= nextMin || goalPenalties.size == 1) {
                    break
                }
            }
            if (bestReachedScore < Float.POSITIVE_INFINITY && cur.fScore >= bestReachedScore) {
                break
            }

            closed[u] = true
            val pe = parentEdge[u]
            val prevBearing = if (pe >= 0) {
                val pu = map.edgeFrom[pe]
                GeoMath.bearingDegrees(map.nodeLat[pu], map.nodeLon[pu], map.nodeLat[u], map.nodeLon[u])
            } else {
                startBearing
            }
            val prevClass = if (pe >= 0) map.edgeClass[pe].toInt() else -1

            var e = map.head[u]
            while (e != -1) {
                val isWrong = map.edgeWrongWay[e]
                if (!isWrong || allowWrongWayFallback) {
                    val v = map.edgeTo[e]
                    if (!closed[v]) {
                        var mult = edgeMultiplier(map.edgeClass[e], map.edgeWayId[e], avoidedWayIds, edgeSpeeds)
                        if (isWrong) mult *= 14.0f
                        var turnPen = 0f
                        if (prevBearing >= 0f && !map.edgeIsRoundabout[e]) {
                            val nextBearing = GeoMath.bearingDegrees(
                                map.nodeLat[u], map.nodeLon[u],
                                map.nodeLat[v], map.nodeLon[v]
                            )
                            val turnDeg = abs(GeoMath.angleDelta(prevBearing, nextBearing))
                            if (turnDeg > 145f) {
                                turnPen += 32f // Discourage abrupt U-turns / hairpins
                            } else if (turnDeg > 65f && prevClass in 1..2 && map.edgeClass[e].toInt() >= 4) {
                                turnPen += 14f // Discourage diving off main roads for tiny side-street shortcuts
                            }
                        }
                        val tentativeG = gScore[u] + map.edgeDistM[e] * mult + turnPen
                        if (tentativeG < gScore[v]) {
                            gScore[v] = tentativeG
                            parentNode[v] = u
                            parentEdge[v] = e
                            val f = tentativeG + heuristic(map, v, endLat, endLon)
                            pq.add(OpenNode(v, f))
                        }
                    }
                }
                e = map.edgeNext[e]
            }
        }

        if (reachedNode < 0) return null

        val goalLat = map.nodeLat[reachedNode]
        val goalLon = map.nodeLon[reachedNode]

        val revNodes = ArrayList<Int>()
        val revEdges = ArrayList<Int>()
        var cur = reachedNode
        while (cur != -1) {
            revNodes.add(cur)
            val pe = parentEdge[cur]
            if (pe != -1) revEdges.add(pe)
            cur = parentNode[cur]
        }
        revNodes.reverse()
        revEdges.reverse()

        val winningSeed = seedForNode[revNodes.first()]
        val nodeIndices = revNodes.toIntArray()
        val points = ArrayList<LatLon>(nodeIndices.size + 2)

        var leadInM = 0f
        if (winningSeed != null && winningSeed.remDistM > 2f) {
            points.add(winningSeed.projPoint)
            leadInM = winningSeed.remDistM
        }
        for (idx in nodeIndices) {
            points.add(LatLon(map.nodeLat[idx], map.nodeLon[idx]))
        }
        val tailDist = GeoMath.fastDistanceMeters(goalLat, goalLon, endLat, endLon)
        if (tailDist in 3f..120f) {
            points.add(LatLon(endLat, endLon))
        }

        // Exact cumulative distances for every polyline point (single source of truth for UI & maneuvers)
        val pointCumDist = FloatArray(points.size)
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            pointCumDist[i] = pointCumDist[i - 1] + GeoMath.fastDistanceMeters(a.lat, a.lon, b.lat, b.lon)
        }
        val totalDistM = pointCumDist.lastOrNull() ?: 0f

        val nodeCumDist = FloatArray(nodeIndices.size)
        nodeCumDist[0] = leadInM
        for (i in 0 until revEdges.size) {
            nodeCumDist[i + 1] = nodeCumDist[i] + map.edgeDistM[revEdges[i]]
        }

        val maneuvers = buildManeuvers(
            map, nodeIndices, revEdges, nodeCumDist, totalDistM,
            winningSeed, destinationName, endLat, endLon, goalLat, goalLon, tailDist
        )
        val estMin = (totalDistM / 533f).roundToInt().coerceAtLeast(1)

        return NavRoute(
            nodeIndices = nodeIndices,
            points = points,
            pointCumDist = pointCumDist,
            totalDistanceM = totalDistM,
            estimatedMinutes = estMin,
            maneuvers = maneuvers,
            destinationName = destinationName
        )
    }

    /** Finds confirmed speed bumps sitting along an active route (within 15m laterally, matching travel direction). */
    fun findBumpsAlongRoute(route: NavRoute, bumps: List<SpeedBump>): List<RouteBumpHit> {
        if (bumps.isEmpty() || route.points.size < 2) return emptyList()
        val hits = ArrayList<RouteBumpHit>()
        val pts = route.points
        val cum = route.pointCumDist
        for (b in bumps) {
            var bestDist = Float.MAX_VALUE
            var bestRouteM = 0f
            var bestSegBearing = 0f
            for (i in 0 until pts.size - 1) {
                val a = pts[i]
                val c = pts[i + 1]
                // Fast bounding-box rejection
                val minLat = minOf(a.lat, c.lat) - 0.00025
                val maxLat = maxOf(a.lat, c.lat) + 0.00025
                if (b.lat < minLat || b.lat > maxLat) continue
                val minLon = minOf(a.lon, c.lon) - 0.00028
                val maxLon = maxOf(a.lon, c.lon) + 0.00028
                if (b.lon < minLon || b.lon > maxLon) continue

                val proj = GeoMath.projectOntoSegment(b.lat, b.lon, a.lat, a.lon, c.lat, c.lon)
                if (proj.distM < bestDist) {
                    bestDist = proj.distM
                    val segLen = if (i + 1 < cum.size) cum[i + 1] - cum[i] else 0f
                    bestRouteM = (if (i < cum.size) cum[i] else 0f) + (proj.t * segLen).toFloat()
                    bestSegBearing = GeoMath.bearingDegrees(a.lat, a.lon, c.lat, c.lon)
                }
            }
            if (bestDist <= 15f) {
                val dirOk = b.bearing < 0f || abs(GeoMath.angleDelta(bestSegBearing, b.bearing)) <= 75f
                if (dirOk) {
                    hits.add(RouteBumpHit(b, bestRouteM))
                }
            }
        }
        hits.sortBy { it.distanceFromStartM }
        return hits
    }

    private fun buildManeuvers(
        map: HurghadaMapData,
        nodeIndices: IntArray,
        edges: List<Int>,
        cumDist: FloatArray,
        totalPolyDistM: Float,
        winningSeed: StartSeed?,
        destinationName: String,
        endLat: Double,
        endLon: Double,
        goalLat: Double,
        goalLon: Double,
        tailDist: Float
    ): List<RouteManeuver> {
        val maneuvers = ArrayList<RouteManeuver>()
        val edgeCount = edges.size
        val arrLat = if (tailDist in 3f..120f) endLat else goalLat
        val arrLon = if (tailDist in 3f..120f) endLon else goalLon

        if (edgeCount == 0) {
            maneuvers.add(RouteManeuver(nodeIndices.last(), arrLat, arrLon, TurnType.ARRIVED, destinationName, totalPolyDistM))
            return maneuvers
        }

        fun bearingBack(nodePos: Int): Float {
            var k = nodePos
            var acc = 0f
            while (k > 0 && acc < 22f) {
                acc += map.edgeDistM[edges[k - 1]]
                k--
            }
            if (k == nodePos && winningSeed != null) {
                return GeoMath.bearingDegrees(
                    winningSeed.projPoint.lat, winningSeed.projPoint.lon,
                    map.nodeLat[nodeIndices[nodePos]], map.nodeLon[nodeIndices[nodePos]]
                )
            }
            return GeoMath.bearingDegrees(
                map.nodeLat[nodeIndices[k]], map.nodeLon[nodeIndices[k]],
                map.nodeLat[nodeIndices[nodePos]], map.nodeLon[nodeIndices[nodePos]]
            )
        }

        fun bearingForward(nodePos: Int): Float {
            var k = nodePos
            var acc = 0f
            while (k < edgeCount && acc < 22f) {
                acc += map.edgeDistM[edges[k]]
                k++
            }
            return GeoMath.bearingDegrees(
                map.nodeLat[nodeIndices[nodePos]], map.nodeLon[nodeIndices[nodePos]],
                map.nodeLat[nodeIndices[k]], map.nodeLon[nodeIndices[k]]
            )
        }

        var i = 0
        var lastManeuverDist = -100f

        while (i < edgeCount) {
            if (map.edgeIsRoundabout[edges[i]]) {
                val enterNodePos = i
                var rbEnd = i
                var exitsPassed = 0
                while (rbEnd < edgeCount && map.edgeIsRoundabout[edges[rbEnd]]) {
                    val rbNode = nodeIndices[rbEnd + 1]
                    var hasExit = false
                    var e = map.head[rbNode]
                    while (e != -1) {
                        if (!map.edgeWrongWay[e] && !map.edgeIsRoundabout[e]) {
                            hasExit = true
                            break
                        }
                        e = map.edgeNext[e]
                    }
                    if (hasExit) exitsPassed++
                    rbEnd++
                }
                val exitNum = exitsPassed.coerceAtLeast(1)
                val inBearing = bearingBack(enterNodePos)
                val outBearing = if (rbEnd < edgeCount) bearingForward(rbEnd) else bearingBack(rbEnd)
                val netDelta = GeoMath.angleDelta(inBearing, outBearing)

                val rbTurn = when {
                    abs(netDelta) >= 135f -> TurnType.ROUNDABOUT_UTURN
                    netDelta >= 35f -> TurnType.ROUNDABOUT_RIGHT
                    netDelta <= -35f -> TurnType.ROUNDABOUT_LEFT
                    else -> TurnType.ROUNDABOUT_STRAIGHT
                }
                val rbName = map.names.getOrElse(map.edgeNameIdx[edges[enterNodePos]]) { "" }.ifBlank {
                    if (rbEnd < edgeCount) map.names.getOrElse(map.edgeNameIdx[edges[rbEnd]]) { "" } else ""
                }
                val enterNode = nodeIndices[enterNodePos]
                maneuvers.add(
                    RouteManeuver(
                        nodeIdx = enterNode,
                        lat = map.nodeLat[enterNode],
                        lon = map.nodeLon[enterNode],
                        turnType = rbTurn,
                        streetName = rbName,
                        distanceFromStartM = cumDist[enterNodePos],
                        exitNumber = exitNum
                    )
                )
                lastManeuverDist = cumDist[rbEnd]
                i = rbEnd
                continue
            }

            if (i > 0 && (cumDist[i] - lastManeuverDist) >= 22f) {
                val u = nodeIndices[i]
                var legalOutCount = 0
                var e = map.head[u]
                while (e != -1) {
                    if (!map.edgeWrongWay[e]) legalOutCount++
                    e = map.edgeNext[e]
                }

                val bIn = bearingBack(i)
                val bOut = bearingForward(i)
                val delta = GeoMath.angleDelta(bIn, bOut)
                val absDelta = abs(delta)

                val isIntersection = legalOutCount >= 3 || map.edgeNameIdx[edges[i]] != map.edgeNameIdx[edges[i - 1]]
                val turnType = when {
                    absDelta >= 135f -> TurnType.UTURN
                    delta >= 52f -> TurnType.RIGHT
                    delta <= -52f -> TurnType.LEFT
                    isIntersection && delta >= 30f -> TurnType.SLIGHT_RIGHT
                    isIntersection && delta <= -30f -> TurnType.SLIGHT_LEFT
                    else -> null
                }

                if (turnType != null) {
                    val stName = map.names.getOrElse(map.edgeNameIdx[edges[i]]) { "" }
                    maneuvers.add(
                        RouteManeuver(
                            nodeIdx = u,
                            lat = map.nodeLat[u],
                            lon = map.nodeLon[u],
                            turnType = turnType,
                            streetName = stName,
                            distanceFromStartM = cumDist[i]
                        )
                    )
                    lastManeuverDist = cumDist[i]
                }
            }
            i++
        }

        maneuvers.add(
            RouteManeuver(
                nodeIdx = nodeIndices.last(),
                lat = arrLat,
                lon = arrLon,
                turnType = TurnType.ARRIVED,
                streetName = destinationName,
                distanceFromStartM = totalPolyDistM
            )
        )
        return maneuvers
    }

    private fun heuristic(map: HurghadaMapData, node: Int, goalLat: Double, goalLon: Double): Float {
        return 0.98f * GeoMath.fastDistanceMeters(map.nodeLat[node], map.nodeLon[node], goalLat, goalLon)
    }

    private fun edgeMultiplier(
        roadClass: Byte,
        wayId: Long,
        avoidedWayIds: Set<Long>,
        edgeSpeeds: Map<Long, Float> = emptyMap()
    ): Float {
        val rc = roadClass.toInt()
        var m = when (rc) {
            1 -> 1.00f
            2 -> 1.02f
            3 -> 1.05f
            4 -> 1.15f
            else -> 3.20f
        }
        if (avoidedWayIds.contains(wayId)) {
            m *= 25.0f
        } else {
            val learnedSpd = edgeSpeeds[wayId]
            if (learnedSpd != null && learnedSpd > 1f) {
                val nominal = when (rc) {
                    1 -> 44f
                    2 -> 36f
                    3 -> 28f
                    4 -> 22f
                    else -> 14f
                }
                val ratio = (nominal / learnedSpd.coerceIn(7f, 65f)).coerceIn(0.84f, 1.50f)
                m *= ratio
            }
        }
        return m
    }

    /**
     * Evaluates confirmed personal shortcuts whose start/end fall near the base route.
     * If a shortcut matches the current time bucket and genuinely shortens the trip (>= 35m),
     * splices it right into the active route polyline.
     */
    private fun maybeApplyShortcutBypass(
        map: HurghadaMapData,
        base: NavRoute,
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        destinationName: String,
        avoidedWayIds: Set<Long>,
        startBearing: Float,
        hasReliableHeading: Boolean,
        edgeSpeeds: Map<Long, Float>,
        shortcuts: List<CustomShortcut>,
        timeBucket: Int
    ): NavRoute {
        if (base.points.size < 3 || base.totalDistanceM < 250f) return base
        val bucketBit = if (timeBucket in 0..3) (1 shl timeBucket) else 0b1111
        var bestRoute = base

        for (sc in shortcuts) {
            if (!sc.confirmed || sc.points.size < 2) continue
            if (timeBucket in 0..3 && (sc.timeBucketMask and bucketBit) == 0) continue

            val sStart = sc.points.first()
            val sEnd = sc.points.last()
            val (idxA, distA) = nearestPointOnRoute(base.points, sStart)
            val (idxB, distB) = nearestPointOnRoute(base.points, sEnd)
            if (distA > 65f || distB > 65f || idxA == idxB) continue

            val forward = idxA < idxB
            val enterIdx = if (forward) idxA else idxB
            val exitIdx = if (forward) idxB else idxA
            val scPts = if (forward) sc.points else sc.points.asReversed()
            val scLenM = if (sc.distanceM > 1f) sc.distanceM else computePolyLen(scPts)
            val replacedDistM = base.pointCumDist[exitIdx] - base.pointCumDist[enterIdx]
            if (scLenM + 35f >= replacedDistM) continue

            val merged = ArrayList<LatLon>(base.points.size + scPts.size)
            for (i in 0..enterIdx) merged.add(base.points[i])
            for (p in scPts) merged.add(p)
            for (i in exitIdx until base.points.size) merged.add(base.points[i])

            val cum = FloatArray(merged.size)
            for (i in 1 until merged.size) {
                cum[i] = cum[i - 1] + GeoMath.fastDistanceMeters(
                    merged[i - 1].lat, merged[i - 1].lon, merged[i].lat, merged[i].lon
                )
            }
            val total = cum.lastOrNull() ?: continue
            if (total + 30f < bestRoute.totalDistanceM) {
                val estMin = (total / 533f).roundToInt().coerceAtLeast(1)
                val updatedManeuvers = base.maneuvers.toMutableList()
                val scDistFromStart = cum[enterIdx]
                updatedManeuvers.add(
                    RouteManeuver(
                        nodeIdx = -1,
                        lat = scPts.first().lat,
                        lon = scPts.first().lon,
                        turnType = TurnType.STRAIGHT,
                        streetName = "اختصارك: ${sc.name}",
                        distanceFromStartM = scDistFromStart
                    )
                )
                updatedManeuvers.sortBy { it.distanceFromStartM }
                bestRoute = bestRoute.copy(
                    points = merged,
                    pointCumDist = cum,
                    totalDistanceM = total,
                    estimatedMinutes = estMin,
                    maneuvers = updatedManeuvers
                )
            }
        }
        return bestRoute
    }

    private fun nearestPointOnRoute(points: List<LatLon>, target: LatLon): Pair<Int, Float> {
        var bestIdx = 0
        var bestD = Float.MAX_VALUE
        for (i in points.indices) {
            val d = GeoMath.fastDistanceMeters(points[i].lat, points[i].lon, target.lat, target.lon)
            if (d < bestD) {
                bestD = d
                bestIdx = i
            }
        }
        return bestIdx to bestD
    }

    private fun computePolyLen(pts: List<LatLon>): Float {
        var sum = 0f
        for (i in 1 until pts.size) {
            sum += GeoMath.fastDistanceMeters(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon)
        }
        return sum
    }
}
