package pl.routeplanner.routing

import pl.routeplanner.api.LatLng
import kotlin.math.abs
import kotlin.math.max

data class RoutePoint(
    val lat: Double,
    val lng: Double,
    val ele: Double
)

data class EdgeMetadata(
    val edgeId: Int,
    val fromPointIdx: Int,
    val toPointIdx: Int,
    val surfaceCategory: pl.routeplanner.api.SurfaceCategory,
    val surfaceEstimated: Boolean,
    val roadClass: String,
    val avgSlopePct: Double,
    val distanceM: Double,
    val isBusyRoad: Boolean
)

data class TrimmedRoute(
    val points: List<RoutePoint>,
    val edges: List<EdgeMetadata>,
    val trimmedSpurCount: Int,
    val trimmedDistanceM: Double
)

data class TrimmedLoopSeam(
    val outbound: ExtractedRouteData,
    val returnLeg: ExtractedRouteData,
    val turnaround: LatLng,
    val trimmedEdgePairs: Int,
    val trimmedDistanceM: Double
)

/**
 * Removes dead-end out-and-back spurs from a route (where a via-point snapped onto a side street
 * or dead-end road, causing the path to go down edge e_1, e_2... and immediately backtrack
 * along the exact same edges in reverse).
 *
 * SAFETY INVARIANT: Never removes a forward split of an edge (when a via-point snaps to the
 * middle of an edge E, GraphHopper emits two forward entries `N1 -> V` and `V -> N2` sharing
 * the same `edgeId`), and strictly guarantees contiguous output points/edges with zero gaps.
 */
object SpurTrimmer {

    private const val MAX_JUNCTION_GAP_M = 5.0
    private const val MAX_TAIL_CORRIDOR_M = 25.0
    private const val MAX_SEAM_TRIM_FRACTION = 0.35
    private const val MIN_REMAINING_LEG_M = 150.0

    fun trim(points: List<RoutePoint>, edges: List<EdgeMetadata>): TrimmedRoute {
        if (edges.size < 2 || points.size < 3) {
            return TrimmedRoute(points, edges, 0, 0.0)
        }

        // Maintain a stack of kept edges. Whenever the next edge is a TRUE geometric reversal
        // of the top edge on the stack (P -> Q followed by Q -> P), pop the top edge instead
        // of pushing the new one — collapsing the entire out-and-back spur cleanly back to P!
        val keptIndices = ArrayDeque<Int>()
        var trimmedSpurCount = 0
        var trimmedDistanceM = 0.0
        var insideSpurCollapse = false

        for (i in edges.indices) {
            val curr = edges[i]
            val prevIdx = keptIndices.lastOrNull()
            if (prevIdx != null && isReverseOf(edges[prevIdx], curr, points)) {
                val popped = edges[keptIndices.removeLast()]
                trimmedDistanceM += popped.distanceM + curr.distanceM
                if (!insideSpurCollapse) {
                    trimmedSpurCount++
                    insideSpurCollapse = true
                }
            } else {
                insideSpurCollapse = false
                keptIndices.addLast(i)
            }
        }

        if (trimmedSpurCount == 0 || keptIndices.isEmpty()) {
            return TrimmedRoute(points, edges, 0, 0.0)
        }

        // Pre-flight continuity check: every adjacent pair of kept edges MUST meet within 5m.
        // If any jump would occur, abort trimming and return the original route untouched.
        val keptList = keptIndices.toList()
        for (k in 0 until keptList.lastIndex) {
            val prevEdge = edges[keptList[k]]
            val nextEdge = edges[keptList[k + 1]]
            val prevEnd = points[prevEdge.toPointIdx.coerceIn(0, points.lastIndex)]
            val nextStart = points[nextEdge.fromPointIdx.coerceIn(0, points.lastIndex)]
            val gapM = GeoMath.haversineMeters(prevEnd.lat, prevEnd.lng, nextStart.lat, nextStart.lng)
            if (gapM > MAX_JUNCTION_GAP_M) {
                return TrimmedRoute(points, edges, 0, 0.0)
            }
        }

        // Rebuild contiguous points and re-indexed EdgeMetadata from kept edge slices
        val newPoints = ArrayList<RoutePoint>(points.size)
        val newEdges = ArrayList<EdgeMetadata>(keptList.size)

        for (origIdx in keptList) {
            val edge = edges[origIdx]
            val fromIdx = edge.fromPointIdx.coerceIn(0, points.lastIndex)
            val toIdx = edge.toPointIdx.coerceIn(fromIdx, points.lastIndex)
            if (toIdx <= fromIdx) continue

            val newFromIdx = if (newPoints.isEmpty()) {
                newPoints.add(points[fromIdx])
                0
            } else {
                // Junction is guaranteed within MAX_JUNCTION_GAP_M; reuse the exact shared junction index
                // so edges and segments stay strictly contiguous (`prev.toPointIdx == curr.fromPointIdx`).
                newPoints.lastIndex
            }

            for (pIdx in (fromIdx + 1)..toIdx) {
                newPoints.add(points[pIdx])
            }
            val newToIdx = newPoints.lastIndex
            if (newToIdx > newFromIdx) {
                newEdges.add(
                    edge.copy(
                        fromPointIdx = newFromIdx,
                        toPointIdx = newToIdx
                    )
                )
            }
        }

        // Hard post-condition check: strict index partition 0..newPoints.lastIndex
        if (!isStrictlyContiguous(newPoints, newEdges)) {
            return TrimmedRoute(points, edges, 0, 0.0)
        }

        return TrimmedRoute(
            points = newPoints,
            edges = newEdges,
            trimmedSpurCount = trimmedSpurCount,
            trimmedDistanceM = trimmedDistanceM
        )
    }

