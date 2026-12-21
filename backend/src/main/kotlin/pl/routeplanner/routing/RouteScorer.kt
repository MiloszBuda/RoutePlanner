package pl.routeplanner.routing

import pl.routeplanner.api.ElevationPreference
import pl.routeplanner.api.RouteRequest
import pl.routeplanner.api.SurfaceBreakdown
import pl.routeplanner.api.SurfaceCategory
import pl.routeplanner.api.SurfaceMode
import pl.routeplanner.api.SurfacePreference
import kotlin.math.abs
import kotlin.math.pow

data class CandidateMetrics(
    val distanceKm: Double,
    val distanceErrorPct: Double,
    val withinTolerance: Boolean,
    val backtrackPct: Double,
    val sharpTurnCount: Int,
    val elevationGainM: Int,
    val elevationLossM: Int,
    val surfaceBreakdown: SurfaceBreakdown,
    val busyRoadPct: Double,
    val edgeIds: Set<Int>,
    val overlapPct: Double = 0.0,
    val hasTurnaroundUturn: Boolean = false
)

/**
 * Scores route candidates (0..100, higher is better), enforces STRICT surface filtering,
 * and selects Top-K diverse variants (rejecting candidates with >65% edge overlap).
 */
object RouteScorer {

    const val STRICT_MAX_UNWANTED_SURFACE_PCT = 5.0
    const val MAX_EDGE_OVERLAP_RATIO = 0.65

    /**
     * Computes percentage (0..100) of the route whose surface category is explicitly set to AVOID.
     */
    fun unwantedSurfacePct(request: RouteRequest, breakdown: SurfaceBreakdown): Double {
        val prefs = request.resolvedSurfaces()
        var avoided = 0.0
        if (prefs.asphalt == SurfacePreference.AVOID) avoided += breakdown.asphalt
        if (prefs.paving == SurfacePreference.AVOID) avoided += breakdown.paving
        if (prefs.compactedGravel == SurfacePreference.AVOID) avoided += breakdown.compactedGravel
        if (prefs.looseGravel == SurfacePreference.AVOID) avoided += breakdown.looseGravel
        if (prefs.dirtForest == SurfacePreference.AVOID) avoided += breakdown.dirtForest
        return avoided.coerceIn(0.0, 100.0)
    }

    /**
     * Computes percentage (0..100) of the route on preferred surface categories.
     */
    fun preferredSurfacePct(request: RouteRequest, breakdown: SurfaceBreakdown): Double {
        val prefs = request.resolvedSurfaces()
        var preferred = 0.0
        if (prefs.asphalt == SurfacePreference.PREFER) preferred += breakdown.asphalt
        if (prefs.paving == SurfacePreference.PREFER) preferred += breakdown.paving
        if (prefs.compactedGravel == SurfacePreference.PREFER) preferred += breakdown.compactedGravel
        if (prefs.looseGravel == SurfacePreference.PREFER) preferred += breakdown.looseGravel
        if (prefs.dirtForest == SurfacePreference.PREFER) preferred += breakdown.dirtForest
        return preferred.coerceIn(0.0, 100.0)
    }

    fun satisfiesStrictSurface(request: RouteRequest, breakdown: SurfaceBreakdown): Boolean {
        if (request.surfaceMode != SurfaceMode.STRICT) return true
        return unwantedSurfacePct(request, breakdown) <= STRICT_MAX_UNWANTED_SURFACE_PCT
    }

