package pl.routeplanner.routing

import kotlin.math.abs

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

        // 4. Guard against self-loop edges where pStart ≈ pEnd: verify immediate backtracking vertex matches
        val chordDist = GeoMath.haversineMeters(pStart.lat, pStart.lng, pEnd.lat, pEnd.lng)
        if (chordDist < MAX_JUNCTION_GAP_M) {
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
}