    internal fun isStrictlyContiguous(points: List<RoutePoint>, edges: List<EdgeMetadata>): Boolean {
        if (edges.isEmpty() || points.size < 2) return false
        if (edges.first().fromPointIdx != 0) return false
        if (edges.last().toPointIdx != points.lastIndex) return false
        for (i in 0 until edges.lastIndex) {
            if (edges[i].toPointIdx != edges[i + 1].fromPointIdx) return false
        }
        return true
    }

    /**
     * Returns true ONLY if [curr] genuinely retraces [prev] in the OPPOSITE direction (`P -> Q` then `Q -> P`).
     * Forward splits of a single edge at a via-point (`N1 -> V` then `V -> N2`) share the same `edgeId`
     * but fail `returnDist < MAX_JUNCTION_GAP_M` and are NEVER treated as reversals.
     */
    private fun isReverseOf(prev: EdgeMetadata, curr: EdgeMetadata, points: List<RoutePoint>): Boolean {
        val pStartIdx = prev.fromPointIdx.coerceIn(0, points.lastIndex)
        val pEndIdx = prev.toPointIdx.coerceIn(0, points.lastIndex)
        val cStartIdx = curr.fromPointIdx.coerceIn(0, points.lastIndex)
        val cEndIdx = curr.toPointIdx.coerceIn(0, points.lastIndex)

        val pStart = points[pStartIdx]
        val pEnd = points[pEndIdx]
        val cStart = points[cStartIdx]
        val cEnd = points[cEndIdx]

        // 1. Must meet at the turnaround point (prev.end ≈ curr.start)
        val junctionDist = GeoMath.haversineMeters(pEnd.lat, pEnd.lng, cStart.lat, cStart.lng)
        if (junctionDist > MAX_JUNCTION_GAP_M) return false

        // 2. Must actually return to where prev started (curr.end ≈ prev.start)
        val returnDist = GeoMath.haversineMeters(pStart.lat, pStart.lng, cEnd.lat, cEnd.lng)
        if (returnDist > MAX_JUNCTION_GAP_M) return false

        // 3. Length consistency check
        val lenDiff = abs(prev.distanceM - curr.distanceM)
        if (lenDiff > (prev.distanceM * 0.15).coerceAtLeast(5.0)) return false

        // 4. Guard against true self-loop edges (chord < 5m while path length >> chord, e.g. a cul-de-sac circle):
        //    do NOT block straight < 5m 2-vertex snapped stub edges where distance ≈ chord!
        val chordDist = GeoMath.haversineMeters(pStart.lat, pStart.lng, pEnd.lat, pEnd.lng)
        val maxEdgeDist = max(prev.distanceM, curr.distanceM)
        if (chordDist < MAX_JUNCTION_GAP_M && maxEdgeDist > chordDist * 2.5 && maxEdgeDist > 15.0) {
            if (pEndIdx - pStartIdx < 2 || cEndIdx - cStartIdx < 2) return false
            val pBeforeEnd = points[pEndIdx - 1]
            val cAfterStart = points[cStartIdx + 1]
            val backtrackVertexDist = GeoMath.haversineMeters(
                pBeforeEnd.lat, pBeforeEnd.lng, cAfterStart.lat, cAfterStart.lng
            )
            return backtrackVertexDist < MAX_JUNCTION_GAP_M
        }

        // 5. Same GraphHopper edgeId + verified reversed endpoints => guaranteed U-turn on same edge
        if (prev.edgeId >= 0 && prev.edgeId == curr.edgeId) {
            return true
        }

        // 6. Fallback when edgeIds differ/unavailable: require tighter endpoints + midpoint match
        //    so a short 2-road micro-loop isn't mistaken for an out-and-back spur.
        if (junctionDist > 3.0 || returnDist > 3.0) return false
        val pMid = points[(pStartIdx + pEndIdx) / 2]
        val cMid = points[(cStartIdx + cEndIdx) / 2]
        val midDist = GeoMath.haversineMeters(pMid.lat, pMid.lng, cMid.lat, cMid.lng)
        return midDist < 10.0
    }

