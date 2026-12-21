package pl.routeplanner.routing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.api.*

class RouteScorerTest {

    private val baseRequest = RouteRequest(
        start = LatLng(50.0375, 22.0047),
        target = LatLng(50.0686, 22.2294),
        mode = RouteMode.ONE_WAY,
        lengthKm = 28.0,
        tolerancePct = 10,
        activity = ActivityType.ROAD,
        surfaces = SurfacePreferences(
            asphalt = SurfacePreference.PREFER,
            paving = SurfacePreference.ALLOW,
            compactedGravel = SurfacePreference.AVOID,
            looseGravel = SurfacePreference.AVOID,
            dirtForest = SurfacePreference.AVOID
        ),
        surfaceMode = SurfaceMode.STRICT,
        avoidBusyRoads = true,
        elevationPreference = ElevationPreference.ANY
    )

    @Test
    fun `strict surface filter rejects routes with more than 5 percent avoided surface`() {
        val clean = SurfaceBreakdown(95.0, 2.0, 2.0, 0.0, 1.0, 0.0, 5.0)
        val dirty = SurfaceBreakdown(80.0, 2.0, 12.0, 3.0, 3.0, 0.0, 5.0)

        assertTrue(RouteScorer.satisfiesStrictSurface(baseRequest, clean))
        assertFalse(RouteScorer.satisfiesStrictSurface(baseRequest, dirty))
    }

    @Test
    fun `elevation preference scores flat vs hilly appropriately`() {
        val flatReq = baseRequest.copy(surfaceMode = SurfaceMode.PREFER, elevationPreference = ElevationPreference.FLAT)
        val hillyReq = baseRequest.copy(surfaceMode = SurfaceMode.PREFER, elevationPreference = ElevationPreference.HILLY)
        val breakdown = SurfaceBreakdown(95.0, 5.0, 0.0, 0.0, 0.0, 0.0, 0.0)

        val flatRoute = CandidateMetrics(28.0, 0.0, true, 1.0, 0, 80, 80, breakdown, 0.0, setOf(1, 2, 3))
        val hillyRoute = CandidateMetrics(28.0, 0.0, true, 1.0, 0, 520, 500, breakdown, 0.0, setOf(4, 5, 6))

        assertTrue(RouteScorer.score(flatReq, flatRoute) > RouteScorer.score(flatReq, hillyRoute))
        assertTrue(RouteScorer.score(hillyReq, hillyRoute) > RouteScorer.score(hillyReq, flatRoute))
    }

    @Test
    fun `selectDiverseTopK rejects candidates with over 65 percent edge overlap`() {
        data class Dummy(val id: String, val score: Double, val withinTol: Boolean, val strictOk: Boolean, val edges: Set<Int>)

        val candidates = listOf(
            Dummy("A", 95.0, true, true, (1..100).toSet()),
            Dummy("A-clone", 94.0, true, true, (1..80).toSet() + (201..220).toSet()), // 80% overlap -> rejected
            Dummy("B", 90.0, true, true, (1..20).toSet() + (301..380).toSet()),       // 20% overlap -> accepted
            Dummy("C", 85.0, true, true, (1..10).toSet() + (401..490).toSet()),       // 10% overlap -> accepted
            Dummy("D", 80.0, true, true, (501..600).toSet())
        )

        val top3 = RouteScorer.selectDiverseTopK(
            candidates = candidates,
            maxCount = 3,
            scoreOf = { it.score },
            withinToleranceOf = { it.withinTol },
            strictValidOf = { it.strictOk },
            edgeIdsOf = { it.edges }
        )

        assertEquals(listOf("A", "B", "C"), top3.map { it.id })
    }

    @Test
    fun `clean loop with 6 percent length error outscores overlapping or turnaround-U-turn loop with 1 percent error`() {
        val loopReq = baseRequest.copy(
            target = null,
            mode = RouteMode.LOOP,
            lengthKm = 20.0,
            tolerancePct = 10,
            surfaceMode = SurfaceMode.PREFER
        )
        val breakdown = SurfaceBreakdown(95.0, 5.0, 0.0, 0.0, 0.0, 0.0, 0.0)

        val cleanSlightlyOff = CandidateMetrics(
            distanceKm = 21.2,
            distanceErrorPct = 6.0,
            withinTolerance = true,
            backtrackPct = 2.0,
            sharpTurnCount = 0,
            elevationGainM = 120,
            elevationLossM = 120,
            surfaceBreakdown = breakdown,
            busyRoadPct = 0.0,
            edgeIds = setOf(1, 2, 3),
            overlapPct = 1.0,
            hasTurnaroundUturn = false
        )
        val exactWithTailUturn = CandidateMetrics(
            distanceKm = 20.2,
            distanceErrorPct = 1.0,
            withinTolerance = true,
            backtrackPct = 2.0,
            sharpTurnCount = 0,
            elevationGainM = 120,
            elevationLossM = 120,
            surfaceBreakdown = breakdown,
            busyRoadPct = 0.0,
            edgeIds = setOf(4, 5, 6),
            overlapPct = 1.0,
            hasTurnaroundUturn = true
        )
        val exactWithOverlap = CandidateMetrics(
            distanceKm = 20.2,
            distanceErrorPct = 1.0,
            withinTolerance = true,
            backtrackPct = 2.0,
            sharpTurnCount = 0,
            elevationGainM = 120,
            elevationLossM = 120,
            surfaceBreakdown = breakdown,
            busyRoadPct = 0.0,
            edgeIds = setOf(7, 8, 9),
            overlapPct = 12.0,
            hasTurnaroundUturn = false
        )

        assertTrue(RouteScorer.score(loopReq, cleanSlightlyOff) > RouteScorer.score(loopReq, exactWithTailUturn))
        assertTrue(RouteScorer.score(loopReq, cleanSlightlyOff) > RouteScorer.score(loopReq, exactWithOverlap))
    }
}
