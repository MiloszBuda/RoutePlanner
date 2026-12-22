package pl.routeplanner.routing

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import pl.routeplanner.api.*
import pl.routeplanner.config.AppConfig
import java.nio.file.Files
import kotlin.math.abs

/**
 * Phase 2 Integration tests for Non-Overlapping Loops (`mode=LOOP`) on real Podkarpackie OSM + SRTM 3D data.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PodkarpackieLoopIntegrationTest {

    private var engine: GraphHopperEngine? = null
    private var loopGenerator: LoopGenerator? = null

    private val rzeszowRynek = LatLng(50.0375, 22.0047)
    private val tyczyn = LatLng(49.9636, 22.0315)
    private val boguchwala = LatLng(49.9838, 21.9394)
    private val lancut = LatLng(50.0686, 22.2294)
    private val budyGlogowskie = LatLng(50.12805, 21.85614)
    private val bystrzycaRedziny = LatLng(50.032, 21.695)

    @BeforeAll
    fun setup() {
        val config = AppConfig.forRegion("podkarpackie")
        assumeTrue(
            Files.exists(config.osmPbfPath),
            "Skipping Podkarpackie loop integration test: ${config.osmPbfPath} does not exist"
        )
        val eng = GraphHopperEngine(config)
        eng.start()
        engine = eng
        loopGenerator = LoopGenerator(eng)
    }

    @AfterAll
    fun tearDown() {
        engine?.close()
    }

    @Test
    fun `VIA_TARGET loop Rzeszow to Tyczyn 25km ROAD and GRAVEL has low overlap and zero motorway`() {
        val gen = requireNotNull(loopGenerator)
        for (activity in listOf(ActivityType.ROAD, ActivityType.GRAVEL)) {
            val req = RouteRequest(
                start = rzeszowRynek,
                target = tyczyn,
                mode = RouteMode.LOOP,
                lengthKm = 25.0,
                tolerancePct = 10,
                activity = activity,
                avoidBusyRoads = true,
                seed = 42L
            )
            val resp = gen.generate(req)
            println(
                "VIA_TARGET Rzeszow->Tyczyn 25km $activity: ${resp.routes.size} routes in ${resp.computeTimeMs}ms, " +
                    "km=${resp.routes.map { it.distanceKm }}, overlap=${resp.routes.map { it.overlapPct }}%, " +
                    "backtrack=${resp.routes.map { it.backtrackPct }}%"
            )

            assertEquals(RouteMode.LOOP, resp.mode)
            assertEquals(EffectiveLoopMode.VIA_TARGET, resp.effectiveLoopMode)
            assertNotNull(resp.shortestDirectKm)
            assertTrue(resp.routes.isNotEmpty())
            assertTrue(resp.computeTimeMs < 5_000, "Took ${resp.computeTimeMs}ms")

            val best = resp.routes.first()
            assertTrue(best.withinTolerance, "$activity best=${best.distanceKm}km out of ±10% of 25km")
            assertTrue(best.overlapPct < 20.0, "$activity expected low overlap, got ${best.overlapPct}%")
            val tp = requireNotNull(best.turnaroundPoint)
            // VIA_TARGET must preserve explicit user destination (never snipped away!)
            assertTrue(
                GeoMath.haversineMeters(tp, tyczyn) < 250.0,
                "VIA_TARGET turnaroundPoint $tp drifted too far from explicit target $tyczyn"
            )
            for (r in resp.routes) {
                assertLoopInvariants(r)
            }
        }
    }

    @Test
    fun `VIA_TARGET loop Rzeszow to Boguchwala 28km handles Wislok bridges cleanly`() {
        val gen = requireNotNull(loopGenerator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = boguchwala,
            mode = RouteMode.LOOP,
            lengthKm = 28.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            avoidBusyRoads = true,
            seed = 77L
        )
        val resp = gen.generate(req)
        println(
            "VIA_TARGET Rzeszow->Boguchwala 28km ROAD (direct=${resp.shortestDirectKm}km): " +
                "${resp.routes.size} routes in ${resp.computeTimeMs}ms, " +
                "km=${resp.routes.map { it.distanceKm }}, overlap=${resp.routes.map { it.overlapPct }}%"
        )

        assertEquals(EffectiveLoopMode.VIA_TARGET, resp.effectiveLoopMode)
        assertTrue(resp.routes.isNotEmpty())
        val best = resp.routes.first()
        assertTrue(best.withinTolerance, "Expected within ±10% of 28km, got ${best.distanceKm}km")
        assertTrue(best.overlapPct < 20.0, "Expected low overlap across Wislok bridges, got ${best.overlapPct}%")
        for (r in resp.routes) {
            assertLoopInvariants(r)
        }
    }

    @Test
    fun `DIRECTION_ONLY loop Rzeszow towards Lancut 15km emits TARGET_USED_AS_DIRECTION and hits length`() {
        val gen = requireNotNull(loopGenerator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = lancut,
            mode = RouteMode.LOOP,
            lengthKm = 15.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            avoidBusyRoads = true,
            seed = 101L
        )
        val resp = gen.generate(req)
        println(
            "DIRECTION_ONLY Rzeszow->Lancut 15km: ${resp.routes.size} routes in ${resp.computeTimeMs}ms, " +
                "direct=${resp.shortestDirectKm}km, km=${resp.routes.map { it.distanceKm }}, overlap=${resp.routes.map { it.overlapPct }}%"
        )

        assertEquals(RouteMode.LOOP, resp.mode)
        assertEquals(EffectiveLoopMode.DIRECTION_ONLY, resp.effectiveLoopMode)
        assertNotNull(resp.shortestDirectKm)
        assertTrue(resp.routes.isNotEmpty())

        val best = resp.routes.first()
        assertTrue(best.withinTolerance, "Expected within ±10% of 15km, got ${best.distanceKm}km")
        assertTrue(best.overlapPct < 20.0, "Expected low overlap, got ${best.overlapPct}%")
        assertNotNull(best.turnaroundPoint)
        assertTrue(
            best.warnings.any { it.code == WarningCodes.TARGET_USED_AS_DIRECTION },
            "Expected TARGET_USED_AS_DIRECTION warning, got ${best.warnings}"
        )
        for (r in resp.routes) {
            assertLoopInvariants(r)
        }
    }

    @Test
    fun `FREE_LOOP 20km ROAD from Rzeszow generates 3 diverse low-overlap loops`() {
        val gen = requireNotNull(loopGenerator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = null,
            mode = RouteMode.LOOP,
            lengthKm = 20.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            avoidBusyRoads = true,
            seed = 2026L
        )
        val resp = gen.generate(req)
        println(
            "FREE_LOOP Rzeszow 20km ROAD: ${resp.routes.size} routes in ${resp.computeTimeMs}ms, " +
                "km=${resp.routes.map { it.distanceKm }}, overlap=${resp.routes.map { it.overlapPct }}%"
        )

        assertEquals(RouteMode.LOOP, resp.mode)
        assertEquals(EffectiveLoopMode.FREE_LOOP, resp.effectiveLoopMode)
        assertNull(resp.shortestDirectKm)
        assertEquals(3, resp.routes.size, "Expected 3 diverse FREE_LOOP variants")
        assertTrue(resp.seed in 1L..9_007_199_254_740_991L)

        val best = resp.routes.first()
        assertTrue(best.withinTolerance, "Expected within ±10% of 20km, got ${best.distanceKm}km")
        assertTrue(best.overlapPct < 15.0, "Expected low overlap on FREE_LOOP, got ${best.overlapPct}%")
        for (r in resp.routes) {
            assertLoopInvariants(r)
        }
    }

    @Test
    fun `FREE_LOOP short 4km RUN with 5 percent tolerance uses adaptive exemption radius`() {
        val gen = requireNotNull(loopGenerator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = null,
            mode = RouteMode.LOOP,
            lengthKm = 4.0,
            tolerancePct = 5,
            activity = ActivityType.RUN,
            avoidBusyRoads = true,
            seed = 55L
        )
        val resp = gen.generate(req)
        println(
            "FREE_LOOP Rzeszow 4km RUN ±5%: ${resp.routes.size} routes in ${resp.computeTimeMs}ms, " +
                "km=${resp.routes.map { it.distanceKm }}, overlap=${resp.routes.map { it.overlapPct }}%"
        )

        assertEquals(EffectiveLoopMode.FREE_LOOP, resp.effectiveLoopMode)
        assertTrue(resp.routes.isNotEmpty())
        val best = resp.routes.first()
        assertTrue(best.withinTolerance, "Expected within ±5% of 4km, got ${best.distanceKm}km")
        assertTrue(best.overlapPct < 25.0, "Short run loop should not be out-and-back, overlap=${best.overlapPct}%")
        for (r in resp.routes) {
            assertLoopInvariants(r)
        }
    }

    @Test
    fun `LOOP with start equal to target or under 80m falls back cleanly to FREE_LOOP`() {
        val gen = requireNotNull(loopGenerator)
        val nearby = LatLng(rzeszowRynek.lat + 0.0002, rzeszowRynek.lng) // ~22m away
        for (targetPt in listOf(rzeszowRynek, nearby)) {
            val resp = gen.generate(
                RouteRequest(
                    start = rzeszowRynek,
                    target = targetPt,
                    mode = RouteMode.LOOP,
                    lengthKm = 12.0,
                    tolerancePct = 10,
                    activity = ActivityType.ROAD,
                    seed = 42L
                )
            )
            assertEquals(EffectiveLoopMode.FREE_LOOP, resp.effectiveLoopMode)
            assertNull(resp.shortestDirectKm)
            assertTrue(resp.routes.isNotEmpty())
            for (r in resp.routes) {
                assertLoopInvariants(r)
            }
        }
    }

    @Test
    fun `forest FREE_LOOP near Budy Glogowskie WALK 9km has zero route gaps and strict continuity`() {
        val gen = requireNotNull(loopGenerator)
        val req = RouteRequest(
            start = budyGlogowskie,
            target = null,
            mode = RouteMode.LOOP,
            lengthKm = 9.0,
            tolerancePct = 10,
            activity = ActivityType.WALK,
            avoidBusyRoads = true,
            seed = 42L
        )
        val resp = gen.generate(req)
        println(
            "FREE_LOOP Budy Glogowskie 9km WALK: ${resp.routes.size} routes in ${resp.computeTimeMs}ms, " +
                "km=${resp.routes.map { it.distanceKm }}, overlap=${resp.routes.map { it.overlapPct }}%"
        )

        assertTrue(resp.routes.isNotEmpty())
        for (r in resp.routes) {
            assertLoopInvariants(r)
        }
    }

    @Test
    fun `FLAT vs HILLY loop near Rzeszow Pogorze produces higher elevation gain for HILLY`() {
        val eng = requireNotNull(engine)
        val gen = requireNotNull(loopGenerator)
        assumeTrue(eng.elevationEnabled, "Skipping elevation test because DEM is disabled")

        val base = RouteRequest(
            start = rzeszowRynek,
            target = tyczyn,
            mode = RouteMode.LOOP,
            lengthKm = 24.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            avoidBusyRoads = true,
            seed = 88L
        )
        val flatResp = gen.generate(base.copy(elevationPreference = ElevationPreference.FLAT))
        val hillyResp = gen.generate(base.copy(elevationPreference = ElevationPreference.HILLY))

        assertTrue(flatResp.routes.isNotEmpty() && hillyResp.routes.isNotEmpty())
        val flatGain = flatResp.routes.first().elevationGainM
        val hillyGain = hillyResp.routes.first().elevationGainM
        println("Loop Elevation Rzeszow->Tyczyn 24km: FLAT gain=${flatGain}m, HILLY gain=${hillyGain}m")
        assertTrue(hillyGain >= flatGain, "Expected HILLY gain ($hillyGain m) >= FLAT gain ($flatGain m)")
    }

    @Test
    fun `STRICT surface mode on loop never silently violates avoided surfaces`() {
        val gen = requireNotNull(loopGenerator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = null,
            mode = RouteMode.LOOP,
            lengthKm = 18.0,
            tolerancePct = 10,
            activity = ActivityType.MTB,
            surfaces = SurfacePreferences(
                asphalt = SurfacePreference.AVOID,
                paving = SurfacePreference.AVOID,
                compactedGravel = SurfacePreference.ALLOW,
                looseGravel = SurfacePreference.ALLOW,
                dirtForest = SurfacePreference.PREFER
            ),
            surfaceMode = SurfaceMode.STRICT,
            seed = 42L
        )
        val resp = gen.generate(req)
        assertTrue(resp.routes.isNotEmpty())
        for (r in resp.routes) {
            assertLoopInvariants(r)
            val unwanted = RouteScorer.unwantedSurfacePct(req, r.surfaceBreakdown)
            if (unwanted > RouteScorer.STRICT_MAX_UNWANTED_SURFACE_PCT) {
                assertFalse(r.withinTolerance, "STRICT loop violation must set withinTolerance=false")
                assertTrue(r.warnings.any { it.code == WarningCodes.OUT_OF_TOLERANCE })
            }
        }
    }

    @Test
    fun `Bystrzyca Redziny FREE_LOOP and DIRECTION_ONLY peel turnaround tails cleanly`() {
        val gen = requireNotNull(loopGenerator)

        val freeReq = RouteRequest(
            start = bystrzycaRedziny,
            target = null,
            mode = RouteMode.LOOP,
            lengthKm = 16.0,
            tolerancePct = 10,
            activity = ActivityType.GRAVEL,
            avoidBusyRoads = true,
            seed = 42L
        )
        for (seed in listOf(42L, 202L)) {
            val freeResp = gen.generate(freeReq.copy(seed = seed))
            println(
                "FREE_LOOP Bystrzyca/Redziny 16km GRAVEL seed=$seed: ${freeResp.routes.size} routes in ${freeResp.computeTimeMs}ms, " +
                    "km=${freeResp.routes.map { it.distanceKm }}, overlap=${freeResp.routes.map { it.overlapPct }}%"
            )
            assertTrue(freeResp.routes.isNotEmpty())
            for (r in freeResp.routes) {
                assertLoopInvariants(r)
                assertNoTurnaroundTailAtSeam(r)
            }
        }

        // Regression for Budy Glogowskie WALK 9km seed=606 (<5m tip stub)
        val budyResp = gen.generate(
            RouteRequest(
                start = budyGlogowskie,
                target = null,
                mode = RouteMode.LOOP,
                lengthKm = 9.0,
                tolerancePct = 10,
                activity = ActivityType.WALK,
                avoidBusyRoads = true,
                seed = 606L
            )
        )
        println(
            "FREE_LOOP Budy Glogowskie 9km WALK seed=606: ${budyResp.routes.size} routes in ${budyResp.computeTimeMs}ms, " +
                "km=${budyResp.routes.map { it.distanceKm }}, overlap=${budyResp.routes.map { it.overlapPct }}%"
        )
        assertTrue(budyResp.routes.isNotEmpty())
        for (r in budyResp.routes) {
            assertLoopInvariants(r)
            assertNoTurnaroundTailAtSeam(r)
        }

        val dirReq = RouteRequest(
            start = bystrzycaRedziny,
            target = rzeszowRynek,
            mode = RouteMode.LOOP,
            lengthKm = 14.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            avoidBusyRoads = true,
            seed = 99L
        )
        val dirResp = gen.generate(dirReq)
        println(
            "DIRECTION_ONLY Bystrzyca/Redziny->Rzeszow 14km ROAD: ${dirResp.routes.size} routes in ${dirResp.computeTimeMs}ms, " +
                "km=${dirResp.routes.map { it.distanceKm }}, overlap=${dirResp.routes.map { it.overlapPct }}%"
        )
        assertEquals(EffectiveLoopMode.DIRECTION_ONLY, dirResp.effectiveLoopMode)
        assertTrue(dirResp.routes.isNotEmpty())
        for (r in dirResp.routes) {
            assertLoopInvariants(r)
            assertNoTurnaroundTailAtSeam(r)
        }
    }

    /**
     * Checks that a synthetic loop (`FREE_LOOP` / `DIRECTION_ONLY`) does not exhibit a dead-end
     * out-and-back U-turn tail right around `turnaroundPoint`: walking 120 m backwards and 120 m
     * forwards from the turnaround vertex must diverge rather than retracing the same road.
     */
    private fun assertNoTurnaroundTailAtSeam(route: RouteVariant) {
        val tp = requireNotNull(route.turnaroundPoint)
        val coords = route.geometry.coordinates
        // Locate vertex closest to turnaroundPoint (excluding first/last 10% near Start)
        val startIdx = (coords.size / 10).coerceAtLeast(1)
        val endIdx = (coords.size * 9 / 10).coerceAtMost(coords.lastIndex - 1)
        var bestIdx = startIdx
        var bestDist = Double.MAX_VALUE
        for (i in startIdx..endIdx) {
            val d = GeoMath.haversineMeters(coords[i][1], coords[i][0], tp.lat, tp.lng)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        assertTrue(bestDist < 15.0, "Turnaround point $tp should lie directly on route polyline (dist=${bestDist}m)")

        val before120 = walkAlongCoords(coords, bestIdx, -1, 120.0)
        val after120 = walkAlongCoords(coords, bestIdx, +1, 120.0)
        val separationM = GeoMath.haversineMeters(before120.lat, before120.lng, after120.lat, after120.lng)
        assertTrue(
            separationM > 25.0,
            "Route ${route.id} still has an out-and-back tail at turnaround $tp: 120m before & after are only ${"%.1f".format(separationM)}m apart!"
        )
    }

    private fun walkAlongCoords(coords: List<List<Double>>, fromIdx: Int, step: Int, targetM: Double): LatLng {
        var acc = 0.0
        var idx = fromIdx
        while (idx + step in coords.indices && acc < targetM) {
            val next = idx + step
            acc += GeoMath.haversineMeters(coords[idx][1], coords[idx][0], coords[next][1], coords[next][0])
            idx = next
        }
        return LatLng(coords[idx][1], coords[idx][0])
    }

    private fun assertLoopInvariants(route: RouteVariant) {
        val coords = route.geometry.coordinates
        val segs = route.segments
        assertTrue(coords.size >= 4, "Loop ${route.id} must have >= 4 coordinates")
        assertTrue(segs.isNotEmpty(), "Loop ${route.id} must have non-empty segments")
        assertNotNull(route.turnaroundPoint, "Loop ${route.id} must expose turnaroundPoint")

        // Closed loop check: start and finish should meet cleanly within ~50m
        val first = coords.first()
        val last = coords.last()
        val closureM = GeoMath.haversineMeters(first[1], first[0], last[1], last[0])
        assertTrue(closureM < 50.0, "Loop ${route.id} start/finish not closed: gap=${"%.1f".format(closureM)}m")

        // Strict segment partition check (zero gaps!)
        assertEquals(0, segs.first().fromIdx, "Loop ${route.id} first seg must start at 0")
        assertEquals(coords.lastIndex, segs.last().toIdx, "Loop ${route.id} last seg must end at lastIndex")
        for (i in 0 until segs.lastIndex) {
            assertEquals(
                segs[i].toIdx,
                segs[i + 1].fromIdx,
                "Loop ${route.id} segment gap between $i and ${i + 1}"
            )
        }

        // No coordinate teleportation jump
        for (i in 0 until coords.lastIndex) {
            val p1 = coords[i]
            val p2 = coords[i + 1]
            val stepM = GeoMath.haversineMeters(p1[1], p1[0], p2[1], p2[0])
            assertTrue(stepM < 750.0, "Loop ${route.id} jump ${"%.1f".format(stepM)}m at idx $i")
        }

        // Zero motorway / trunk anywhere
        val forbidden = segs.filter { it.roadClass == "MOTORWAY" || it.roadClass == "TRUNK" }
        assertTrue(forbidden.isEmpty(), "Loop ${route.id} used forbidden roads: $forbidden")

        // HIGH_OVERLAP warning consistency
        if (route.overlapPct > CorridorBuilder.HIGH_OVERLAP_WARNING_PCT) {
            assertTrue(
                route.warnings.any { it.code == WarningCodes.HIGH_OVERLAP },
                "Loop ${route.id} with overlap=${route.overlapPct}% must emit HIGH_OVERLAP"
            )
        }
    }
}