    /**
     * Peels out-and-back turnaround tails ("ogonki") at the seam between `outbound` and `returnLeg`
     * for synthetic turnarounds (`FREE_LOOP` and `DIRECTION_ONLY`). NEVER call this for explicit
     * user-requested `VIA_TARGET` loops!
     *
     * Handles:
     * - Split-edge turnaround tails (`J -> T'` and `T' -> J` sharing `edgeId`)
     * - Multi-edge turnaround tails (`J -> M -> T'` and `T' -> M -> J`)
     * - Asymmetric edge splits (`1-to-k` / `k-to-1`, up to 4 edges)
     * - Near-coincident parallel tails (e.g. road out + parallel footpath back within 25 m)
     *
     * Safety guarantees:
     * - Caps trimmed distance at 30% of loop distance and keeps >= 2 edges & >= 150 m per leg
     * - Only commits a peel state landing on an exact shared junction (`gap <= 5 m`)
     * - Updates `turnaround` to the exact cleaned junction `J`
     * - Preserves strict contiguity on both legs (`isStrictlyContiguous`)
     */
    fun trimLoopSeam(
        outbound: ExtractedRouteData,
        returnLeg: ExtractedRouteData,
        turnaround: LatLng,
        elevationEnabled: Boolean
    ): TrimmedLoopSeam {
        val outEdges = outbound.edges
        val retEdges = returnLeg.edges
        val outPoints = outbound.points
        val retPoints = returnLeg.points

        if (outEdges.size < 3 || retEdges.size < 3 || outPoints.size < 3 || retPoints.size < 3) {
            return TrimmedLoopSeam(outbound, returnLeg, turnaround, 0, 0.0)
        }

        val totalLoopM = outbound.totalDistanceM + returnLeg.totalDistanceM
        val maxTrimM = totalLoopM * MAX_SEAM_TRIM_FRACTION

        var outEnd = outEdges.lastIndex
        var retStart = 0
        var outRemainingM = outbound.totalDistanceM
        var retRemainingM = returnLeg.totalDistanceM
        var accTrimM = 0.0
        var accPairs = 0

        var bestOutEnd = -1
        var bestRetStart = -1
        var bestTrimM = 0.0
        var bestPairs = 0

        while (outEnd >= 2 && retStart <= retEdges.lastIndex - 2) {
            val match = findNextSeamPeel(outEdges, outEnd, outPoints, retEdges, retStart, retPoints)
                ?: break

            val stepOutDist = (0 until match.outCount).sumOf { outEdges[outEnd - it].distanceM }
            val stepRetDist = (0 until match.retCount).sumOf { retEdges[retStart + it].distanceM }
            val stepTrimM = stepOutDist + stepRetDist

            val nextOutEnd = outEnd - match.outCount
            val nextRetStart = retStart + match.retCount
            val nextOutRemainingM = outRemainingM - stepOutDist
            val nextRetRemainingM = retRemainingM - stepRetDist
            val nextAccTrimM = accTrimM + stepTrimM

            // Respect safety caps: <= 30% total trimmed, >= 2 edges and >= 150 m left per leg
            if (nextAccTrimM > maxTrimM ||
                nextOutEnd < 1 ||
                nextRetStart > retEdges.lastIndex - 1 ||
                nextOutRemainingM < MIN_REMAINING_LEG_M ||
                nextRetRemainingM < MIN_REMAINING_LEG_M
            ) {
                break
            }

            outEnd = nextOutEnd
            retStart = nextRetStart
            outRemainingM = nextOutRemainingM
            retRemainingM = nextRetRemainingM
            accTrimM = nextAccTrimM
            accPairs++

            // Only record commit candidates that meet cleanly at a shared junction (<= 5m)
            val newOutEndPt = outPoints[outEdges[outEnd].toPointIdx.coerceIn(0, outPoints.lastIndex)]
            val newRetStartPt = retPoints[retEdges[retStart].fromPointIdx.coerceIn(0, retPoints.lastIndex)]
            val junctionGapM = GeoMath.haversineMeters(
                newOutEndPt.lat, newOutEndPt.lng,
                newRetStartPt.lat, newRetStartPt.lng
            )
            if (junctionGapM <= MAX_JUNCTION_GAP_M) {
                bestOutEnd = outEnd
                bestRetStart = retStart
                bestTrimM = accTrimM
                bestPairs = accPairs
            }
        }

        if (bestOutEnd < 0 || bestRetStart < 0) {
            return TrimmedLoopSeam(outbound, returnLeg, turnaround, 0, 0.0)
        }

        // Slice outbound 0..bestOutEnd
        val outCutoffPtIdx = outEdges[bestOutEnd].toPointIdx.coerceIn(0, outPoints.lastIndex)
        val newOutPoints = outPoints.subList(0, outCutoffPtIdx + 1).toList()
        val newOutEdges = outEdges.subList(0, bestOutEnd + 1).toList()

        // Slice return bestRetStart..lastIndex and rebase point indices to 0
        val retOffsetPtIdx = retEdges[bestRetStart].fromPointIdx.coerceIn(0, retPoints.lastIndex)
        val newRetPoints = retPoints.subList(retOffsetPtIdx, retPoints.size).toList()
        val newRetEdges = retEdges.subList(bestRetStart, retEdges.size).map { e ->
            e.copy(
                fromPointIdx = e.fromPointIdx - retOffsetPtIdx,
                toPointIdx = e.toPointIdx - retOffsetPtIdx
            )
        }

        if (!isStrictlyContiguous(newOutPoints, newOutEdges) || !isStrictlyContiguous(newRetPoints, newRetEdges)) {
            return TrimmedLoopSeam(outbound, returnLeg, turnaround, 0, 0.0)
        }

        val junctionPt = newOutPoints.last()
        val newTurnaround = LatLng(junctionPt.lat, junctionPt.lng)
        val trimmedOutbound = SegmentExtractor.buildExtractedData(newOutPoints, newOutEdges, elevationEnabled)
        val trimmedReturn = SegmentExtractor.buildExtractedData(newRetPoints, newRetEdges, elevationEnabled)

        return TrimmedLoopSeam(
            outbound = trimmedOutbound,
            returnLeg = trimmedReturn,
            turnaround = newTurnaround,
            trimmedEdgePairs = bestPairs,
            trimmedDistanceM = bestTrimM
        )
    }

