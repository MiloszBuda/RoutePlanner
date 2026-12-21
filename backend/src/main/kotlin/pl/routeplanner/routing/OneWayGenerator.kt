package pl.routeplanner.routing

import com.graphhopper.ResponsePath
import com.graphhopper.util.CustomModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import pl.routeplanner.api.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Generates Top 3 diverse ONE-WAY (A -> B) routes matching the user's target length (±5%/±10%),
 * surface/road filters, elevation preference, and low-backtracking constraint using a monotonic
 * arc corridor + parallel secant/bisection search.
 */
class OneWayGenerator(
    private val engine: GraphHopperEngine
) {
    private val logger = LoggerFactory.getLogger(OneWayGenerator::class.java)

    private data class CorridorTemplate(
        val side: Int,
        val tPoints: List<Double>,
        val hScale: Double
    )

    private data class EvaluatedCandidate(
        val path: ResponsePath,
        val extracted: ExtractedRouteData,
        val backtrack: BacktrackMetrics,
        val metrics: CandidateMetrics,
        val score: Double,
        val strictValid: Boolean
    )

    fun generate(request: RouteRequest): RouteResponse {
        val startTimeNs = System.nanoTime()
        val target = requireNotNull(request.target) { "Target coordinate is required for ONE_WAY routes" }
        // Keep auto-generated seeds within JS Number.MAX_SAFE_INTEGER (and compact for shareable URLs)
        val seed = request.seed ?: Random.nextLong(100_000L, 2_000_000_000L)
        val rng = Random(seed)

        val profile = CustomModelBuilder.baseProfileName(request.activity)
        val customModel = CustomModelBuilder.buildRequestModel(request, engine.elevationEnabled)
        val targetM = request.lengthKm * 1000.0
        val tolFrac = request.tolerancePct / 100.0
        val minAcceptableM = targetM * (1.0 - tolFrac)
        val maxAcceptableM = targetM * (1.0 + tolFrac)

        // Step 1: Compute shortest valid direct route A -> B (D_min)
        val directResp = engine.route(listOf(request.start, target), profile, customModel, includePathDetails = true)
        if (directResp.hasErrors()) {
            val errMsg = directResp.errors.joinToString("; ") { it.message ?: it.javaClass.simpleName }
            throw IllegalStateException("Cannot find route between start and target: $errMsg")
        }
        val directPath = directResp.best
        val directCandidate = evaluatePath(request, target, directPath)
        val dMinM = directCandidate.extracted.totalDistanceM
        val dMinKm = round2(dMinM / 1000.0)

        // Short-circuit if shortest possible valid route already exceeds the upper tolerance bound
        if (dMinM > maxAcceptableM) {
            val warning = RouteWarning(
                code = WarningCodes.SHORTEST_ROUTE_LONGER_THAN_REQUESTED,
                message = String.format(
                    Locale.US,
                    "Najkrótsza dostępna trasa ma %.1f km, czyli więcej niż zadane %.1f km (±%d%%).",
                    dMinKm, request.lengthKm, request.tolerancePct
                )
            )
            val variant = toRouteVariant(
                rank = 1,
                candidate = directCandidate,
                request = request,
                extraWarnings = listOf(warning)
            )
            val elapsedMs = (System.nanoTime() - startTimeNs) / 1_000_000L
            return RouteResponse(
                seed = seed,
                mode = RouteMode.ONE_WAY,
                shortestDirectKm = dMinKm,
                computeTimeMs = elapsedMs,
                routes = listOf(variant)
            )
        }

        // Step 2: Build 14 diverse monotonic arc corridor templates across both sides (+1 / -1)
        val straightDistM = GeoMath.haversineMeters(request.start, target)
        val templates = buildCorridorTemplates(rng, targetM, dMinM)

        // Step 3: Run candidates in parallel with secant/bisection lateral offset tuning
        val evaluatedCandidates = mutableListOf<EvaluatedCandidate>()
        evaluatedCandidates.add(directCandidate)

        val parallelResults = runBlocking(Dispatchers.Default) {
            templates.map { template ->
                async {
                    searchCorridorCandidate(
                        request = request,
                        target = target,
                        profile = profile,
                        customModel = customModel,
                        template = template,
                        straightDistM = straightDistM,
                        targetM = targetM,
                        minAcceptableM = minAcceptableM,
                        maxAcceptableM = maxAcceptableM
                    )
                }
            }.awaitAll()
        }

        for (cand in parallelResults) {
            if (cand != null) {
                evaluatedCandidates.add(cand)
            }
        }

        // Step 4: Select Top 3 diverse variants (strict surface & tolerance aware, <= 65% edge overlap)
        val picked = RouteScorer.selectDiverseTopK(
            candidates = evaluatedCandidates,
            maxCount = 3,
            scoreOf = { it.score },
            withinToleranceOf = { it.metrics.withinTolerance },
            strictValidOf = { it.strictValid },
            edgeIdsOf = { it.metrics.edgeIds }
        )

        val variants = picked.mapIndexed { idx, cand ->
            toRouteVariant(
                rank = idx + 1,
                candidate = cand,
                request = request,
                extraWarnings = emptyList()
            )
        }

        val elapsedMs = (System.nanoTime() - startTimeNs) / 1_000_000L
        logger.info(
            "OneWayGenerator finished in {}ms: target={}km (±{}%), direct={}km, evaluated={}, returned={}",
            elapsedMs, request.lengthKm, request.tolerancePct, dMinKm, evaluatedCandidates.size, variants.size
        )

        return RouteResponse(
            seed = seed,
            mode = RouteMode.ONE_WAY,
            shortestDirectKm = dMinKm,
            computeTimeMs = elapsedMs,
            routes = variants
        )
    }

    /**
     * Generates 14 monotonic corridor templates (7 per side of A->B):
     * - Single via-point arcs with t in [0.30, 0.70]
     * - Two via-point wide arcs on the SAME side with t1 in [0.22, 0.44], t2 in [0.56, 0.78]
     * NEVER samples behind A (t <= 0) or past B (t >= 1).
     */
    private fun buildCorridorTemplates(rng: Random, targetM: Double, dMinM: Double): List<CorridorTemplate> {
        val list = ArrayList<CorridorTemplate>(14)
        val ratio = if (dMinM > 1.0) targetM / dMinM else 1.5

        // For each side (+1 left, -1 right), create 4 single-via and 3 two-via templates
        for (side in listOf(1, -1)) {
            // 1-via symmetric & shifted arcs
            val singleT = listOf(
                0.34 + rng.nextDouble(-0.04, 0.04),
                0.46 + rng.nextDouble(-0.04, 0.04),
                0.56 + rng.nextDouble(-0.04, 0.04),
                0.66 + rng.nextDouble(-0.04, 0.04)
            )
            for (t in singleT) {
                list.add(
                    CorridorTemplate(
                        side = side,
                        tPoints = listOf(t.coerceIn(0.28, 0.72)),
                        hScale = rng.nextDouble(0.88, 1.15)
                    )
                )
            }

            // 2-via broader arcs (especially great when targetM >= 1.25 * dMinM, also gives diversity)
            val twoViaPairs = listOf(
                Pair(0.26 + rng.nextDouble(-0.04, 0.04), 0.62 + rng.nextDouble(-0.04, 0.04)),
                Pair(0.34 + rng.nextDouble(-0.04, 0.04), 0.72 + rng.nextDouble(-0.04, 0.04)),
                Pair(0.30 + rng.nextDouble(-0.04, 0.04), 0.68 + rng.nextDouble(-0.04, 0.04))
            )
            val countTwoVia = if (ratio > 1.15) 3 else 2
            for (i in 0 until countTwoVia) {
                val (t1, t2) = twoViaPairs[i]
                list.add(
                    CorridorTemplate(
                        side = side,
                        tPoints = listOf(t1.coerceIn(0.22, 0.44), t2.coerceIn(0.56, 0.78)),
                        hScale = rng.nextDouble(0.85, 1.15)
                    )
                )
            }
        }
        return list
    }

    /**
     * Runs up to 6 bisection/secant iterations adjusting perpendicular corridor offset [h]
     * to converge on [targetM] within `[minAcceptableM, maxAcceptableM]`.
     * Uses lightweight routing (no path details) during intermediate iterations, and fetches
     * full path details once for the best converged offset.
     */
    private fun searchCorridorCandidate(
        request: RouteRequest,
        target: LatLng,
        profile: String,
        customModel: CustomModel,
        template: CorridorTemplate,
        straightDistM: Double,
        targetM: Double,
        minAcceptableM: Double,
        maxAcceptableM: Double
    ): EvaluatedCandidate? {
        val twoVia = template.tPoints.size >= 2
        var h = GeoMath.initialLateralOffsetM(
            straightDistM = straightDistM,
            targetDistM = targetM,
            detourFactor = 1.30,
            twoViaPoints = twoVia
        ) * template.hScale

        // Keep h bounded reasonably (up to 0.85 * targetM) and scale step thresholds to targetM
        val maxH = (targetM * 0.85).coerceAtLeast(1500.0)
        val minH = (targetM * 0.015).coerceIn(15.0, 50.0)
        val minStepH = (targetM * 0.005).coerceIn(5.0, 25.0)
        h = h.coerceIn(minH, maxH)

        var lowH = 0.0
        var highH = Double.NaN
        var prevH = Double.NaN
        var prevDist = Double.NaN

        var bestWaypoints: List<LatLng>? = null
        var bestErrM = Double.MAX_VALUE

        val maxIterations = 6
        for (iter in 0 until maxIterations) {
            val viaPoints = template.tPoints.map { t ->
                GeoMath.corridorPoint(request.start, target, t, h, template.side)
            }
            val waypoints = buildList(viaPoints.size + 2) {
                add(request.start)
                addAll(viaPoints)
                add(target)
            }

            // Fast probe without path details
            val resp = engine.route(waypoints, profile, customModel, includePathDetails = false)
            if (resp.hasErrors()) {
                // If via-point fell in water/outside graph, shrink h towards corridor center
                h = (h * 0.65).coerceAtLeast(minH)
                continue
            }

            val distM = resp.best.distance
            val errM = abs(distM - targetM)
            if (errM < bestErrM) {
                bestErrM = errM
                bestWaypoints = waypoints
            }

            // Converged inside tolerance band!
            if (distM in minAcceptableM..maxAcceptableM) {
                break
            }

            // Update bisection bounds
            if (distM < targetM) {
                if (h > lowH) lowH = h
            } else {
                if (highH.isNaN() || h < highH) highH = h
            }

            // Compute next h via safeguarded secant or bisection
            val nextH = when {
                !highH.isNaN() && lowH > 0.0 -> {
                    val secantMargin = ((highH - lowH) * 0.05).coerceAtLeast(2.0)
                    // Try secant if slope is positive and falls inside bracket, else midpoint bisection
                    val secant = if (!prevH.isNaN() && abs(distM - prevDist) > 10.0) {
                        h + (targetM - distM) * (h - prevH) / (distM - prevDist)
                    } else {
                        Double.NaN
                    }
                    if (!secant.isNaN() && secant > lowH + secantMargin && secant < highH - secantMargin) {
                        secant
                    } else {
                        0.5 * (lowH + highH)
                    }
                }
                distM < targetM -> {
                    // Need longer route: scale up proportionally (bounded growth)
                    val factor = (targetM / distM.coerceAtLeast(100.0)).coerceIn(1.25, 2.2)
                    (h * factor).coerceAtMost(maxH)
                }
                else -> {
                    // Too long and no lower bound yet: halve h
                    (h * 0.52).coerceAtLeast(minH)
                }
            }

            prevH = h
            prevDist = distM
            if (abs(nextH - h) < minStepH) break
            h = nextH.coerceIn(minH, maxH)
        }

        val finalWaypoints = bestWaypoints ?: return null
        // Fetch full path details for the converged candidate
        val detailedResp = engine.route(finalWaypoints, profile, customModel, includePathDetails = true)
        if (detailedResp.hasErrors()) return null
        return evaluatePath(request, target, detailedResp.best)
    }

    private fun evaluatePath(
        request: RouteRequest,
        target: LatLng,
        path: ResponsePath
    ): EvaluatedCandidate {
        val extracted = SegmentExtractor.extractAndTrim(path, request.activity, engine.elevationEnabled)
        val distanceKm = extracted.totalDistanceM / 1000.0
        val distanceErrorPct = if (request.lengthKm > 0.0) {
            ((distanceKm - request.lengthKm) / request.lengthKm) * 100.0
        } else {
            0.0
        }
        val withinTolerance = abs(distanceErrorPct) <= request.tolerancePct.toDouble()
        val backtrack = BacktrackAnalyzer.analyze(request.start, target, extracted.points, extracted.totalDistanceM)

        val metrics = CandidateMetrics(
            distanceKm = distanceKm,
            distanceErrorPct = distanceErrorPct,
            withinTolerance = withinTolerance,
            backtrackPct = backtrack.backtrackPct,
            sharpTurnCount = backtrack.sharpTurnCount,
            elevationGainM = extracted.elevationGainM,
            elevationLossM = extracted.elevationLossM,
            surfaceBreakdown = extracted.surfaceBreakdown,
            busyRoadPct = extracted.busyRoadPct,
            edgeIds = extracted.edgeIds
        )

        val score = RouteScorer.score(request, metrics)
        val strictValid = RouteScorer.satisfiesStrictSurface(request, extracted.surfaceBreakdown)

        return EvaluatedCandidate(
            path = path,
            extracted = extracted,
            backtrack = backtrack,
            metrics = metrics,
            score = score,
            strictValid = strictValid
        )
    }

    private fun toRouteVariant(
        rank: Int,
        candidate: EvaluatedCandidate,
        request: RouteRequest,
        extraWarnings: List<RouteWarning>
    ): RouteVariant {
        val m = candidate.metrics
        val ext = candidate.extracted
        val warnings = ArrayList<RouteWarning>(extraWarnings)

        val strictViolated = request.surfaceMode == SurfaceMode.STRICT && !candidate.strictValid
        val effectiveWithinTolerance = m.withinTolerance && !strictViolated

        val hasShortestWarning = warnings.any { it.code == WarningCodes.SHORTEST_ROUTE_LONGER_THAN_REQUESTED }
        if (strictViolated) {
            val unwantedPct = RouteScorer.unwantedSurfacePct(request, ext.surfaceBreakdown)
            warnings.add(
                RouteWarning(
                    code = WarningCodes.OUT_OF_TOLERANCE,
                    message = String.format(
                        Locale.US,
                        "Tryb ścisły nawierzchni (maks. %.0f%% unikanych) nie mógł zostać spełniony — trasa zawiera %.1f%% unikanych nawierzchni.",
                        RouteScorer.STRICT_MAX_UNWANTED_SURFACE_PCT,
                        unwantedPct
                    )
                )
            )
        }
        if (!m.withinTolerance && !hasShortestWarning) {
            warnings.add(
                RouteWarning(
                    code = WarningCodes.OUT_OF_TOLERANCE,
                    message = String.format(
                        Locale.US,
                        "Długość trasy (%.1f km) wykracza poza zadaną tolerancję ±%d%% od %.1f km.",
                        m.distanceKm, request.tolerancePct, request.lengthKm
                    )
                )
            )
        }

        if (m.backtrackPct > BacktrackAnalyzer.HIGH_BACKTRACK_WARNING_PCT) {
            warnings.add(
                RouteWarning(
                    code = WarningCodes.HIGH_BACKTRACKING,
                    message = String.format(
                        Locale.US,
                        "Trasa zawiera podwyższony udział odcinków cofających się względem celu (%.1f%%).",
                        m.backtrackPct
                    )
                )
            )
        }

        if (ext.surfaceBreakdown.unknown > 25.0 || ext.surfaceBreakdown.estimatedPct > 65.0) {
            warnings.add(
                RouteWarning(
                    code = WarningCodes.HIGH_UNKNOWN_SURFACE,
                    message = String.format(
                        Locale.US,
                        "Znaczna część nawierzchni została oszacowana na podstawie klasy drogi (%.0f%% szacowane, %.0f%% nieznane).",
                        ext.surfaceBreakdown.estimatedPct, ext.surfaceBreakdown.unknown
                    )
                )
            )
        }

        if (!engine.elevationEnabled) {
            warnings.add(
                RouteWarning(
                    code = WarningCodes.ELEVATION_UNAVAILABLE,
                    message = "Dane wysokościowe (DEM) są tymczasowo niedostępne — profil wysokości może być płaski."
                )
            )
        }

        // Realistic activity-adjusted time estimate (scales GraphHopper time if spurs were trimmed)
        val rawPathDist = candidate.path.distance.coerceAtLeast(1.0)
        val trimScale = (ext.totalDistanceM / rawPathDist).coerceIn(0.5, 1.1)
        val estimatedTimeMin = computeEstimatedTimeMin(
            activity = request.activity,
            distanceKm = m.distanceKm,
            elevationGainM = m.elevationGainM,
            ghTimeMs = (candidate.path.time * trimScale).toLong()
        )

        // GeoJSON coordinates strictly in [lng, lat, ele] order!
        val coordinates = ext.points.map { pt -> listOf(round6(pt.lng), round6(pt.lat), round1(pt.ele)) }

        return RouteVariant(
            id = "route-$rank",
            rank = rank,
            score = round1(candidate.score),
            distanceKm = round2(m.distanceKm),
            distanceErrorPct = round2(m.distanceErrorPct),
            estimatedTimeMin = estimatedTimeMin,
            elevationGainM = m.elevationGainM,
            elevationLossM = m.elevationLossM,
            backtrackPct = round1(m.backtrackPct),
            withinTolerance = effectiveWithinTolerance,
            surfaceBreakdown = ext.surfaceBreakdown,
            warnings = warnings,
            geometry = GeoJsonLineString(type = "LineString", coordinates = coordinates),
            segments = ext.segments
        )
    }

    private fun computeEstimatedTimeMin(
        activity: ActivityType,
        distanceKm: Double,
        elevationGainM: Int,
        ghTimeMs: Long
    ): Int {
        // Use realistic average speeds for Polish outdoor activities (especially RUN vs WALK, ROAD vs GRAVEL)
        val speedKmh = when (activity) {
            ActivityType.ROAD -> 26.0
            ActivityType.GRAVEL -> 20.0
            ActivityType.MTB -> 15.0
            ActivityType.RUN -> 10.5
            ActivityType.WALK -> 5.0
        }
        val flatHours = distanceKm / speedKmh
        // Naismith-style climbing penalty: +1 min per 15m climbing (bike) or 10m (foot)
        val climbFactor = if (activity == ActivityType.RUN || activity == ActivityType.WALK) 10.0 else 18.0
        val climbMin = elevationGainM / climbFactor
        val heuristicMin = (flatHours * 60.0 + climbMin).roundToInt()

        // Blend softly with GH estimate when reasonable, prioritizing realistic pace for RUN/ROAD
        val ghMin = (ghTimeMs / 60_000.0).roundToInt()
        val chosen = when (activity) {
            ActivityType.RUN, ActivityType.ROAD -> heuristicMin
            else -> if (ghMin > 0) ((heuristicMin + ghMin) / 2.0).roundToInt() else heuristicMin
        }
        return chosen.coerceAtLeast(1)
    }

    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
    private fun round6(v: Double): Double = (v * 1_000_000.0).roundToInt() / 1_000_000.0
}
