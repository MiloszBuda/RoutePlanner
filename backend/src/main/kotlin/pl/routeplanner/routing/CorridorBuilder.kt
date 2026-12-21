package pl.routeplanner.routing

import com.graphhopper.storage.BaseGraph
import com.graphhopper.storage.index.LocationIndex
import com.graphhopper.util.FetchMode
import com.graphhopper.util.shapes.BBox as GhBBox
import pl.routeplanner.api.LatLng
import java.util.BitSet
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Builds the 40 m spatial penalized edge [BitSet] around an outbound loop leg (with adaptive
 * start/turnaround exemption radius) and computes the honest `overlapPct` metric (0..100%).
 */
object CorridorBuilder {

    const val DEFAULT_CORRIDOR_RADIUS_M = 40.0
    const val DEFAULT_SAMPLE_STEP_M = 25.0
    const val JUNCTION_EXEMPT_RADIUS_M = 40.0
    const val HIGH_OVERLAP_WARNING_PCT = 15.0

    /**
     * Adaptive exemption radius around Start and Turnaround so short 3–5 km runs don't
     * exempt half the loop while 20+ km bike rides have a comfortable 500 m exit/entry zone.
     */
    fun adaptiveExemptRadiusM(lengthKm: Double): Double =
        min(500.0, max(100.0, 0.08 * lengthKm * 1000.0))

    /**
     * Samples points along a polyline at intervals of at most [stepM] meters.
     */
    fun samplePolyline(points: List<RoutePoint>, stepM: Double = DEFAULT_SAMPLE_STEP_M): List<LatLng> {
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) return listOf(LatLng(points[0].lat, points[0].lng))

        val out = ArrayList<LatLng>(points.size)
        out.add(LatLng(points[0].lat, points[0].lng))
        var carry = 0.0

