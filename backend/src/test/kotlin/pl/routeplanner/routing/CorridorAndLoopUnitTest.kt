package pl.routeplanner.routing

import com.graphhopper.ResponsePath
import com.graphhopper.routing.weighting.Weighting
import com.graphhopper.util.EdgeIteratorState
import com.graphhopper.util.PointList
import com.graphhopper.util.exceptions.ConnectionNotFoundException
import com.graphhopper.util.exceptions.PointNotFoundException
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import pl.routeplanner.api.*
import java.lang.reflect.Proxy
import java.util.BitSet

class CorridorAndLoopUnitTest {

    private fun fakeEdgeState(edgeId: Int): EdgeIteratorState {
        return Proxy.newProxyInstance(
            EdgeIteratorState::class.java.classLoader,
            arrayOf(EdgeIteratorState::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getEdge" -> edgeId
                else -> 0
            }
        } as EdgeIteratorState
    }

    private fun fakeDelegateWeighting(baseWeight: Double, baseMillis: Long): Weighting {
        return object : Weighting {
            override fun calcMinWeightPerDistance(): Double = 0.05
            override fun calcEdgeWeight(edgeState: EdgeIteratorState, reverse: Boolean): Double = baseWeight
            override fun calcEdgeMillis(edgeState: EdgeIteratorState, reverse: Boolean): Long = baseMillis
            override fun calcTurnWeight(inEdge: Int, viaNode: Int, outEdge: Int): Double = 0.0
            override fun calcTurnMillis(inEdge: Int, viaNode: Int, outEdge: Int): Long = 0L
            override fun hasTurnCosts(): Boolean = false
            override fun getName(): String = "custom"
        }
    }