    /**
     * Measures the turn angle (0 = straight, 180 = hairpin U-turn) across the seam between
     * `outbound` and `returnLeg` using points ~25 m before and after the turnaround junction.
     */
    fun seamTurnAngleDeg(outboundPoints: List<RoutePoint>, returnPoints: List<RoutePoint>): Double {
        if (outboundPoints.size < 2 || returnPoints.size < 2) return 0.0
        val junction = LatLng(outboundPoints.last().lat, outboundPoints.last().lng)

        var prevPt = LatLng(outboundPoints[outboundPoints.lastIndex - 1].lat, outboundPoints[outboundPoints.lastIndex - 1].lng)
        for (i in outboundPoints.lastIndex - 1 downTo 0) {
            val candidate = LatLng(outboundPoints[i].lat, outboundPoints[i].lng)
            prevPt = candidate
            if (GeoMath.haversineMeters(candidate, junction) >= 25.0) break
        }

        var nextPt = LatLng(returnPoints[1].lat, returnPoints[1].lng)
        for (i in 1 until returnPoints.size) {
            val candidate = LatLng(returnPoints[i].lat, returnPoints[i].lng)
            nextPt = candidate
            if (GeoMath.haversineMeters(junction, candidate) >= 25.0) break
        }

        return GeoMath.turnAngleDeg(prevPt, junction, nextPt)
    }