    /**
     * Scores a candidate route on a 0..100 scale (higher = better).
     * Starts at a baseline of 80 so surface/elevation bonuses distinguish top routes
     * without saturating at 100.
     */
    fun score(request: RouteRequest, m: CandidateMetrics): Double {
        var score = 80.0

        // 1. Distance accuracy penalty
        // Inside ±tol, keep distance weight gentle so clean low-overlap routes outrank
        // exact-length routes with overlap/tails; outside ±tol, penalize steeply.
        val absErr = abs(m.distanceErrorPct)
        val tol = request.tolerancePct.toDouble()
        score -= if (absErr <= tol) {
            absErr * 0.65 // up to -6.5 within ±10%
        } else {
            tol * 0.65 + (absErr - tol) * 4.0 // steep penalty outside tolerance
        }

        // 2. Backtracking penalty (6% free budget)
        val excessBacktrack = (m.backtrackPct - BacktrackAnalyzer.FREE_BUDGET_PCT).coerceAtLeast(0.0)
        score -= excessBacktrack * 2.2

        // 3. Sharp U-turn penalty (strongly penalizes residual hairpins & turnaround tails)
        score -= m.sharpTurnCount * 6.0
        if (m.hasTurnaroundUturn) {
            score -= 12.0
        }

        // 3b. Loop overlap penalty (strongly prefers truly non-overlapping loops over exact length)
        if (m.overlapPct > 0.0) {
            val excessOverlap = (m.overlapPct - 5.0).coerceAtLeast(0.0)
            score -= m.overlapPct * 0.85 + excessOverlap.pow(1.40) * 1.25
        }

        // 4. Surface alignment
        val unwantedPct = unwantedSurfacePct(request, m.surfaceBreakdown)
        val preferredPct = preferredSurfacePct(request, m.surfaceBreakdown)
        val unwantedWeight = if (request.surfaceMode == SurfaceMode.STRICT) 1.5 else 0.45
        score -= unwantedPct * unwantedWeight
        score += (preferredPct / 100.0) * 8.0

        // Slight penalty for truly unknown surfaces (encourages well-tagged OSM roads when tied)
        score -= m.surfaceBreakdown.unknown * 0.15

        // 5. Busy road penalty
        if (request.avoidBusyRoads) {
            score -= m.busyRoadPct * 0.65
        }

        // 6. Elevation preference
        val gainPerKm = if (m.distanceKm > 0.5) m.elevationGainM / m.distanceKm else 0.0
        when (request.elevationPreference) {
            ElevationPreference.FLAT -> {
                // Reward very flat routes and penalize climbing above 6 m/km
                score += ((8.0 - gainPerKm).coerceIn(0.0, 8.0)) * 1.0
                val excessGain = (gainPerKm - 6.0).coerceAtLeast(0.0)
                score -= (excessGain * 1.0).coerceAtMost(25.0)
            }
            ElevationPreference.HILLY -> {
                // Reward climbing up to ~25 m/km (capped bonus)
                score += (gainPerKm * 0.55).coerceAtMost(12.0)
            }
            ElevationPreference.ANY -> {
                score += 6.0
            }
        }

        return score.coerceIn(0.0, 100.0)
    }

    /**
     * Edge overlap ratio between two routes (intersection / min(|A|, |B|)).
     */
    fun edgeOverlapRatio(a: Set<Int>, b: Set<Int>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val smaller = if (a.size <= b.size) a else b
        val larger = if (a.size <= b.size) b else a
        var shared = 0
        for (id in smaller) {
            if (id in larger) shared++
        }
        return shared.toDouble() / smaller.size.toDouble()
    }

    /**
     * Picks up to [maxCount] diverse candidates from [scoredCandidates] (already paired with scores),
     * preferring candidates that satisfy STRICT surface rules and are within tolerance.
     */
    fun <T> selectDiverseTopK(
        candidates: List<T>,
        maxCount: Int = 3,
        maxOverlap: Double = MAX_EDGE_OVERLAP_RATIO,
        scoreOf: (T) -> Double,
        withinToleranceOf: (T) -> Boolean,
        strictValidOf: (T) -> Boolean,
        edgeIdsOf: (T) -> Set<Int>
    ): List<T> {
        if (candidates.isEmpty()) return emptyList()

        // Sort priority: strict-valid first, then within-tolerance, then highest score
        val sorted = candidates.sortedWith(
            compareByDescending<T> { strictValidOf(it) }
                .thenByDescending { withinToleranceOf(it) }
                .thenByDescending { scoreOf(it) }
        )

        // If at least one candidate is strict-valid, never mix in strict-violating candidates
        val hasStrictValid = sorted.any { strictValidOf(it) }
        val eligible = if (hasStrictValid) sorted.filter { strictValidOf(it) } else sorted

        // Similarly, if at least one candidate is within tolerance, prefer within-tolerance candidates
        val withinTolPool = eligible.filter { withinToleranceOf(it) }
        val primaryPool = if (withinTolPool.isNotEmpty()) withinTolPool else eligible

        val picked = mutableListOf<T>()
        for (cand in primaryPool) {
            if (picked.size >= maxCount) break
            val candEdges = edgeIdsOf(cand)
            val tooSimilar = picked.any { existing ->
                edgeOverlapRatio(candEdges, edgeIdsOf(existing)) > maxOverlap
            }
            if (!tooSimilar) {
                picked.add(cand)
            }
        }

        // If we had within-tolerance routes (< maxCount) and still have slots, optionally fill
        // with distinct routes from the same tolerance tier (never violate strict or tolerance
        // just to pad out 3 cards if strict/tolerance routes exist, unless overlap threshold is slightly relaxed)
        if (picked.size < maxCount && primaryPool.size > picked.size) {
            for (cand in primaryPool) {
                if (picked.size >= maxCount) break
                if (cand in picked) continue
                val candEdges = edgeIdsOf(cand)
                val tooSimilar = picked.any { existing ->
                    edgeOverlapRatio(candEdges, edgeIdsOf(existing)) > 0.85
                }
                if (!tooSimilar) {
                    picked.add(cand)
                }
            }
        }

        return picked
    }
}