    @Test
    fun `CorridorPenaltyWeighting multiplies penalized edges and preserves LM admissibility`() {
        val penalized = BitSet()
        penalized.set(42)
        val delegate = fakeDelegateWeighting(baseWeight = 10.0, baseMillis = 5000L)
        val weighting = CorridorPenaltyWeighting(delegate, penalized, penaltyMultiplier = 5.0)

        assertEquals(0.05, weighting.calcMinWeightPerDistance(), 1e-9)
        assertEquals(50.0, weighting.calcEdgeWeight(fakeEdgeState(42), false), 1e-6)
        assertEquals(10.0, weighting.calcEdgeWeight(fakeEdgeState(99), false), 1e-6)
        // Travel time must NOT be inflated by penalty multiplier
        assertEquals(5000L, weighting.calcEdgeMillis(fakeEdgeState(42), false))

        // Reject invalid multiplier < 1.0 or Infinity
        assertThrows(IllegalArgumentException::class.java) {
            CorridorPenaltyWeighting(delegate, penalized, penaltyMultiplier = 0.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CorridorPenaltyWeighting(delegate, penalized, penaltyMultiplier = Double.POSITIVE_INFINITY)
        }
    }

    @Test
    fun `adaptiveExemptRadiusM scales properly between 100m and 500m`() {
        assertEquals(100.0, CorridorBuilder.adaptiveExemptRadiusM(1.0), 0.1)
        assertEquals(320.0, CorridorBuilder.adaptiveExemptRadiusM(4.0), 0.1)
        assertEquals(500.0, CorridorBuilder.adaptiveExemptRadiusM(20.0), 0.1)
        assertEquals(500.0, CorridorBuilder.adaptiveExemptRadiusM(60.0), 0.1)
    }

    @Test
    fun `computeOverlapPct returns 0 for disjoint loop and ~100 for identical out-and-back`() {
        val start = LatLng(50.000, 22.000)
        val turnaround = LatLng(50.020, 22.000) // ~2.2 km north

        // Outbound goes east bow: (0,0) -> (0.010, +0.012) -> (0.020, 0)
        val outPoints = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.010, 22.012, 200.0),
            RoutePoint(50.020, 22.000, 200.0)
        )
        val outEdges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1400.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1400.0, false)
        )

        // 1. Completely disjoint return goes west bow: (0.020, 0) -> (0.010, -0.012) -> (0,0)
        val disjointRetPoints = listOf(
            RoutePoint(50.020, 22.000, 200.0),
            RoutePoint(50.010, 21.988, 200.0),
            RoutePoint(50.000, 22.000, 200.0)
        )
        val disjointRetEdges = listOf(
            EdgeMetadata(3, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1400.0, false),
            EdgeMetadata(4, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1400.0, false)
        )

        val disjointOverlap = CorridorBuilder.computeOverlapPct(
            outPoints, outEdges, disjointRetPoints, disjointRetEdges, start, turnaround
        )
        assertEquals(0.0, disjointOverlap, 0.1, "Disjoint loop should have 0% overlap")

        // 2. Exact out-and-back retracing the same edges in reverse
        val sameRetPoints = outPoints.reversed()
        val sameRetEdges = listOf(
            EdgeMetadata(2, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1400.0, false),
            EdgeMetadata(1, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1400.0, false)
        )
        val outAndBackOverlap = CorridorBuilder.computeOverlapPct(
            outPoints, outEdges, sameRetPoints, sameRetEdges, start, turnaround
        )
        assertEquals(100.0, outAndBackOverlap, 0.5, "Out-and-back should report ~100% overlap")

        // 3. Parallel sidewalk 20m away (different edgeIds!) should STILL be caught by 40m corridor
        val parallelRetPoints = outPoints.reversed().map {
            RoutePoint(it.lat, it.lng + 0.00025, it.ele) // ~18m east
        }
        val parallelRetEdges = listOf(
            EdgeMetadata(91, 0, 1, SurfaceCategory.PAVING, false, "FOOTWAY", 0.0, 1400.0, false),
            EdgeMetadata(92, 1, 2, SurfaceCategory.PAVING, false, "FOOTWAY", 0.0, 1400.0, false)
        )
        val parallelOverlap = CorridorBuilder.computeOverlapPct(
            outPoints, outEdges, parallelRetPoints, parallelRetEdges, start, turnaround
        )
        assertTrue(parallelOverlap > 90.0, "Parallel sidewalk within 40m must be detected as overlap, got $parallelOverlap%")

        // 4. Long 2-vertex straight edge crossing perpendicularly near its start vertex should NOT
        //    report 100% overlap (regression for single-vertex (fromIdx+toIdx)/2 bug)
        val crossStart = LatLng(50.000, 22.000)
        val crossTurn = LatLng(50.010, 22.000)
        val crossOutPts = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.005, 22.000, 200.0), // crossing point X
            RoutePoint(50.005, 22.012, 200.0), // 860m straight east (2-vertex edge!)
            RoutePoint(50.010, 22.000, 200.0)
        )
        val crossOutEdges = listOf(
            EdgeMetadata(10, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 556.0, false),
            EdgeMetadata(11, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 860.0, false),
            EdgeMetadata(12, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1020.0, false)
        )
        val crossRetPts = listOf(
            RoutePoint(50.010, 22.000, 200.0),
            RoutePoint(50.005, 21.9999, 200.0), // passes within ~7m of crossing X, then heads far west
            RoutePoint(50.005, 21.988, 200.0),
            RoutePoint(50.000, 22.000, 200.0)
        )
        val crossRetEdges = listOf(
            EdgeMetadata(20, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 556.0, false),
            EdgeMetadata(21, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 860.0, false),
            EdgeMetadata(22, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 1020.0, false)
        )
        val crossOverlap = CorridorBuilder.computeOverlapPct(
            crossOutPts, crossOutEdges, crossRetPts, crossRetEdges, crossStart, crossTurn
        )
        assertTrue(
            crossOverlap < 15.0,
            "Perpendicular crossing at start of 860m 2-vertex edge should report small proportional overlap, got $crossOverlap%"
        )

        // 5. Disjoint opposite halves of the SAME split edge (V -> N2 outbound, N1 -> V return, both edgeId = 777)
        //    must report 0% overlap, NOT falsely 100%!
        val splitStart = LatLng(50.005, 22.000) // mid-edge V
        val splitTurn = LatLng(50.005, 22.012)  // east turnaround
        val splitOutPts = listOf(
            RoutePoint(50.005, 22.000, 200.0), // V
            RoutePoint(50.009, 22.000, 200.0), // N2 (445m north, edge 777)
            RoutePoint(50.009, 22.012, 200.0),
            RoutePoint(50.005, 22.012, 200.0)  // turnaround
        )
        val splitOutEdges = listOf(
            EdgeMetadata(777, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 445.0, false),
            EdgeMetadata(778, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 860.0, false),
            EdgeMetadata(779, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 445.0, false)
        )
        val splitRetPts = listOf(
            RoutePoint(50.005, 22.012, 200.0), // turnaround
            RoutePoint(50.001, 22.012, 200.0),
            RoutePoint(50.001, 22.000, 200.0), // N1
            RoutePoint(50.005, 22.000, 200.0)  // V (445m south->north, SAME edgeId 777!)
        )
        val splitRetEdges = listOf(
            EdgeMetadata(780, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 445.0, false),
            EdgeMetadata(781, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 860.0, false),
            EdgeMetadata(777, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 445.0, false)
        )
        val splitOverlap = CorridorBuilder.computeOverlapPct(
            splitOutPts, splitOutEdges, splitRetPts, splitRetEdges, splitStart, splitTurn
        )
        assertEquals(0.0, splitOverlap, 0.1, "Disjoint opposite halves of split edgeId 777 must report 0% overlap")
    }

    @Test
    fun `SegmentExtractor carries forward valid elevation over DEM NaN voids and guards round1`() {
        val pts = PointList(6, true)
        pts.add(50.000, 22.000, Double.NaN)
        pts.add(50.001, 22.000, 500.0)
        pts.add(50.002, 22.000, Double.NaN)
        pts.add(50.003, 22.000, 510.0)
        pts.add(50.004, 22.000, Double.POSITIVE_INFINITY)
        pts.add(50.005, 22.000, 515.0)

        val path = ResponsePath()
        path.points = pts

        val extracted = SegmentExtractor.extractPoints(path, elevationEnabled = true)
        assertEquals(listOf(500.0, 500.0, 500.0, 510.0, 510.0, 515.0), extracted.map { it.ele })

        val (gain, loss) = SegmentExtractor.computeElevationGainLoss(extracted)
        assertEquals(15, gain)
        assertEquals(0, loss)

        assertEquals(0.0, SegmentExtractor.round1(Double.NaN))
        assertEquals(0.0, SegmentExtractor.round1(Double.POSITIVE_INFINITY))
        assertEquals(0.0, SegmentExtractor.round1(Double.NEGATIVE_INFINITY))
        assertEquals(12.3, SegmentExtractor.round1(12.34))
    }

    @Test
    fun `GraphHopperEngine localizeRoutingErrors returns clean Polish messages without English leaks`() {
        val log = LoggerFactory.getLogger(CorridorAndLoopUnitTest::class.java)
        val ptMsg = GraphHopperEngine.localizeRoutingErrors(
            listOf(PointNotFoundException("Cannot find point 0: 49.85,23.45", 0)),
            log,
            "test"
        )
        assertFalse(ptMsg.contains("Cannot find point", ignoreCase = true))
        assertTrue(ptMsg.contains("drogi", ignoreCase = true))

        val connMsg = GraphHopperEngine.localizeRoutingErrors(
            listOf(ConnectionNotFoundException("Connection between locations not found", emptyMap())),
            log,
            "test"
        )
        assertFalse(connMsg.contains("Connection between", ignoreCase = true))
        assertTrue(connMsg.contains("połączenia", ignoreCase = true))
    }

    @Test
    fun `mergeLoopLegs preserves strict segment continuity for exact and slightly offset turnaround`() {
        val outPoints = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.005, 22.005, 210.0),
            RoutePoint(50.010, 22.000, 220.0)
        )
        val outEdges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 1.0, 650.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.COMPACTED_GRAVEL, false, "TRACK", 1.0, 650.0, false)
        )
        val outData = ExtractedRouteData(
            points = outPoints,
            edges = outEdges,
            segments = SegmentExtractor.groupContiguousSegments(outEdges),
            surfaceBreakdown = SurfaceBreakdown(50.0, 0.0, 50.0, 0.0, 0.0, 0.0, 0.0),
            totalDistanceM = 1300.0,
            elevationGainM = 20,
            elevationLossM = 0,
            busyRoadPct = 0.0,
            edgeIds = setOf(1, 2)
        )

        val retPoints = listOf(
            RoutePoint(50.010, 22.000, 220.0),
            RoutePoint(50.005, 21.995, 210.0),
            RoutePoint(50.000, 22.000, 200.0)
        )
        val retEdges = listOf(
            EdgeMetadata(3, 0, 1, SurfaceCategory.DIRT_FOREST, false, "PATH", -1.0, 650.0, false),
            EdgeMetadata(4, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", -1.0, 650.0, false)
        )
        val retData = ExtractedRouteData(
            points = retPoints,
            edges = retEdges,
            segments = SegmentExtractor.groupContiguousSegments(retEdges),
            surfaceBreakdown = SurfaceBreakdown(50.0, 0.0, 0.0, 0.0, 50.0, 0.0, 0.0),
            totalDistanceM = 1300.0,
            elevationGainM = 0,
            elevationLossM = 20,
            busyRoadPct = 0.0,
            edgeIds = setOf(3, 4)
        )

        val merged = SegmentExtractor.mergeLoopLegs(outData, retData, elevationEnabled = true)
        assertEquals(5, merged.points.size)
        assertEquals(2600.0, merged.totalDistanceM, 0.1)
        assertTrue(SpurTrimmer.isStrictlyContiguous(merged.points, merged.edges))
        assertEquals(0, merged.segments.first().fromIdx)
        assertEquals(merged.points.lastIndex, merged.segments.last().toIdx)
        for (i in 0 until merged.segments.lastIndex) {
            assertEquals(merged.segments[i].toIdx, merged.segments[i + 1].fromIdx)
        }
    }

    @Test
    fun `RouteScorer strongly prefers low-overlap loop over high-overlap loop`() {
        val req = RouteRequest(
            start = LatLng(50.0375, 22.0047),
            target = null,
            mode = RouteMode.LOOP,
            lengthKm = 20.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD
        )
        val breakdown = SurfaceBreakdown(95.0, 5.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val disjoint = CandidateMetrics(20.0, 0.0, true, 2.0, 0, 120, 120, breakdown, 0.0, setOf(1, 2), overlapPct = 2.0)
        val overlapping = CandidateMetrics(20.0, 0.0, true, 2.0, 0, 120, 120, breakdown, 0.0, setOf(3, 4), overlapPct = 35.0)

        assertTrue(RouteScorer.score(req, disjoint) > RouteScorer.score(req, overlapping) + 20.0)
    }
}