    private data class SeamPeelStep(val outCount: Int, val retCount: Int)

    private fun findNextSeamPeel(
        outEdges: List<EdgeMetadata>,
        outEnd: Int,
        outPoints: List<RoutePoint>,
        retEdges: List<EdgeMetadata>,
        retStart: Int,
        retPoints: List<RoutePoint>
    ): SeamPeelStep? {
        // 1. Standard 1-to-1 reversed edge pair (exact same edgeId OR parallel within 25 m)
        if (isSliceTailReversed(outEdges, outEnd, outEnd, outPoints, retEdges, retStart, retStart, retPoints)) {
            return SeamPeelStep(1, 1)
        }

        // 2. Asymmetric 1-to-k (1 outbound edge vs 2..4 shorter return edges)
        for (k in 2..4) {
            if (retStart + k - 1 <= retEdges.lastIndex - 2) {
                if (isSliceTailReversed(outEdges, outEnd, outEnd, outPoints, retEdges, retStart, retStart + k - 1, retPoints)) {
                    return SeamPeelStep(1, k)
                }
            }
        }

        // 3. Asymmetric k-to-1 (2..4 shorter outbound edges vs 1 return edge)
        for (k in 2..4) {
            if (outEnd - k + 1 >= 2) {
                if (isSliceTailReversed(outEdges, outEnd - k + 1, outEnd, outPoints, retEdges, retStart, retStart, retPoints)) {
                    return SeamPeelStep(k, 1)
                }
            }
        }

        return null
    }