        for (i in 1 until points.size) {
            val p0 = points[i - 1]
            val p1 = points[i]
            val segLen = GeoMath.haversineMeters(p0.lat, p0.lng, p1.lat, p1.lng)
            if (segLen < 0.5) continue

            var dist = stepM - carry
            while (dist <= segLen) {
                val frac = dist / segLen
                out.add(
                    LatLng(
                        lat = p0.lat + (p1.lat - p0.lat) * frac,
                        lng = p0.lng + (p1.lng - p0.lng) * frac
                    )
                )
                dist += stepM
            }
            carry = segLen - (dist - stepM)
        }
        val last = points.last()
        out.add(LatLng(last.lat, last.lng))
        return out
    }

    /**
     * Builds an O(1)-lookup [BitSet] of all GraphHopper base edge IDs belonging to or passing
     * within [corridorRadiusM] (default 40 m) of the non-exempt portion of the outbound leg.
     *
     * Edges within [exemptRadiusM] of [start] or [turnaround] are NOT penalized so the
     * return leg can cleanly enter/exit the start and turnaround neighborhoods.
     */
    fun buildPenalizedBitSet(
        baseGraph: BaseGraph,
        locationIndex: LocationIndex,
        outboundPoints: List<RoutePoint>,
        outboundEdges: List<EdgeMetadata>,
        start: LatLng,
        turnaround: LatLng,
        exemptRadiusM: Double,
        corridorRadiusM: Double = DEFAULT_CORRIDOR_RADIUS_M
    ): BitSet {
        val bitSet = BitSet(baseGraph.edges.coerceAtLeast(1024))
        if (outboundPoints.size < 2) return bitSet

        // 1. Mark exact outbound edges outside the exempt zones
        for (edge in outboundEdges) {
            if (edge.edgeId < 0) continue
            val midIdx = ((edge.fromPointIdx + edge.toPointIdx) / 2).coerceIn(0, outboundPoints.lastIndex)
            val midPt = outboundPoints[midIdx]
            if (!isInsideExemptZone(midPt.lat, midPt.lng, start, turnaround, exemptRadiusM)) {
                bitSet.set(edge.edgeId)
            }
        }

        // 2. Sample non-exempt outbound points every ~25 m and query parallel/nearby edges within 40 m
        val sampled = samplePolyline(outboundPoints, DEFAULT_SAMPLE_STEP_M).filter { pt ->
            !isInsideExemptZone(pt.lat, pt.lng, start, turnaround, exemptRadiusM)
        }
        if (sampled.isEmpty()) return bitSet

        val radiusSq = corridorRadiusM * corridorRadiusM
        val cosLat = cos(Math.toRadians(start.lat)).coerceAtLeast(0.05)
        val padLat = (corridorRadiusM + 8.0) / 111_320.0
        val padLng = (corridorRadiusM + 8.0) / (111_320.0 * cosLat)

        // Chunk sampled points (~10 points ≈ 250 m per spatial query) to keep LocationIndex calls minimal
        val chunkSize = 10
        val chunkXY = ArrayList<GeoMath.LocalXY>(chunkSize)

        var idx = 0
        while (idx < sampled.size) {
            val end = min(idx + chunkSize, sampled.size)
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLng = Double.POSITIVE_INFINITY
            var maxLng = Double.NEGATIVE_INFINITY

            chunkXY.clear()
            for (k in idx until end) {
                val p = sampled[k]
                if (p.lat < minLat) minLat = p.lat
                if (p.lat > maxLat) maxLat = p.lat
                if (p.lng < minLng) minLng = p.lng
                if (p.lng > maxLng) maxLng = p.lng
                chunkXY.add(GeoMath.toLocalXY(start, p))
            }

            val queryBox = GhBBox(minLng - padLng, maxLng + padLng, minLat - padLat, maxLat + padLat)
            locationIndex.query(queryBox, LocationIndex.Visitor { edgeId ->
                if (edgeId < 0 || bitSet.get(edgeId)) return@Visitor
                val edgeState = baseGraph.getEdgeIteratorState(edgeId, Integer.MIN_VALUE) ?: return@Visitor
                val geom = edgeState.fetchWayGeometry(FetchMode.ALL)
                val n = geom.size()
                if (n < 2) return@Visitor

                // Check midpoint exemption first
                val midG = n / 2
                if (isInsideExemptZone(geom.getLat(midG), geom.getLon(midG), start, turnaround, exemptRadiusM)) {
                    return@Visitor
                }

                // Check if any segment of this graph edge passes within corridorRadiusM of any point in chunk
                var prevXY = GeoMath.toLocalXY(start, LatLng(geom.getLat(0), geom.getLon(0)))
                for (g in 1 until n) {
                    val currXY = GeoMath.toLocalXY(start, LatLng(geom.getLat(g), geom.getLon(g)))
                    for (cPt in chunkXY) {
                        val dSq = GeoMath.pointToSegmentDistSq(cPt.x, cPt.y, prevXY.x, prevXY.y, currXY.x, currXY.y)
                        if (dSq <= radiusSq) {
                            bitSet.set(edgeId)
                            return@Visitor
                        }
                    }
                    prevXY = currXY
                }
            })

            idx = end
        }

        return bitSet
    }

    /**
     * Computes honest symmetric overlap percentage on the intuitive `0..100%` scale:
     * - `0%` = completely disjoint loop (no repeated road outside 40 m start/turnaround junction touches)
     * - `100%` = identical out-and-back (every road repeated in reverse)
     *
     * Counts BOTH exact shared `edgeId` AND parallel roads/sidewalks within [corridorRadiusM] (40 m).
     * Excludes only tiny [junctionExemptM] (40 m) junction touches right at [start] and [turnaround].
     */
    fun computeOverlapPct(
        outboundPoints: List<RoutePoint>,
        outboundEdges: List<EdgeMetadata>,
        returnPoints: List<RoutePoint>,
        returnEdges: List<EdgeMetadata>,
        start: LatLng,
        turnaround: LatLng,
        corridorRadiusM: Double = DEFAULT_CORRIDOR_RADIUS_M,
        junctionExemptM: Double = JUNCTION_EXEMPT_RADIUS_M
    ): Double {
        val outDist = outboundEdges.sumOf { it.distanceM }
        val retDist = returnEdges.sumOf { it.distanceM }
        val totalDist = outDist + retDist
        if (totalDist <= 1.0) return 0.0

        val outEdgeIds = outboundEdges.map { it.edgeId }.filter { it >= 0 }.toHashSet()
        val retEdgeIds = returnEdges.map { it.edgeId }.filter { it >= 0 }.toHashSet()

        val outGrid = buildSpatialGrid(outboundPoints, start, turnaround, junctionExemptM, cellSizeM = corridorRadiusM)
        val retGrid = buildSpatialGrid(returnPoints, start, turnaround, junctionExemptM, cellSizeM = corridorRadiusM)

        val (outRepeatedM, outEligibleM) = measureLegOverlapAndEligibleM(
            legPoints = outboundPoints,
            legEdges = outboundEdges,
            otherEdgeIds = retEdgeIds,
            otherGrid = retGrid,
            start = start,
            turnaround = turnaround,
            corridorRadiusM = corridorRadiusM,
            junctionExemptM = junctionExemptM
        )
        val (retRepeatedM, retEligibleM) = measureLegOverlapAndEligibleM(
            legPoints = returnPoints,
            legEdges = returnEdges,
            otherEdgeIds = outEdgeIds,
            otherGrid = outGrid,
            start = start,
            turnaround = turnaround,
            corridorRadiusM = corridorRadiusM,
            junctionExemptM = junctionExemptM
        )

        // Exclude the tiny <=40m start/turnaround junction length from denominator so a pure
        // out-and-back reports ~100% rather than artificially lower on short runs.
        val eligibleDist = (outEligibleM + retEligibleM).coerceAtLeast(1.0)
        return (((outRepeatedM + retRepeatedM) / eligibleDist) * 100.0).coerceIn(0.0, 100.0)
    }

    /**
     * Evaluates overlap and non-exempt eligible length at ~25 m sub-segment resolution along
     * every edge so 2-vertex / long straight rural edges are measured proportionally instead of
     * being all-or-nothing at a single vertex index.
     */
    private fun measureLegOverlapAndEligibleM(
        legPoints: List<RoutePoint>,
        legEdges: List<EdgeMetadata>,
        otherEdgeIds: Set<Int>,
        otherGrid: SpatialPointGrid,
        start: LatLng,
        turnaround: LatLng,
        corridorRadiusM: Double,
        junctionExemptM: Double
    ): Pair<Double, Double> {
        val radiusSq = corridorRadiusM * corridorRadiusM
        val sampleStepM = DEFAULT_SAMPLE_STEP_M
        var repeatedM = 0.0
        var eligibleM = 0.0

        for (edge in legEdges) {
            val fromIdx = edge.fromPointIdx.coerceIn(0, legPoints.lastIndex)
            val toIdx = edge.toPointIdx.coerceIn(fromIdx, legPoints.lastIndex)
            if (toIdx <= fromIdx) continue

            val sharedEdgeId = edge.edgeId >= 0 && edge.edgeId in otherEdgeIds
            var geomLen = 0.0
            for (i in fromIdx until toIdx) {
                val p0 = legPoints[i]
                val p1 = legPoints[i + 1]
                geomLen += GeoMath.haversineMeters(p0.lat, p0.lng, p1.lat, p1.lng)
            }
            // Scale micro-segment lengths to match edge.distanceM precisely
            val scale = if (geomLen > 1e-3) edge.distanceM / geomLen else 0.0

            for (i in fromIdx until toIdx) {
                val p0 = legPoints[i]
                val p1 = legPoints[i + 1]
                val segLen = GeoMath.haversineMeters(p0.lat, p0.lng, p1.lat, p1.lng)
                if (segLen < 1e-3) continue

                val chunks = ceil(segLen / sampleStepM).toInt().coerceAtLeast(1)
                val chunkWeightM = (segLen / chunks) * scale
                for (c in 0 until chunks) {
                    val midFrac = (c + 0.5) / chunks
                    val mLat = p0.lat + (p1.lat - p0.lat) * midFrac
                    val mLng = p0.lng + (p1.lng - p0.lng) * midFrac

                    if (isInsideExemptZone(mLat, mLng, start, turnaround, junctionExemptM)) continue
                    eligibleM += chunkWeightM

                    if (sharedEdgeId) {
                        repeatedM += chunkWeightM
                    } else {
                        val mXY = GeoMath.toLocalXY(start, LatLng(mLat, mLng))
                        if (otherGrid.hasPointWithinSq(mXY.x, mXY.y, radiusSq)) {
                            repeatedM += chunkWeightM
                        }
                    }
                }
            }
        }
        return repeatedM to eligibleM
    }

    private fun isInsideExemptZone(
        lat: Double,
        lng: Double,
        start: LatLng,
        turnaround: LatLng,
        exemptRadiusM: Double
    ): Boolean {
        return GeoMath.haversineMeters(lat, lng, start.lat, start.lng) <= exemptRadiusM ||
            GeoMath.haversineMeters(lat, lng, turnaround.lat, turnaround.lng) <= exemptRadiusM
    }

    private fun buildSpatialGrid(
        points: List<RoutePoint>,
        start: LatLng,
        turnaround: LatLng,
        junctionExemptM: Double,
        cellSizeM: Double
    ): SpatialPointGrid {
        val grid = SpatialPointGrid(cellSizeM)
        val sampled = samplePolyline(points, stepM = 20.0)
        for (pt in sampled) {
            if (isInsideExemptZone(pt.lat, pt.lng, start, turnaround, junctionExemptM)) continue
            val xy = GeoMath.toLocalXY(start, pt)
            grid.add(xy.x, xy.y)
        }
        return grid
    }

    private class SpatialPointGrid(private val cellSize: Double) {
        private val cells = HashMap<Long, MutableList<GeoMath.LocalXY>>()

        fun add(x: Double, y: Double) {
            val key = cellKey(cellCoord(x), cellCoord(y))
            cells.computeIfAbsent(key) { ArrayList(4) }.add(GeoMath.LocalXY(x, y))
        }

        fun hasPointWithinSq(x: Double, y: Double, radiusSq: Double): Boolean {
            val cx = cellCoord(x)
            val cy = cellCoord(y)
            for (dx in -1..1) {
                for (dy in -1..1) {
                    val bucket = cells[cellKey(cx + dx, cy + dy)] ?: continue
                    for (pt in bucket) {
                        val ex = pt.x - x
                        val ey = pt.y - y
                        if (ex * ex + ey * ey <= radiusSq) return true
                    }
                }
            }
            return false
        }

        private fun cellCoord(v: Double): Int = floor(v / cellSize).toInt()
        private fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFF_FFFFL)
    }
}
