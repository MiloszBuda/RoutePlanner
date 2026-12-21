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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Phase 2 Non-Overlapping Loop Generator supporting all 3 sub-modes:
 * - [EffectiveLoopMode.VIA_TARGET]: `target != null` and `2 * D_min <= lengthKm * (1 + tol)`
 * - [EffectiveLoopMode.DIRECTION_ONLY]: `target != null` and `2 * D_min > lengthKm * (1 + tol)`
 * - [EffectiveLoopMode.FREE_LOOP]: `target == null` (8 compass directions around Start)
 *
 * Uses O(1) BitSet [CorridorPenaltyWeighting] (40 m outbound buffer + adaptive start/turnaround
 * exemption radius) so the return leg strongly avoids repeating roads while keeping GraphHopper
 * Landmarks (LM) 100% admissible and fast.
 */
class LoopGenerator(
    private val engine: GraphHopperEngine
) {
    private val logger = LoggerFactory.getLogger(LoopGenerator::class.java)

    private data class LoopCandidateSpec(
        val turnaround: LatLng?,
        val bearingRad: Double,
        val initialRadiusM: Double,
        val outSide: Int,
        val outT: Double,
        val retT: Double,
        val outShare: Double,
        val outHScale: Double,
        val retHScale: Double
    )

    private data class EvaluatedLoop(
        val turnaround: LatLng,
        val merged: ExtractedRouteData,
        val totalGhTimeMs: Long,
        val rawTotalDistM: Double,
        val backtrackPct: Double,
        val sharpTurnCount: Int,
        val overlapPct: Double,
        val metrics: CandidateMetrics,
        val score: Double,
        val strictValid: Boolean
    )

    fun generate(request: RouteRequest): RouteResponse {
        val startTimeNs = System.nanoTime()
        // Keep auto-generated seeds JS-safe (strictly < Number.MAX_SAFE_INTEGER)
        val seed = request.seed ?: Random.nextLong(100_000L, 2_000_000_000L)
        val rng = Random(seed)

        val profile = CustomModelBuilder.baseProfileName(request.activity)
        val customModel = CustomModelBuilder.buildRequestModel(request, engine.elevationEnabled)
        val targetM = request.lengthKm * 1000.0
        val tolFrac = request.tolerancePct / 100.0
        val minAcceptableM = targetM * (1.0 - tolFrac)
        val maxAcceptableM = targetM * (1.0 + tolFrac)
        val exemptRadiusM = CorridorBuilder.adaptiveExemptRadiusM(request.lengthKm)

        // Determine effective loop mode
        val effectiveLoopMode: EffectiveLoopMode
        val shortestDirectKm: Double?
        val specs: List<LoopCandidateSpec>

        val target = request.target
        if (target == null || GeoMath.haversineMeters(request.start, target) < 80.0) {
            effectiveLoopMode = EffectiveLoopMode.FREE_LOOP
            shortestDirectKm = null
            specs = buildFreeLoopSpecs(rng, request.lengthKm, targetM)
        } else {
            val directResp = engine.route(
                points = listOf(request.start, target),
                profile = profile,
                customModel = customModel,
                includePathDetails = false
            )
            if (directResp.hasErrors()) {
                val errMsg = directResp.errors.joinToString("; ") { it.message ?: it.javaClass.simpleName }
                throw IllegalStateException("Nie udało się wyznaczyć trasy w kierunku wybranego celu: $errMsg")
            }
            val dMinM = directResp.best.distance
            if (dMinM < 80.0) {
                effectiveLoopMode = EffectiveLoopMode.FREE_LOOP
                shortestDirectKm = null
                specs = buildFreeLoopSpecs(rng, request.lengthKm, targetM)
            } else {
                shortestDirectKm = round2(dMinM / 1000.0)
                if (2.0 * dMinM <= targetM * (1.0 + tolFrac)) {
                    effectiveLoopMode = EffectiveLoopMode.VIA_TARGET
                    specs = buildViaTargetSpecs(rng, target)
                } else {
                    effectiveLoopMode = EffectiveLoopMode.DIRECTION_ONLY
                    val bearing = GeoMath.bearingRad(request.start, target)
                    specs = buildDirectionOnlySpecs(rng, bearing, request.lengthKm, targetM)
                }
            }
        }

        // Run candidate loop generation in parallel
        val evaluatedLoops = runBlocking(Dispatchers.Default) {
            specs.map { spec ->
                async {
                    try {
                        generateLoopCandidate(
                            request = request,
                            profile = profile,
                            customModel = customModel,
                            spec = spec,
                            targetM = targetM,
                            minAcceptableM = minAcceptableM,
                            maxAcceptableM = maxAcceptableM,
                            exemptRadiusM = exemptRadiusM,
                            trimSyntheticTurnaroundTail = (effectiveLoopMode != EffectiveLoopMode.VIA_TARGET)
                        )
                    } catch (ex: Exception) {
                        logger.debug("Loop candidate failed: {}", ex.message)
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }

        if (evaluatedLoops.isEmpty()) {
            throw IllegalStateException(
                "Nie udało się wyznaczyć pętli o długości ${request.lengthKm} km z podanego punktu startowego."
            )
        }

        // Select Top 3 diverse loops (strict surface & tolerance aware, <= 65% edge overlap)
        val picked = RouteScorer.selectDiverseTopK(
            candidates = evaluatedLoops,
            maxCount = 3,
            scoreOf = { it.score },
            withinToleranceOf = { it.metrics.withinTolerance },
            strictValidOf = { it.strictValid },
            edgeIdsOf = { it.metrics.edgeIds }
        )

        val extraWarnings = if (effectiveLoopMode == EffectiveLoopMode.DIRECTION_ONLY && shortestDirectKm != null) {
            listOf(
                RouteWarning(
                    code = WarningCodes.TARGET_USED_AS_DIRECTION,
                    message = String.format(
                        Locale.US,
                        "Wybrany cel jest za daleko na pętlę %.1f km (najkrótszy dojazd to %.1f km w jedną stronę) — trasa prowadzi w jego kierunku i zawraca wcześniej.",
                        request.lengthKm,
                        shortestDirectKm
                    )
                )
            )
        } else {
            emptyList()
        }

        val variants = picked.mapIndexed { idx, loop ->
            toRouteVariant(
                rank = idx + 1,
                loop = loop,
                request = request,
                extraWarnings = extraWarnings
            )
        }

        val elapsedMs = (System.nanoTime() - startTimeNs) / 1_000_000L
        logger.info(
            "LoopGenerator finished in {}ms: mode={}, target={}km (±{}%), evaluated={}, returned={}, overlaps={}",
            elapsedMs, effectiveLoopMode, request.lengthKm, request.tolerancePct,
            evaluatedLoops.size, variants.size, variants.map { "${it.overlapPct}%" }
        )

        return RouteResponse(
            seed = seed,
            mode = RouteMode.LOOP,
            effectiveLoopMode = effectiveLoopMode,
            shortestDirectKm = shortestDirectKm,
            computeTimeMs = elapsedMs,
            routes = variants
        )
    }

    private fun buildViaTargetSpecs(rng: Random, target: LatLng): List<LoopCandidateSpec> {
        val specs = ArrayList<LoopCandidateSpec>(8)
        val shares = listOf(0.47, 0.50, 0.53, 0.50)
        val tOutList = listOf(0.38, 0.50, 0.62, 0.46)
        val tRetList = listOf(0.62, 0.50, 0.38, 0.54)

        for (side in listOf(1, -1)) {
            for (i in 0 until 4) {
                specs.add(
                    LoopCandidateSpec(
                        turnaround = target,
                        bearingRad = 0.0,
                        initialRadiusM = 0.0,
                        outSide = side,
                        outT = (tOutList[i] + rng.nextDouble(-0.05, 0.05)).coerceIn(0.28, 0.72),
                        retT = (tRetList[i] + rng.nextDouble(-0.05, 0.05)).coerceIn(0.28, 0.72),
                        outShare = (shares[i] + rng.nextDouble(-0.02, 0.02)).coerceIn(0.44, 0.56),
                        outHScale = rng.nextDouble(0.85, 1.15),
                        retHScale = rng.nextDouble(0.85, 1.15)
                    )
                )
            }
        }
        return specs
    }

    private fun buildDirectionOnlySpecs(
        rng: Random,
        baseBearingRad: Double,
        lengthKm: Double,
        targetM: Double
    ): List<LoopCandidateSpec> {
        // Radius chosen so outbound + opposite-side return naturally opens into a clean non-overlapping oval
        val detourK = if (lengthKm <= 6.0) 1.50 else 1.42
        val baseRadiusM = (targetM / (2.0 * detourK)).coerceAtLeast(250.0)
        val angleDegs = listOf(0.0, 8.0, -8.0, 16.0, -16.0, 22.0, -22.0, 4.0, -4.0, 0.0)

        return angleDegs.mapIndexed { idx, deg ->
            val jitterDeg = rng.nextDouble(-2.5, 2.5)
            val radiusScale = rng.nextDouble(0.90, 1.08)
            val side = if (idx % 2 == 0) 1 else -1
            LoopCandidateSpec(
                turnaround = null,
                bearingRad = baseBearingRad + Math.toRadians(deg + jitterDeg),
                initialRadiusM = baseRadiusM * radiusScale,
                outSide = side,
                outT = rng.nextDouble(0.38, 0.62),
                retT = rng.nextDouble(0.38, 0.62),
                outShare = rng.nextDouble(0.46, 0.53),
                outHScale = rng.nextDouble(0.85, 1.15),
                retHScale = rng.nextDouble(0.85, 1.15)
            )
        }
    }

    private fun buildFreeLoopSpecs(
        rng: Random,
        lengthKm: Double,
        targetM: Double
    ): List<LoopCandidateSpec> {
        // 8 evenly distributed compass bearings (0°, 45°, ..., 315°) + deterministic offset from seed
        val detourK = if (lengthKm <= 6.0) 1.50 else 1.42
        val baseRadiusM = (targetM / (2.0 * detourK)).coerceAtLeast(250.0)
        val baseAngleOffset = rng.nextDouble(0.0, PI / 4.0)

        return (0 until 8).map { i ->
            val bearing = baseAngleOffset + i * (PI / 4.0) + rng.nextDouble(-0.08, 0.08)
            val radiusScale = rng.nextDouble(0.88, 1.08)
            val side = if (i % 2 == 0) 1 else -1
            LoopCandidateSpec(
                turnaround = null,
                bearingRad = bearing,
                initialRadiusM = baseRadiusM * radiusScale,
                outSide = side,
                outT = rng.nextDouble(0.38, 0.62),
                retT = rng.nextDouble(0.38, 0.62),
                outShare = rng.nextDouble(0.46, 0.53),
                outHScale = rng.nextDouble(0.85, 1.15),
                retHScale = rng.nextDouble(0.85, 1.15)
            )
        }
    }

    private fun generateLoopCandidate(
        request: RouteRequest,
        profile: String,
        customModel: CustomModel,
        spec: LoopCandidateSpec,
        targetM: Double,
        minAcceptableM: Double,
        maxAcceptableM: Double,
        exemptRadiusM: Double,
        trimSyntheticTurnaroundTail: Boolean
    ): EvaluatedLoop? {
        val start = request.start

        // Step 1: Resolve turnaround anchor (exact Target for VIA_TARGET, or snapped T' for DIRECTION_ONLY/FREE_LOOP)
        val turnaround = if (spec.turnaround != null) {
            spec.turnaround
        } else {
            resolveVirtualTurnaround(
                start = start,
                bearingRad = spec.bearingRad,
                initialRadiusM = spec.initialRadiusM,
                targetM = targetM,
                profile = profile,
                customModel = customModel
            ) ?: return null
        }

        val straightDistM = GeoMath.haversineMeters(start, turnaround)
        if (straightDistM < 80.0) return null

        // Step 2: Route OUTBOUND leg (Start -> Turnaround) on spec.outSide
        val outboundTargetM = targetM * spec.outShare
        val outWaypoints = tuneLegWaypoints(
            legStart = start,
            legEnd = turnaround,
            axisStart = start,
            axisEnd = turnaround,
            side = spec.outSide,
            tPos = spec.outT,
            hScale = spec.outHScale,
            straightDistM = straightDistM,
            legTargetM = outboundTargetM,
            minLegM = outboundTargetM * 0.90,
            maxLegM = outboundTargetM * 1.08,
            profile = profile,
            customModel = customModel,
            corridorPenaltyId = null,
            maxIterations = 4,
            preferMinimalLateral = true
        ) ?: return null

        val outResp = engine.route(outWaypoints, profile, customModel, includePathDetails = true)
        if (outResp.hasErrors()) return null
        val outPath = outResp.best
        // Independently trim outbound leg BEFORE merging (so turnaround is never treated as a spur)
        val outExtracted = SegmentExtractor.extractAndTrim(outPath, request.activity, engine.elevationEnabled)
        if (outExtracted.points.size < 2 || outExtracted.edges.isEmpty()) return null

        // Use exact snapped turnaround coordinate from outbound end so return starts at the exact same point
        val snappedTurnaround = LatLng(outExtracted.points.last().lat, outExtracted.points.last().lng)

        // Step 3: Build 40 m BitSet corridor around outbound leg & register transient penalty
        val penalizedBitSet = engine.buildOutboundCorridorBitSet(
            outboundPoints = outExtracted.points,
            outboundEdges = outExtracted.edges,
            start = start,
            turnaround = snappedTurnaround,
            exemptRadiusM = exemptRadiusM
        )
        val penaltyId = engine.registerCorridorPenalty(
            penalizedEdges = penalizedBitSet,
            penaltyMultiplier = CorridorPenaltyWeighting.DEFAULT_PENALTY_MULTIPLIER
        )

        val retPath: ResponsePath
        val retExtracted: ExtractedRouteData
        try {
            // Step 4: Route RETURN leg (Turnaround -> Start) on OPPOSITE side (-spec.outSide) with CorridorPenaltyWeighting
            val remainingTargetM = (targetM - outExtracted.totalDistanceM).coerceAtLeast(straightDistM * 0.9)
            val remainingMinM = (minAcceptableM - outExtracted.totalDistanceM).coerceAtLeast(straightDistM * 0.7)
            val remainingMaxM = (maxAcceptableM - outExtracted.totalDistanceM).coerceAtLeast(remainingMinM + 100.0)

            // First try direct penalized return (no via-point) — often hits target length directly when target ≈ 2*D_min!
            val directRetResp = engine.route(
                points = listOf(snappedTurnaround, start),
                profile = profile,
                customModel = customModel,
                includePathDetails = false,
                corridorPenaltyId = penaltyId
            )

            var bestRetWaypoints: List<LatLng>? = null
            var bestRetErrM = Double.MAX_VALUE
            var directHitTolerance = false

            if (!directRetResp.hasErrors()) {
                val directRetM = directRetResp.best.distance
                val totalWithDirect = outExtracted.totalDistanceM + directRetM
                bestRetWaypoints = listOf(snappedTurnaround, start)
                bestRetErrM = abs(totalWithDirect - targetM)
                if (totalWithDirect in minAcceptableM..maxAcceptableM) {
                    directHitTolerance = true
                }
            }

            // Tune opposite-side return corridor via bisection/secant unless direct penalized return
            // is already tight and within tolerance (still try opposite-side arc if direct is shorter than target!)
            val shouldTuneOppositeArc = !directHitTolerance ||
                (directRetResp.best.distance < remainingTargetM * 0.96)

            if (shouldTuneOppositeArc) {
                val tunedWaypoints = tuneLegWaypoints(
                    legStart = snappedTurnaround,
                    legEnd = start,
                    axisStart = start,
                    axisEnd = snappedTurnaround,
                    side = -spec.outSide,
                    tPos = spec.retT,
                    hScale = spec.retHScale,
                    straightDistM = straightDistM,
                    legTargetM = remainingTargetM,
                    minLegM = remainingMinM,
                    maxLegM = remainingMaxM,
                    profile = profile,
                    customModel = customModel,
                    corridorPenaltyId = penaltyId,
                    maxIterations = 5,
                    preferMinimalLateral = false
                )
                if (tunedWaypoints != null) {
                    val tunedProbe = engine.route(
                        points = tunedWaypoints,
                        profile = profile,
                        customModel = customModel,
                        includePathDetails = false,
                        corridorPenaltyId = penaltyId
                    )
                    if (!tunedProbe.hasErrors()) {
                        val tunedErrM = abs((outExtracted.totalDistanceM + tunedProbe.best.distance) - targetM)
                        // Prefer opposite-side arc if it's within tolerance or improves length error
                        val tunedInTol = (outExtracted.totalDistanceM + tunedProbe.best.distance) in minAcceptableM..maxAcceptableM
                        if (tunedInTol || tunedErrM < bestRetErrM) {
                            bestRetWaypoints = tunedWaypoints
                        }
                    }
                }
            }

            val finalRetWaypoints = bestRetWaypoints ?: return null
            val finalRetResp = engine.route(
                points = finalRetWaypoints,
                profile = profile,
                customModel = customModel,
                includePathDetails = true,
                corridorPenaltyId = penaltyId
            )
            if (finalRetResp.hasErrors()) return null
            retPath = finalRetResp.best
            // Independently trim return leg BEFORE merging
            retExtracted = SegmentExtractor.extractAndTrim(retPath, request.activity, engine.elevationEnabled)
            if (retExtracted.points.size < 2 || retExtracted.edges.isEmpty()) return null
        } finally {
            engine.unregisterCorridorPenalty(penaltyId)
        }

        // Step 5: For synthetic turnarounds (FREE_LOOP / DIRECTION_ONLY), peel any out-and-back
        // turnaround tail ("ogonek") at the seam between outbound and return BEFORE merging & scoring.
        // Never snip explicit user VIA_TARGET destinations!
        var finalOutExtracted = outExtracted
        var finalRetExtracted = retExtracted
        var finalRetPath = retPath
        var finalTurnaround = snappedTurnaround

        if (trimSyntheticTurnaroundTail) {
            val seamTrimmed = SpurTrimmer.trimLoopSeam(
                outbound = finalOutExtracted,
                returnLeg = finalRetExtracted,
                turnaround = finalTurnaround,
                elevationEnabled = engine.elevationEnabled
            )
            finalOutExtracted = seamTrimmed.outbound
            finalRetExtracted = seamTrimmed.returnLeg
            finalTurnaround = seamTrimmed.turnaround

            // If peeling a large dead-end tail dropped the loop below tolerance, attempt one clean
            // follow-up return re-tune starting from the cleaned junction `finalTurnaround` so we
            // recover distance without re-entering the dead-end tail!
            val trimmedTotalM = finalOutExtracted.totalDistanceM + finalRetExtracted.totalDistanceM
            if (seamTrimmed.trimmedDistanceM > 250.0 && trimmedTotalM < minAcceptableM) {
                val recovered = tryRecoverReturnAfterTailTrim(
                    request = request,
                    start = start,
                    cleanTurnaround = finalTurnaround,
                    trimmedOutbound = finalOutExtracted,
                    spec = spec,
                    targetM = targetM,
                    minAcceptableM = minAcceptableM,
                    maxAcceptableM = maxAcceptableM,
                    exemptRadiusM = exemptRadiusM,
                    profile = profile,
                    customModel = customModel
                )
                if (recovered != null) {
                    val (recoveredPath, recoveredExtracted) = recovered
                    // Re-run seam peel on the recovered return just in case it created a tiny new tail
                    val rePeel = SpurTrimmer.trimLoopSeam(
                        outbound = finalOutExtracted,
                        returnLeg = recoveredExtracted,
                        turnaround = finalTurnaround,
                        elevationEnabled = engine.elevationEnabled
                    )
                    val recoveredTotalM = rePeel.outbound.totalDistanceM + rePeel.returnLeg.totalDistanceM
                    if (abs(recoveredTotalM - targetM) < abs(trimmedTotalM - targetM)) {
                        finalOutExtracted = rePeel.outbound
                        finalRetExtracted = rePeel.returnLeg
                        finalRetPath = recoveredPath
                        finalTurnaround = rePeel.turnaround
                    }
                }
            }
        }

        // Merge independently-trimmed outbound + return legs into one continuous loop
        val merged = SegmentExtractor.mergeLoopLegs(finalOutExtracted, finalRetExtracted, engine.elevationEnabled)

        // Step 6: Compute honest overlapPct (40 m corridor, 40 m junction exemption) & leg-weighted backtracking
        val overlapPct = CorridorBuilder.computeOverlapPct(
            outboundPoints = finalOutExtracted.points,
            outboundEdges = finalOutExtracted.edges,
            returnPoints = finalRetExtracted.points,
            returnEdges = finalRetExtracted.edges,
            start = start,
            turnaround = finalTurnaround
        )

        val outBacktrack = BacktrackAnalyzer.analyze(start, finalTurnaround, finalOutExtracted.points, finalOutExtracted.totalDistanceM)
        val retBacktrack = BacktrackAnalyzer.analyze(finalTurnaround, start, finalRetExtracted.points, finalRetExtracted.totalDistanceM)
        val totalM = merged.totalDistanceM.coerceAtLeast(1.0)
        val weightedBacktrackPct = (
            (outBacktrack.backtrackPct * finalOutExtracted.totalDistanceM) +
                (retBacktrack.backtrackPct * finalRetExtracted.totalDistanceM)
            ) / totalM
        val totalSharpTurns = outBacktrack.sharpTurnCount + retBacktrack.sharpTurnCount
        val seamTurnAngle = if (trimSyntheticTurnaroundTail) {
            SpurTrimmer.seamTurnAngleDeg(finalOutExtracted.points, finalRetExtracted.points)
        } else {
            0.0
        }
        val hasTurnaroundUturn = trimSyntheticTurnaroundTail && seamTurnAngle >= 165.0

        val distanceKm = merged.totalDistanceM / 1000.0
        val distanceErrorPct = if (request.lengthKm > 0.0) {
            ((distanceKm - request.lengthKm) / request.lengthKm) * 100.0
        } else {
            0.0
        }
        val withinTolerance = abs(distanceErrorPct) <= request.tolerancePct.toDouble()

        val metrics = CandidateMetrics(
            distanceKm = distanceKm,
            distanceErrorPct = distanceErrorPct,
            withinTolerance = withinTolerance,
            backtrackPct = weightedBacktrackPct,
            sharpTurnCount = totalSharpTurns,
            elevationGainM = merged.elevationGainM,
            elevationLossM = merged.elevationLossM,
            surfaceBreakdown = merged.surfaceBreakdown,
            busyRoadPct = merged.busyRoadPct,
            edgeIds = merged.edgeIds,
            overlapPct = overlapPct,
            hasTurnaroundUturn = hasTurnaroundUturn
        )

        val score = RouteScorer.score(request, metrics)
        val strictValid = RouteScorer.satisfiesStrictSurface(request, merged.surfaceBreakdown)

        return EvaluatedLoop(
            turnaround = finalTurnaround,
            merged = merged,
            totalGhTimeMs = outPath.time + finalRetPath.time,
            rawTotalDistM = (outPath.distance + finalRetPath.distance).coerceAtLeast(1.0),
            backtrackPct = weightedBacktrackPct,
            sharpTurnCount = totalSharpTurns,
            overlapPct = overlapPct,
            metrics = metrics,
            score = score,
            strictValid = strictValid
        )
    }

    private fun tryRecoverReturnAfterTailTrim(
        request: RouteRequest,
        start: LatLng,
        cleanTurnaround: LatLng,
        trimmedOutbound: ExtractedRouteData,
        spec: LoopCandidateSpec,
        targetM: Double,
        minAcceptableM: Double,
        maxAcceptableM: Double,
        exemptRadiusM: Double,
        profile: String,
        customModel: CustomModel
    ): Pair<ResponsePath, ExtractedRouteData>? {
        val straightDistM = GeoMath.haversineMeters(start, cleanTurnaround)
        if (straightDistM < 80.0) return null

        val penalizedBitSet = engine.buildOutboundCorridorBitSet(
            outboundPoints = trimmedOutbound.points,
            outboundEdges = trimmedOutbound.edges,
            start = start,
            turnaround = cleanTurnaround,
            exemptRadiusM = exemptRadiusM
        )
        val penaltyId = engine.registerCorridorPenalty(
            penalizedEdges = penalizedBitSet,
            penaltyMultiplier = CorridorPenaltyWeighting.DEFAULT_PENALTY_MULTIPLIER
        )
        return try {
            val remainingTargetM = (targetM - trimmedOutbound.totalDistanceM).coerceAtLeast(straightDistM * 0.9)
            val remainingMinM = (minAcceptableM - trimmedOutbound.totalDistanceM).coerceAtLeast(straightDistM * 0.7)
            val remainingMaxM = (maxAcceptableM - trimmedOutbound.totalDistanceM).coerceAtLeast(remainingMinM + 100.0)

            val retWaypoints = tuneLegWaypoints(
                legStart = cleanTurnaround,
                legEnd = start,
                axisStart = start,
                axisEnd = cleanTurnaround,
                side = -spec.outSide,
                tPos = spec.retT,
                hScale = spec.retHScale * 1.15,
                straightDistM = straightDistM,
                legTargetM = remainingTargetM,
                minLegM = remainingMinM,
                maxLegM = remainingMaxM,
                profile = profile,
                customModel = customModel,
                corridorPenaltyId = penaltyId,
                maxIterations = 3,
                preferMinimalLateral = false
            ) ?: return null

            val resp = engine.route(
                points = retWaypoints,
                profile = profile,
                customModel = customModel,
                includePathDetails = true,
                corridorPenaltyId = penaltyId
            )
            if (resp.hasErrors()) return null
            val path = resp.best
            val extracted = SegmentExtractor.extractAndTrim(path, request.activity, engine.elevationEnabled)
            if (extracted.points.size < 2 || extracted.edges.isEmpty()) null else (path to extracted)
        } finally {
            engine.unregisterCorridorPenalty(penaltyId)
        }
    }

    /**
     * Resolves a virtual turnaround anchor `T'` for `DIRECTION_ONLY` and `FREE_LOOP` by
     * projecting along [bearingRad] at [initialRadiusM], snapping to a routable edge, and
     * performing one proportional radius rescaling if the real road network detour factor
     * makes `2 * d_direct` significantly longer or shorter than [targetM].
     */
    private fun resolveVirtualTurnaround(
        start: LatLng,
        bearingRad: Double,
        initialRadiusM: Double,
        targetM: Double,
        profile: String,
        customModel: CustomModel
    ): LatLng? {
        var radius = initialRadiusM
        var snapped = snapAlongBearing(start, bearingRad, radius, profile) ?: return null

        val probe = engine.route(listOf(start, snapped), profile, customModel, includePathDetails = false)
        if (probe.hasErrors()) return null
        val dDirect = probe.best.distance
        if (dDirect < 100.0) return null

        // Target direct outbound around ~0.37..0.44 of total loop length so both outbound and return
        // have room to bow slightly apart into a clean non-overlapping loop!
        val desiredDirectM = targetM * 0.40
        if (dDirect > targetM * 0.48 || dDirect < targetM * 0.26) {
            val scale = (desiredDirectM / dDirect).coerceIn(0.45, 1.65)
            radius = (radius * scale).coerceIn(180.0, targetM * 0.48)
            val resnapped = snapAlongBearing(start, bearingRad, radius, profile)
            if (resnapped != null) {
                snapped = resnapped
            }
        }
        return snapped
    }

    private fun snapAlongBearing(
        start: LatLng,
        bearingRad: Double,
        radiusM: Double,
        profile: String
    ): LatLng? {
        val factors = listOf(1.0, 0.85, 1.15, 0.70)
        for (f in factors) {
            val raw = GeoMath.destinationPoint(start, bearingRad, radiusM * f)
            val snapped = engine.snapRoutablePoint(raw, profile, maxSnapDistM = (radiusM * 0.45).coerceIn(300.0, 2500.0))
            if (snapped != null && GeoMath.haversineMeters(start, snapped) >= 120.0) {
                return snapped
            }
        }
        return null
    }

    /**
     * Tunes a single via-point lateral offset `h` along `(axisStart -> axisEnd)` on [side]
     * using safeguarded secant/bisection so the leg `legStart -> via -> legEnd` hits [legTargetM].
     */
    private fun tuneLegWaypoints(
        legStart: LatLng,
        legEnd: LatLng,
        axisStart: LatLng,
        axisEnd: LatLng,
        side: Int,
        tPos: Double,
        hScale: Double,
        straightDistM: Double,
        legTargetM: Double,
        minLegM: Double,
        maxLegM: Double,
        profile: String,
        customModel: CustomModel,
        corridorPenaltyId: String?,
        maxIterations: Int,
        preferMinimalLateral: Boolean
    ): List<LatLng>? {
        val maxH = (legTargetM * 0.75).coerceAtLeast(800.0)
        val minH = (straightDistM * 0.08).coerceIn(25.0, 350.0)
        val minStepH = (legTargetM * 0.005).coerceIn(5.0, 25.0)

        var h = GeoMath.initialLateralOffsetM(
            straightDistM = straightDistM,
            targetDistM = legTargetM,
            detourFactor = 1.32,
            twoViaPoints = false
        ) * hScale
        if (preferMinimalLateral) {
            h = h.coerceAtLeast(minH)
        }
        h = h.coerceIn(minH, maxH)

        var lowH = 0.0
        var highH = Double.NaN
        var prevH = Double.NaN
        var prevDist = Double.NaN

        var bestWaypoints: List<LatLng>? = null
        var bestErrM = Double.MAX_VALUE

        for (iter in 0 until maxIterations) {
            val via = GeoMath.corridorPoint(axisStart, axisEnd, tPos, h, side)
            val waypoints = listOf(legStart, via, legEnd)
            val resp = engine.route(
                points = waypoints,
                profile = profile,
                customModel = customModel,
                includePathDetails = false,
                corridorPenaltyId = corridorPenaltyId
            )
            if (resp.hasErrors()) {
                h = (h * 0.65).coerceAtLeast(minH)
                continue
            }

            val distM = resp.best.distance
            val errM = abs(distM - legTargetM)
            if (errM < bestErrM) {
                bestErrM = errM
                bestWaypoints = waypoints
            }

            if (distM in minLegM..maxLegM) {
                break
            }

            if (distM < legTargetM) {
                if (h > lowH) lowH = h
            } else {
                if (highH.isNaN() || h < highH) highH = h
            }

            val nextH = when {
                !highH.isNaN() && lowH > 0.0 -> {
                    val secantMargin = ((highH - lowH) * 0.05).coerceAtLeast(2.0)
                    val secant = if (!prevH.isNaN() && abs(distM - prevDist) > 10.0) {
                        h + (legTargetM - distM) * (h - prevH) / (distM - prevDist)
                    } else {
                        Double.NaN
                    }
                    if (!secant.isNaN() && secant > lowH + secantMargin && secant < highH - secantMargin) {
                        secant
                    } else {
                        0.5 * (lowH + highH)
                    }
                }
                distM < legTargetM -> {
                    val factor = (legTargetM / distM.coerceAtLeast(100.0)).coerceIn(1.25, 2.2)
                    (h * factor).coerceAtMost(maxH)
                }
                else -> {
                    (h * 0.52).coerceAtLeast(minH)
                }
            }

            prevH = h
            prevDist = distM
            if (abs(nextH - h) < minStepH) break
            h = nextH.coerceIn(minH, maxH)
        }

        return bestWaypoints
    }

    private fun toRouteVariant(
        rank: Int,
        loop: EvaluatedLoop,
        request: RouteRequest,
        extraWarnings: List<RouteWarning>
    ): RouteVariant {
        val m = loop.metrics
        val ext = loop.merged
        val warnings = ArrayList<RouteWarning>(extraWarnings)

        val strictViolated = request.surfaceMode == SurfaceMode.STRICT && !loop.strictValid
        val effectiveWithinTolerance = m.withinTolerance && !strictViolated

        if (strictViolated) {
            val unwantedPct = RouteScorer.unwantedSurfacePct(request, ext.surfaceBreakdown)
            warnings.add(
                RouteWarning(
                    code = WarningCodes.OUT_OF_TOLERANCE,
                    message = String.format(
                        Locale.US,
                        "Tryb ścisły nawierzchni (maks. %.0f%% unikanych) nie mógł zostać spełniony — pętla zawiera %.1f%% unikanych nawierzchni.",
                        RouteScorer.STRICT_MAX_UNWANTED_SURFACE_PCT,
                        unwantedPct
                    )
                )
            )
        }

        if (!m.withinTolerance) {
            warnings.add(
                RouteWarning(
                    code = WarningCodes.OUT_OF_TOLERANCE,
                    message = String.format(
                        Locale.US,
                        "Długość pętli (%.1f km) wykracza poza zadaną tolerancję ±%d%% od %.1f km.",
                        m.distanceKm, request.tolerancePct, request.lengthKm
                    )
                )
            )
        }

        if (loop.overlapPct > CorridorBuilder.HIGH_OVERLAP_WARNING_PCT) {
            warnings.add(
                RouteWarning(
                    code = WarningCodes.HIGH_OVERLAP,
                    message = String.format(
                        Locale.US,
                        "Pętla powtarza %.1f%% trasy (np. wspólna droga wyjazdowa lub jedyny most w okolicy).",
                        loop.overlapPct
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
                        "Trasa zawiera podwyższony udział odcinków cofających się (%.1f%%).",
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

        val trimScale = (ext.totalDistanceM / loop.rawTotalDistM).coerceIn(0.5, 1.1)
        val estimatedTimeMin = computeEstimatedTimeMin(
            activity = request.activity,
            distanceKm = m.distanceKm,
            elevationGainM = m.elevationGainM,
            ghTimeMs = (loop.totalGhTimeMs * trimScale).toLong()
        )

        val coordinates = ext.points.map { pt -> listOf(round6(pt.lng), round6(pt.lat), round1(pt.ele)) }

        return RouteVariant(
            id = "route-$rank",
            rank = rank,
            score = round1(loop.score),
            distanceKm = round2(m.distanceKm),
            distanceErrorPct = round2(m.distanceErrorPct),
            estimatedTimeMin = estimatedTimeMin,
            elevationGainM = m.elevationGainM,
            elevationLossM = m.elevationLossM,
            backtrackPct = round1(m.backtrackPct),
            overlapPct = round1(loop.overlapPct),
            turnaroundPoint = LatLng(round6(loop.turnaround.lat), round6(loop.turnaround.lng)),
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
        val speedKmh = when (activity) {
            ActivityType.ROAD -> 26.0
            ActivityType.GRAVEL -> 20.0
            ActivityType.MTB -> 15.0
            ActivityType.RUN -> 10.5
            ActivityType.WALK -> 5.0
        }
        val flatHours = distanceKm / speedKmh
        val climbFactor = if (activity == ActivityType.RUN || activity == ActivityType.WALK) 10.0 else 18.0
        val climbMin = elevationGainM / climbFactor
        val heuristicMin = (flatHours * 60.0 + climbMin).roundToInt()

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
