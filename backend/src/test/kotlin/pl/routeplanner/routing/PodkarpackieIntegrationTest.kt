package pl.routeplanner.routing

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import pl.routeplanner.api.*
import pl.routeplanner.config.AppConfig
import pl.routeplanner.createApp
import pl.routeplanner.createObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.math.abs

/**
 * Integration test suite running against the real Podkarpackie OSM PBF graph.
 * Verifies real route generation quality, no A4/S19 usage, length accuracy,
 * low backtracking, elevation preference behavior, and latency.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PodkarpackieIntegrationTest {

    private var engine: GraphHopperEngine? = null
    private var generator: OneWayGenerator? = null

    private val rzeszowRynek = LatLng(50.0375, 22.0047)
    private val lancut = LatLng(50.0686, 22.2294)
    private val tyczyn = LatLng(49.9636, 22.0315)
    private val glogowMlp = LatLng(50.1536, 21.9642)
    private val rzeszowBulwary = LatLng(50.0252, 22.0029)

    @BeforeAll
    fun setup() {
        val config = AppConfig.forRegion("podkarpackie")
        assumeTrue(
            Files.exists(config.osmPbfPath),
            "Skipping Podkarpackie integration test: ${config.osmPbfPath} does not exist"
        )
        val eng = GraphHopperEngine(config)
        eng.start()
        engine = eng
        generator = OneWayGenerator(eng)
    }

    @AfterAll
    fun tearDown() {
        engine?.close()
    }

    @Test
    fun `Rzeszow to Lancut 28km ROAD produces up to 3 diverse routes without motorway or trunk`() {
        val gen = requireNotNull(generator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = lancut,
            mode = RouteMode.ONE_WAY,
            lengthKm = 28.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            surfaceMode = SurfaceMode.PREFER,
            avoidBusyRoads = true,
            elevationPreference = ElevationPreference.ANY,
            seed = 42L
        )

        val resp = gen.generate(req)
        assertEquals(42L, resp.seed)
        assertEquals(RouteMode.ONE_WAY, resp.mode)
        assertNull(resp.effectiveLoopMode)
        val directKm = requireNotNull(resp.shortestDirectKm)
        assertTrue(directKm in 14.0..23.0, "Unexpected shortest direct km: $directKm")
        assertTrue(resp.routes.isNotEmpty(), "Expected at least 1 route")
        assertTrue(resp.computeTimeMs < 10_000, "Route generation took too long: ${resp.computeTimeMs}ms")

        val best = resp.routes.first()
        assertTrue(best.withinTolerance, "Best route (${best.distanceKm} km) should be within ±10% of 28 km")
        assertTrue(abs(best.distanceErrorPct) <= 10.0)
        assertTrue(best.backtrackPct < 15.0, "Expected low backtracking, got ${best.backtrackPct}%")
        assertTrue(best.geometry.coordinates.size > 50)
        assertTrue(best.segments.isNotEmpty())

        // Verify NO motorway or trunk anywhere on any returned route (no A4/S19!)
        for (route in resp.routes) {
            assertRouteContinuity(route)
            val forbidden = route.segments.filter { it.roadClass == "MOTORWAY" || it.roadClass == "TRUNK" }
            assertTrue(forbidden.isEmpty(), "Route ${route.id} used MOTORWAY/TRUNK: $forbidden")
            // GeoJSON coordinates must be [lng, lat, ele]
            val firstCoord = route.geometry.coordinates.first()
            assertEquals(3, firstCoord.size)
            assertTrue(firstCoord[0] in 21.0..23.5, "First coord element must be lng, got ${firstCoord[0]}")
            assertTrue(firstCoord[1] in 49.0..51.0, "Second coord element must be lat, got ${firstCoord[1]}")
        }
    }

    @Test
    fun `Budy Glogowskie WALK 9km has strictly contiguous segments and zero route gaps across seeds`() {
        val gen = requireNotNull(generator)
        val start = LatLng(50.12805, 21.85614)
        val target = LatLng(50.13580, 21.85213)

        for (seed in listOf(1L, 42L, 123L, 999L, 2026L)) {
            val req = RouteRequest(
                start = start,
                target = target,
                mode = RouteMode.ONE_WAY,
                lengthKm = 9.0,
                tolerancePct = 10,
                activity = ActivityType.WALK,
                surfaceMode = SurfaceMode.PREFER,
                avoidBusyRoads = true,
                seed = seed
            )
            val resp = gen.generate(req)
            assertTrue(resp.routes.isNotEmpty(), "Expected routes for seed=$seed")
            for (route in resp.routes) {
                assertRouteContinuity(route)
            }
        }
    }

    private fun assertRouteContinuity(route: RouteVariant) {
        val coords = route.geometry.coordinates
        val segs = route.segments
        assertTrue(coords.size >= 2, "Route ${route.id} must have >= 2 coordinates")
        assertTrue(segs.isNotEmpty(), "Route ${route.id} must have non-empty segments")
        assertEquals(0, segs.first().fromIdx, "Route ${route.id} first segment must start at index 0")
        assertEquals(
            coords.lastIndex,
            segs.last().toIdx,
            "Route ${route.id} last segment must end at coords.lastIndex (${coords.lastIndex})"
        )
        for (i in 0 until segs.lastIndex) {
            assertEquals(
                segs[i].toIdx,
                segs[i + 1].fromIdx,
                "Route ${route.id} segment gap between seg $i (toIdx=${segs[i].toIdx}) and seg ${i + 1} (fromIdx=${segs[i + 1].fromIdx})"
            )
        }
        // Also ensure no huge teleportation jump between adjacent coordinates (> 750m is impossible on Polish roads/forests)
        for (i in 0 until coords.lastIndex) {
            val p1 = coords[i]
            val p2 = coords[i + 1]
            val stepM = GeoMath.haversineMeters(p1[1], p1[0], p2[1], p2[0])
            assertTrue(
                stepM < 750.0,
                "Route ${route.id} has suspicious ${"%.1f".format(stepM)}m coordinate jump at idx $i->${i + 1}"
            )
        }
    }

    @Test
    fun `Rzeszow to Lancut 10km and boundary 20_2km trigger SHORTEST_ROUTE_LONGER_THAN_REQUESTED warning`() {
        val gen = requireNotNull(generator)
        for (lenKm in listOf(10.0, 20.2)) {
            val req = RouteRequest(
                start = rzeszowRynek,
                target = lancut,
                mode = RouteMode.ONE_WAY,
                lengthKm = lenKm,
                tolerancePct = 10,
                activity = ActivityType.ROAD,
                seed = 7L
            )

            val resp = gen.generate(req)
            assertEquals(1, resp.routes.size, "Expected short-circuit single route for lengthKm=$lenKm")
            val route = resp.routes.first()
            assertTrue(
                route.warnings.any { it.code == WarningCodes.SHORTEST_ROUTE_LONGER_THAN_REQUESTED },
                "Expected SHORTEST_ROUTE_LONGER_THAN_REQUESTED for lengthKm=$lenKm (direct=${resp.shortestDirectKm}), got ${route.warnings}"
            )
        }
    }

    @Test
    fun `Rzeszow to Tyczyn 18km GRAVEL respects length tolerance and low backtracking`() {
        val gen = requireNotNull(generator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = tyczyn,
            mode = RouteMode.ONE_WAY,
            lengthKm = 18.0,
            tolerancePct = 10,
            activity = ActivityType.GRAVEL,
            avoidBusyRoads = true,
            seed = 101L
        )

        val resp = gen.generate(req)
        assertTrue(resp.routes.isNotEmpty())
        val best = resp.routes.first()
        assertTrue(best.withinTolerance, "Best route was ${best.distanceKm} km (target 18km ±10%)")
        assertTrue(best.backtrackPct < 15.0, "Expected low backtracking, got ${best.backtrackPct}%")
        assertTrue(best.segments.none { it.roadClass == "MOTORWAY" || it.roadClass == "TRUNK" })
    }

    @Test
    fun `Rzeszow to Glogow Malopolski 24km ROAD deterministic seed returns identical distance`() {
        val gen = requireNotNull(generator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = glogowMlp,
            mode = RouteMode.ONE_WAY,
            lengthKm = 24.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            seed = 999L
        )

        val r1 = gen.generate(req)
        val r2 = gen.generate(req)
        assertEquals(r1.routes.size, r2.routes.size)
        assertEquals(r1.routes.first().distanceKm, r2.routes.first().distanceKm, 0.01)
    }

    @Test
    fun `short 6km RUN in Rzeszow with 5 percent tolerance succeeds`() {
        val gen = requireNotNull(generator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = rzeszowBulwary,
            mode = RouteMode.ONE_WAY,
            lengthKm = 6.0,
            tolerancePct = 5,
            activity = ActivityType.RUN,
            seed = 123L
        )

        val resp = gen.generate(req)
        assertTrue(resp.routes.isNotEmpty())
        val best = resp.routes.first()
        assertTrue(best.withinTolerance, "Expected within ±5% of 6km, got ${best.distanceKm} km")
    }

    @Test
    fun `STRICT surface mode does not silently violate avoided surfaces`() {
        val gen = requireNotNull(generator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = lancut,
            mode = RouteMode.ONE_WAY,
            lengthKm = 25.0,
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
            seed = 55L
        )

        val resp = gen.generate(req)
        assertTrue(resp.routes.isNotEmpty())
        val best = resp.routes.first()
        val unwanted = RouteScorer.unwantedSurfacePct(req, best.surfaceBreakdown)
        assertTrue(
            unwanted <= RouteScorer.STRICT_MAX_UNWANTED_SURFACE_PCT,
            "STRICT mode violated: unwanted surface was $unwanted% (breakdown=${best.surfaceBreakdown})"
        )
    }

    @Test
    fun `impossible STRICT surface constraint is never silently violated and emits OUT_OF_TOLERANCE`() {
        val gen = requireNotNull(generator)
        val req = RouteRequest(
            start = rzeszowRynek,
            target = lancut,
            mode = RouteMode.ONE_WAY,
            lengthKm = 26.0,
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
            avoidBusyRoads = true,
            seed = 42L
        )

        val resp = gen.generate(req)
        assertTrue(resp.routes.isNotEmpty())
        for (route in resp.routes) {
            val unwanted = RouteScorer.unwantedSurfacePct(req, route.surfaceBreakdown)
            if (unwanted > RouteScorer.STRICT_MAX_UNWANTED_SURFACE_PCT) {
                assertFalse(
                    route.withinTolerance,
                    "Route with $unwanted% avoided surface in STRICT mode must have withinTolerance=false"
                )
                assertTrue(
                    route.warnings.any { it.code == WarningCodes.OUT_OF_TOLERANCE },
                    "Route violating STRICT surface constraint must emit OUT_OF_TOLERANCE warning, got ${route.warnings}"
                )
            }
        }
    }

    @Test
    fun `auto-generated seed is JS-safe integer and deterministic across re-runs`() {
        val gen = requireNotNull(generator)
        val jsMaxSafeInteger = 9_007_199_254_740_991L
        val req = RouteRequest(
            start = rzeszowRynek,
            target = lancut,
            mode = RouteMode.ONE_WAY,
            lengthKm = 28.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            seed = null
        )

        val first = gen.generate(req)
        assertTrue(
            first.seed in 1L..jsMaxSafeInteger,
            "Auto-generated seed ${first.seed} must fit within JS Number.MAX_SAFE_INTEGER"
        )

        val replay = gen.generate(req.copy(seed = first.seed))
        assertEquals(first.seed, replay.seed)
        assertEquals(first.routes.map { it.distanceKm }, replay.routes.map { it.distanceKm })
    }

    @Test
    fun `FLAT vs HILLY elevation preference produces sensible elevation metrics on Rzeszow to Tyczyn`() {
        val eng = requireNotNull(engine)
        val gen = requireNotNull(generator)
        assumeTrue(eng.elevationEnabled, "Skipping elevation comparison because DEM elevation is disabled")

        val base = RouteRequest(
            start = rzeszowRynek,
            target = tyczyn,
            mode = RouteMode.ONE_WAY,
            lengthKm = 20.0,
            tolerancePct = 10,
            activity = ActivityType.ROAD,
            avoidBusyRoads = true,
            seed = 77L
        )
        val flatResp = gen.generate(base.copy(elevationPreference = ElevationPreference.FLAT))
        val hillyResp = gen.generate(base.copy(elevationPreference = ElevationPreference.HILLY))

        assertTrue(flatResp.routes.isNotEmpty() && hillyResp.routes.isNotEmpty())
        val flatGain = flatResp.routes.first().elevationGainM
        val hillyGain = hillyResp.routes.first().elevationGainM
        println("Elevation test Rzeszow->Tyczyn 20km: FLAT gain=${flatGain}m, HILLY gain=${hillyGain}m")
        assertTrue(hillyGain > 0, "Expected non-zero elevation gain with SRTM enabled")
        assertTrue(
            hillyGain >= flatGain,
            "Expected HILLY gain ($hillyGain m) >= FLAT gain ($flatGain m)"
        )
    }

    @Test
    fun `HTTP endpoints health, ONE_WAY, MISSING_TARGET, and FREE_LOOP work end to end`() {
        val eng = requireNotNull(engine)
        val mapper = createObjectMapper()
        val app = createApp(eng, mapper)
        app.start(0)
        try {
            val port = app.port()
            val client = HttpClient.newHttpClient()

            // 1. GET /api/health
            val healthResp = client.send(
                HttpRequest.newBuilder().uri(URI.create("http://localhost:$port/api/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, healthResp.statusCode())
            val health = mapper.readValue(healthResp.body(), HealthResponse::class.java)
            assertEquals("ok", health.status)
            assertEquals(listOf("bike", "mtb", "foot"), health.profiles)
            assertTrue(health.bbox.minLat < 50.0 && health.bbox.maxLat > 50.0)

            // 2. POST /api/routes with mode=ONE_WAY and target=null -> 400 MISSING_TARGET
            val missingTargetBody = """
                {
                  "start": {"lat": 50.0375, "lng": 22.0047},
                  "target": null,
                  "mode": "ONE_WAY",
                  "lengthKm": 25.0,
                  "tolerancePct": 10,
                  "activity": "GRAVEL"
                }
            """.trimIndent()
            val missingTargetResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/routes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(missingTargetBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(400, missingTargetResp.statusCode())
            val missingErr = mapper.readValue(missingTargetResp.body(), ErrorResponse::class.java)
            assertEquals("MISSING_TARGET", missingErr.error)

            // 2b. POST /api/routes with ONE_WAY start == target -> 400 START_EQUALS_TARGET
            val samePointBody = """
                {
                  "start": {"lat": 50.0375, "lng": 22.0047},
                  "target": {"lat": 50.0375, "lng": 22.0047},
                  "mode": "ONE_WAY",
                  "lengthKm": 10.0,
                  "tolerancePct": 10,
                  "activity": "ROAD"
                }
            """.trimIndent()
            val samePointResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/routes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(samePointBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(400, samePointResp.statusCode())
            assertEquals("START_EQUALS_TARGET", mapper.readValue(samePointResp.body(), ErrorResponse::class.java).error)

            // 2c. POST /api/routes with all 5 surfaces AVOID -> 400 ALL_SURFACES_AVOIDED
            val allAvoidBody = """
                {
                  "start": {"lat": 50.0375, "lng": 22.0047},
                  "target": {"lat": 50.0686, "lng": 22.2294},
                  "mode": "ONE_WAY",
                  "lengthKm": 25.0,
                  "tolerancePct": 10,
                  "activity": "ROAD",
                  "surfaces": {
                    "asphalt": "AVOID",
                    "paving": "AVOID",
                    "compactedGravel": "AVOID",
                    "looseGravel": "AVOID",
                    "dirtForest": "AVOID"
                  }
                }
            """.trimIndent()
            val allAvoidResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/routes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(allAvoidBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(400, allAvoidResp.statusCode())
            assertEquals("ALL_SURFACES_AVOIDED", mapper.readValue(allAvoidResp.body(), ErrorResponse::class.java).error)

            // 2d. Malformed JSON -> 400 INVALID_REQUEST without leaking internal Jackson class names
            val badJsonResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/routes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{bad json"))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(400, badJsonResp.statusCode())
            val badJsonErr = mapper.readValue(badJsonResp.body(), ErrorResponse::class.java)
            assertEquals("INVALID_REQUEST", badJsonErr.error)
            assertFalse(badJsonErr.message.contains("jackson", ignoreCase = true))
            assertFalse(badJsonErr.message.contains("JsonParseException"))

            // 2e. Overlong geocode query (>200 chars) -> 400 QUERY_TOO_LONG
            val longQueryResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/geocode?q=${"a".repeat(205)}"))
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(400, longQueryResp.statusCode())
            assertEquals("QUERY_TOO_LONG", mapper.readValue(longQueryResp.body(), ErrorResponse::class.java).error)

            // 2f. Point inside rectangular bbox but outside OSM polygon (Ukraine 49.85, 23.45) -> localized Polish 422
            val outsidePolyBody = """
                {
                  "start": {"lat": 49.85, "lng": 23.45},
                  "target": {"lat": 50.0375, "lng": 22.0047},
                  "mode": "ONE_WAY",
                  "lengthKm": 20.0,
                  "tolerancePct": 10,
                  "activity": "ROAD"
                }
            """.trimIndent()
            val outsidePolyResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/routes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(outsidePolyBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(422, outsidePolyResp.statusCode())
            val outsidePolyErr = mapper.readValue(outsidePolyResp.body(), ErrorResponse::class.java)
            assertEquals("ROUTE_NOT_FOUND", outsidePolyErr.error)
            assertFalse(
                outsidePolyErr.message.contains("Cannot find point", ignoreCase = true),
                "422 message must be localized Polish without English GraphHopper leak, got: ${outsidePolyErr.message}"
            )

            // 3. POST /api/routes with mode=LOOP and target=null -> 200 OK FREE_LOOP
            val loopBody = """
                {
                  "start": {"lat": 50.0375, "lng": 22.0047},
                  "target": null,
                  "mode": "LOOP",
                  "lengthKm": 20.0,
                  "tolerancePct": 10,
                  "activity": "ROAD",
                  "seed": 42
                }
            """.trimIndent()
            val loopResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/routes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(loopBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, loopResp.statusCode(), "Expected 200 OK for LOOP, got ${loopResp.body()}")
            val loopParsed = mapper.readValue(loopResp.body(), RouteResponse::class.java)
            assertEquals(RouteMode.LOOP, loopParsed.mode)
            assertEquals(EffectiveLoopMode.FREE_LOOP, loopParsed.effectiveLoopMode)
            assertNull(loopParsed.shortestDirectKm)
            assertTrue(loopParsed.routes.isNotEmpty())
            assertNotNull(loopParsed.routes.first().turnaroundPoint)

            // 4. POST /api/routes ONE_WAY
            val oneWayBody = """
                {
                  "start": {"lat": 50.0375, "lng": 22.0047},
                  "target": {"lat": 50.0686, "lng": 22.2294},
                  "mode": "ONE_WAY",
                  "lengthKm": 28.0,
                  "tolerancePct": 10,
                  "activity": "ROAD",
                  "surfaceMode": "PREFER",
                  "avoidBusyRoads": true,
                  "elevationPreference": "ANY",
                  "seed": 42
                }
            """.trimIndent()
            val routeResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/api/routes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(oneWayBody))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, routeResp.statusCode(), "Expected 200 OK, got ${routeResp.body()}")
            val parsed = mapper.readValue(routeResp.body(), RouteResponse::class.java)
            assertTrue(parsed.routes.isNotEmpty())
            println(
                "HTTP /api/routes Rzeszow->Lancut 28km: ${parsed.routes.size} routes in ${parsed.computeTimeMs}ms, " +
                    "distances=${parsed.routes.map { it.distanceKm }}, backtrack=${parsed.routes.map { it.backtrackPct }}"
            )
        } finally {
            app.stop()
        }
    }
}