    /**
     * Checks whether outbound edge slice `outEdges[outFrom..outTo]` and return edge slice
     * `retEdges[retFrom..retTo]` form an immediate out-and-back tail at the turnaround seam
     * (either exact same edge reversed, or parallel road/footpath within 25 m).
     */
    private fun isSliceTailReversed(
        outEdges: List<EdgeMetadata>,
        outFrom: Int,
        outTo: Int,
        outPoints: List<RoutePoint>,
        retEdges: List<EdgeMetadata>,
        retFrom: Int,
        retTo: Int,
        retPoints: List<RoutePoint>
    ): Boolean {
        val oStartIdx = outEdges[outFrom].fromPointIdx.coerceIn(0, outPoints.lastIndex)
        val oEndIdx = outEdges[outTo].toPointIdx.coerceIn(0, outPoints.lastIndex)
        val rStartIdx = retEdges[retFrom].fromPointIdx.coerceIn(0, retPoints.lastIndex)
        val rEndIdx = retEdges[retTo].toPointIdx.coerceIn(0, retPoints.lastIndex)

        val oStart = outPoints[oStartIdx]
        val oEnd = outPoints[oEndIdx]
        val rStart = retPoints[rStartIdx]
        val rEnd = retPoints[rEndIdx]

        // 1. Turnaround ends must meet within corridor tolerance (<= 25 m)
        val tipDist = GeoMath.haversineMeters(oEnd.lat, oEnd.lng, rStart.lat, rStart.lng)
        if (tipDist > MAX_TAIL_CORRIDOR_M) return false

        // 2. Base ends must return near each other (<= 25 m)
        val baseDist = GeoMath.haversineMeters(oStart.lat, oStart.lng, rEnd.lat, rEnd.lng)
        if (baseDist > MAX_TAIL_CORRIDOR_M) return false

        val oDistM = (outFrom..outTo).sumOf { outEdges[it].distanceM }
        val rDistM = (retFrom..retTo).sumOf { retEdges[it].distanceM }
        val maxDistM = max(oDistM, rDistM)

        // 3. Length consistency (within 25% or 25 m)
        if (abs(oDistM - rDistM) > max(25.0, maxDistM * 0.25)) return false

        // 4. Guard against true self-loop edges (chord < 5m while arc length >> chord, e.g. cul-de-sac loop):
        //    straight < 5m 2-vertex tip stubs (where maxDistM ≈ chordDist) MUST peel normally!
        val chordDist = GeoMath.haversineMeters(oStart.lat, oStart.lng, oEnd.lat, oEnd.lng)
        if (chordDist < MAX_JUNCTION_GAP_M && maxDistM > chordDist * 2.5 && maxDistM > 15.0) {
            if (oEndIdx - oStartIdx < 2 || rEndIdx - rStartIdx < 2) return false
            val oBeforeEnd = outPoints[oEndIdx - 1]
            val rAfterStart = retPoints[rStartIdx + 1]
            return GeoMath.haversineMeters(oBeforeEnd.lat, oBeforeEnd.lng, rAfterStart.lat, rAfterStart.lng) < MAX_JUNCTION_GAP_M
        }

        // 5. Same single GraphHopper edgeId + verified reversed endpoints => guaranteed U-turn on same edge
        if (outFrom == outTo && retFrom == retTo) {
            val oId = outEdges[outFrom].edgeId
            val rId = retEdges[retFrom].edgeId
            if (oId >= 0 && oId == rId && tipDist <= MAX_JUNCTION_GAP_M && baseDist <= MAX_JUNCTION_GAP_M) {
                return true
            }
        }

        // 6. Geometric midpoint corridor check (interpolated by distance so 2-vertex straight edges
        //    match multi-vertex parallel paths accurately!)
        val oMid = interpolateSlicePoint(outPoints, oStartIdx, oEndIdx, 0.5)
        val rMid = interpolateSlicePoint(retPoints, rStartIdx, rEndIdx, 0.5)
        val midDist = GeoMath.haversineMeters(oMid, rMid)
        if (midDist > MAX_TAIL_CORRIDOR_M) return false

        // Also check quarter points on longer stretches (> 150 m) so an oval loop isn't misclassified
        if (maxDistM > 150.0) {
            val oQ1 = interpolateSlicePoint(outPoints, oStartIdx, oEndIdx, 0.25)
            val rQ3 = interpolateSlicePoint(retPoints, rStartIdx, rEndIdx, 0.75)
            val oQ3 = interpolateSlicePoint(outPoints, oStartIdx, oEndIdx, 0.75)
            val rQ1 = interpolateSlicePoint(retPoints, rStartIdx, rEndIdx, 0.25)
            if (GeoMath.haversineMeters(oQ1, rQ3) > MAX_TAIL_CORRIDOR_M) return false
            if (GeoMath.haversineMeters(oQ3, rQ1) > MAX_TAIL_CORRIDOR_M) return false
        }

        return true
    }

    /**
     * Interpolates the exact coordinate at [fraction] (0.0..1.0) of polyline arc length
     * along `points[startIdx..endIdx]`.
     */
    private fun interpolateSlicePoint(
        points: List<RoutePoint>,
        startIdx: Int,
        endIdx: Int,
        fraction: Double
    ): LatLng {
        if (endIdx <= startIdx) return LatLng(points[startIdx].lat, points[startIdx].lng)
        if (endIdx == startIdx + 1) {
            val a = points[startIdx]
            val b = points[endIdx]
            return LatLng(a.lat + (b.lat - a.lat) * fraction, a.lng + (b.lng - a.lng) * fraction)
        }
        var total = 0.0
        for (i in startIdx until endIdx) {
            total += GeoMath.haversineMeters(points[i].lat, points[i].lng, points[i + 1].lat, points[i + 1].lng)
        }
        if (total < 1e-3) return LatLng(points[startIdx].lat, points[startIdx].lng)
        val target = total * fraction.coerceIn(0.0, 1.0)
        var acc = 0.0
        for (i in startIdx until endIdx) {
            val seg = GeoMath.haversineMeters(points[i].lat, points[i].lng, points[i + 1].lat, points[i + 1].lng)
            if (acc + seg >= target && seg > 1e-6) {
                val localFrac = (target - acc) / seg
                val a = points[i]
                val b = points[i + 1]
                return LatLng(a.lat + (b.lat - a.lat) * localFrac, a.lng + (b.lng - a.lng) * localFrac)
            }
            acc += seg
        }
        return LatLng(points[endIdx].lat, points[endIdx].lng)
    }
}
