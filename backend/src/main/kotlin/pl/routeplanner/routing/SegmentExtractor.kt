package pl.routeplanner.routing

import com.graphhopper.ResponsePath
import com.graphhopper.util.Parameters
import com.graphhopper.util.details.PathDetail
import pl.routeplanner.api.*
import kotlin.math.abs
import kotlin.math.roundToInt

data class ExtractedRouteData(
    val points: List<RoutePoint>,
    val edges: List<EdgeMetadata>,
    val segments: List<RouteSegment>,
    val surfaceBreakdown: SurfaceBreakdown,
    val totalDistanceM: Double,
    val elevationGainM: Int,
    val elevationLossM: Int,
    val busyRoadPct: Double,
    val edgeIds: Set<Int>
)

/**
 * Extracts per-edge metadata from a GraphHopper [ResponsePath], trims dead-end spurs via
 * [SpurTrimmer], groups contiguous edges with matching attributes into [RouteSegment]s,
 * and computes accurate distance, elevation gain/loss, and [SurfaceBreakdown].
 */
object SegmentExtractor {

    fun extractAndTrim(
        path: ResponsePath,
        activity: ActivityType,
        elevationEnabled: Boolean
    ): ExtractedRouteData {
        val rawPoints = extractPoints(path, elevationEnabled)
        val rawEdges = extractEdgeMetadata(path, rawPoints, activity)

        // Trim immediate dead-end spurs (out-and-back U-turns)
        val trimmed = SpurTrimmer.trim(rawPoints, rawEdges)
        return buildExtractedData(trimmed.points, trimmed.edges, elevationEnabled)
    }

    fun buildExtractedData(
        points: List<RoutePoint>,
        edges: List<EdgeMetadata>,
        elevationEnabled: Boolean
    ): ExtractedRouteData {
        val totalDistanceM = if (edges.isNotEmpty()) {
            edges.sumOf { it.distanceM }
        } else {
            computePolylineDistanceM(points)
        }

        val (gainM, lossM) = if (elevationEnabled) {
            computeElevationGainLoss(points)
        } else {
            0 to 0
        }

        val segments = groupContiguousSegments(edges)
        val breakdown = computeSurfaceBreakdown(edges, totalDistanceM)
        val busyMeters = edges.filter { it.isBusyRoad }.sumOf { it.distanceM }
        val busyRoadPct = if (totalDistanceM > 0.0) (busyMeters / totalDistanceM) * 100.0 else 0.0
        val edgeIds = edges.map { it.edgeId }.filter { it >= 0 }.toSet()

        return ExtractedRouteData(
            points = points,
            edges = edges,
            segments = segments,
            surfaceBreakdown = breakdown,
            totalDistanceM = totalDistanceM,
            elevationGainM = gainM,
            elevationLossM = lossM,
            busyRoadPct = busyRoadPct,
            edgeIds = edgeIds
        )
    }

    /**
     * Merges an independently-trimmed outbound leg (`Start -> Turnaround`) and return leg
     * (`Turnaround -> Start`) into a single continuous loop with strictly contiguous points
     * and segments (`seg[0].fromIdx == 0`, `seg[i].toIdx == seg[i+1].fromIdx`,
     * `seg.last().toIdx == points.lastIndex`).
     */
    fun mergeLoopLegs(
        outbound: ExtractedRouteData,
        returnLeg: ExtractedRouteData,
        elevationEnabled: Boolean
    ): ExtractedRouteData {
        require(outbound.points.size >= 2 && returnLeg.points.size >= 2) {
            "Both outbound and return legs must have at least 2 points"
        }

        val mergedPoints = ArrayList<RoutePoint>(outbound.points.size + returnLeg.points.size)
        val mergedEdges = ArrayList<EdgeMetadata>(outbound.edges.size + returnLeg.edges.size + 1)

        mergedPoints.addAll(outbound.points)
        mergedEdges.addAll(outbound.edges)

        val outLast = outbound.points.last()
        val retFirst = returnLeg.points.first()
        val junctionGapM = GeoMath.haversineMeters(outLast.lat, outLast.lng, retFirst.lat, retFirst.lng)

        val idxOffset: Int
        if (junctionGapM <= 2.0) {
            // Exact shared turnaround vertex: reuse outbound's last point index
            idxOffset = mergedPoints.lastIndex
            for (i in 1 until returnLeg.points.size) {
                mergedPoints.add(returnLeg.points[i])
            }
        } else {
            // Tiny snap offset at turnaround: bridge with explicit connector edge so segments never gap
            val connectorFrom = mergedPoints.lastIndex
            mergedPoints.add(retFirst)
            val connectorTo = mergedPoints.lastIndex
            val fallbackEdge = returnLeg.edges.firstOrNull() ?: outbound.edges.lastOrNull()
            mergedEdges.add(
                EdgeMetadata(
                    edgeId = -1,
                    fromPointIdx = connectorFrom,
                    toPointIdx = connectorTo,
                    surfaceCategory = fallbackEdge?.surfaceCategory ?: SurfaceCategory.UNKNOWN,
                    surfaceEstimated = true,
                    roadClass = fallbackEdge?.roadClass ?: "OTHER",
                    avgSlopePct = 0.0,
                    distanceM = junctionGapM,
                    isBusyRoad = fallbackEdge?.isBusyRoad ?: false
                )
            )
            idxOffset = connectorTo
            for (i in 1 until returnLeg.points.size) {
                mergedPoints.add(returnLeg.points[i])
            }
        }

        for (e in returnLeg.edges) {
            mergedEdges.add(
                e.copy(
                    fromPointIdx = e.fromPointIdx + idxOffset,
                    toPointIdx = e.toPointIdx + idxOffset
                )
            )
        }

        val totalDistanceM = mergedEdges.sumOf { it.distanceM }
        val (gainM, lossM) = if (elevationEnabled) {
            computeElevationGainLoss(mergedPoints)
        } else {
            0 to 0
        }
        val segments = groupContiguousSegments(mergedEdges)
        val breakdown = computeSurfaceBreakdown(mergedEdges, totalDistanceM)
        val busyMeters = mergedEdges.filter { it.isBusyRoad }.sumOf { it.distanceM }
        val busyRoadPct = if (totalDistanceM > 0.0) (busyMeters / totalDistanceM) * 100.0 else 0.0
        val edgeIds = mergedEdges.map { it.edgeId }.filter { it >= 0 }.toSet()

        return ExtractedRouteData(
            points = mergedPoints,
            edges = mergedEdges,
            segments = segments,
            surfaceBreakdown = breakdown,
            totalDistanceM = totalDistanceM,
            elevationGainM = gainM,
            elevationLossM = lossM,
            busyRoadPct = busyRoadPct,
            edgeIds = edgeIds
        )
    }

    internal fun extractPoints(path: ResponsePath, elevationEnabled: Boolean): List<RoutePoint> {
        val pts = path.points
        val is3D = elevationEnabled && pts.is3D
        val size = pts.size()
        val list = ArrayList<RoutePoint>(size)

        // Pre-scan first finite elevation so leading DEM NaN voids don't create 0.0 m sea-level cliffs
        var lastValidEle = 0.0
        if (is3D) {
            for (i in 0 until size) {
                val raw = pts.getEle(i)
                if (raw.isFinite()) {
                    lastValidEle = round1(raw)
                    break
                }
            }
        }

        for (i in 0 until size) {
            val ele = if (is3D) {
                val raw = pts.getEle(i)
                if (raw.isFinite()) {
                    lastValidEle = round1(raw)
                    lastValidEle
                } else {
                    lastValidEle
                }
            } else {
                0.0
            }
            list.add(RoutePoint(lat = pts.getLat(i), lng = pts.getLon(i), ele = ele))
        }
        return list
    }

    private fun extractEdgeMetadata(
        path: ResponsePath,
        points: List<RoutePoint>,
        activity: ActivityType
    ): List<EdgeMetadata> {
        val details = path.pathDetails
        val edgeIdDetails = details[Parameters.Details.EDGE_ID]
        val distDetails = details[Parameters.Details.DISTANCE]
        val surfaceDetails = details["surface"]
        val roadClassDetails = details["road_class"]
        val trackTypeDetails = details["track_type"]
        val maxSpeedDetails = details["max_speed"]
        val slopeDetails = details["average_slope"]
        val bikeNetDetails = details["bike_network"]
        val footNetDetails = details["foot_network"]

        val isFoot = activity == ActivityType.RUN || activity == ActivityType.WALK

        // Primary driver is edge_id details (one entry per traversed graph edge)
        if (!edgeIdDetails.isNullOrEmpty()) {
            val surfaceLookup = DetailCursor(surfaceDetails)
            val roadClassLookup = DetailCursor(roadClassDetails)
            val trackTypeLookup = DetailCursor(trackTypeDetails)
            val maxSpeedLookup = DetailCursor(maxSpeedDetails)
            val slopeLookup = DetailCursor(slopeDetails)
            val distLookup = DetailCursor(distDetails)
            val bikeNetLookup = DetailCursor(bikeNetDetails)
            val footNetLookup = DetailCursor(footNetDetails)

            val result = ArrayList<EdgeMetadata>(edgeIdDetails.size)
            for (edgeDetail in edgeIdDetails) {
                val fromIdx = edgeDetail.first.coerceIn(0, (points.size - 1).coerceAtLeast(0))
                val toIdx = edgeDetail.last.coerceIn(fromIdx, (points.size - 1).coerceAtLeast(0))
                if (toIdx <= fromIdx) continue

                val edgeId = (edgeDetail.value as? Number)?.toInt() ?: -1
                val surfaceStr = surfaceLookup.valueAt(fromIdx)?.toString()
                val roadClassStr = (roadClassLookup.valueAt(fromIdx)?.toString() ?: "OTHER").uppercase()
                val trackTypeStr = trackTypeLookup.valueAt(fromIdx)?.toString()
                val maxSpeed = (maxSpeedLookup.valueAt(fromIdx) as? Number)?.toDouble() ?: 0.0
                val slope = (slopeLookup.valueAt(fromIdx) as? Number)?.toDouble() ?: computeSlopePct(points, fromIdx, toIdx)
                val distM = (distLookup.valueAtExact(fromIdx, toIdx) as? Number)?.toDouble()
                    ?: computeSliceDistanceM(points, fromIdx, toIdx)

                val netStr = if (isFoot) {
                    footNetLookup.valueAt(fromIdx)?.toString()
                } else {
                    bikeNetLookup.valueAt(fromIdx)?.toString()
                }
                val onNetwork = !netStr.isNullOrBlank() && !netStr.equals("missing", ignoreCase = true)

                val isBusy = !onNetwork && (
                    roadClassStr == "PRIMARY" ||
                        (roadClassStr == "SECONDARY" && maxSpeed >= 70.0) ||
                        roadClassStr == "MOTORWAY" ||
                        roadClassStr == "TRUNK"
                    )

                val classified = SurfaceClassifier.classify(surfaceStr, roadClassStr, trackTypeStr)

                result.add(
                    EdgeMetadata(
                        edgeId = edgeId,
                        fromPointIdx = fromIdx,
                        toPointIdx = toIdx,
                        surfaceCategory = classified.category,
                        surfaceEstimated = classified.estimated,
                        roadClass = roadClassStr,
                        avgSlopePct = round1(slope),
                        distanceM = distM,
                        isBusyRoad = isBusy
                    )
                )
            }
            return result
        }

        // Fallback if path details were unavailable: single synthetic edge
        if (points.size < 2) return emptyList()
        val totalDist = computePolylineDistanceM(points)
        return listOf(
            EdgeMetadata(
                edgeId = -1,
                fromPointIdx = 0,
                toPointIdx = points.lastIndex,
                surfaceCategory = SurfaceCategory.UNKNOWN,
                surfaceEstimated = true,
                roadClass = "OTHER",
                avgSlopePct = 0.0,
                distanceM = totalDist,
                isBusyRoad = false
            )
        )
    }

    internal fun groupContiguousSegments(edges: List<EdgeMetadata>): List<RouteSegment> {
        if (edges.isEmpty()) return emptyList()
        val segments = ArrayList<RouteSegment>()

        var segFrom = edges[0].fromPointIdx
        var segTo = edges[0].toPointIdx
        var segCategory = edges[0].surfaceCategory
        var segEstimated = edges[0].surfaceEstimated
        var segRoadClass = edges[0].roadClass
        var segDistM = edges[0].distanceM
        var weightedSlopeSum = edges[0].avgSlopePct * edges[0].distanceM

        for (i in 1 until edges.size) {
            val e = edges[i]
            val sameGroup = e.surfaceCategory == segCategory &&
                e.surfaceEstimated == segEstimated &&
                e.roadClass == segRoadClass &&
                e.fromPointIdx == segTo

            if (sameGroup) {
                segTo = e.toPointIdx
                segDistM += e.distanceM
                weightedSlopeSum += e.avgSlopePct * e.distanceM
            } else {
                val avgSlope = if (segDistM > 0.1) weightedSlopeSum / segDistM else 0.0
                segments.add(
                    RouteSegment(
                        fromIdx = segFrom,
                        toIdx = segTo,
                        surfaceCategory = segCategory,
                        surfaceEstimated = segEstimated,
                        roadClass = segRoadClass,
                        avgSlopePct = round1(avgSlope),
                        distanceM = round1(segDistM)
                    )
                )
                segFrom = e.fromPointIdx
                segTo = e.toPointIdx
                segCategory = e.surfaceCategory
                segEstimated = e.surfaceEstimated
                segRoadClass = e.roadClass
                segDistM = e.distanceM
                weightedSlopeSum = e.avgSlopePct * e.distanceM
            }
        }

        val avgSlope = if (segDistM > 0.1) weightedSlopeSum / segDistM else 0.0
        segments.add(
            RouteSegment(
                fromIdx = segFrom,
                toIdx = segTo,
                surfaceCategory = segCategory,
                surfaceEstimated = segEstimated,
                roadClass = segRoadClass,
                avgSlopePct = round1(avgSlope),
                distanceM = round1(segDistM)
            )
        )
        return segments
    }

    private fun computeSurfaceBreakdown(edges: List<EdgeMetadata>, totalDistanceM: Double): SurfaceBreakdown {
        if (edges.isEmpty() || totalDistanceM <= 0.0) {
            return SurfaceBreakdown(0.0, 0.0, 0.0, 0.0, 0.0, 100.0, 100.0)
        }
        val sums = EnumMapLike()
        var estimatedM = 0.0
        for (e in edges) {
            sums.add(e.surfaceCategory, e.distanceM)
            if (e.surfaceEstimated) estimatedM += e.distanceM
        }
        fun pct(cat: SurfaceCategory): Double = round1((sums.get(cat) / totalDistanceM) * 100.0)
        return SurfaceBreakdown(
            asphalt = pct(SurfaceCategory.ASPHALT),
            paving = pct(SurfaceCategory.PAVING),
            compactedGravel = pct(SurfaceCategory.COMPACTED_GRAVEL),
            looseGravel = pct(SurfaceCategory.LOOSE_GRAVEL),
            dirtForest = pct(SurfaceCategory.DIRT_FOREST),
            unknown = pct(SurfaceCategory.UNKNOWN),
            estimatedPct = round1((estimatedM / totalDistanceM) * 100.0)
        )
    }

    /**
     * Hysteresis-smoothed elevation gain/loss (threshold 2.0m) to avoid SRTM noise inflation
     * while accurately reflecting real Podkarpackie hills.
     */
    internal fun computeElevationGainLoss(points: List<RoutePoint>): Pair<Int, Int> {
        if (points.size < 2) return 0 to 0
        var gain = 0.0
        var loss = 0.0
        var refEle = points[0].ele
        val threshold = 2.0

        for (i in 1 until points.size) {
            val ele = points[i].ele
            val diff = ele - refEle
            if (abs(diff) >= threshold) {
                if (diff > 0) gain += diff else loss += -diff
                refEle = ele
            }
        }
        return gain.roundToInt() to loss.roundToInt()
    }

    private fun computePolylineDistanceM(points: List<RoutePoint>): Double {
        var total = 0.0
        for (i in 1 until points.size) {
            total += GeoMath.haversineMeters(points[i - 1].lat, points[i - 1].lng, points[i].lat, points[i].lng)
        }
        return total
    }

    private fun computeSliceDistanceM(points: List<RoutePoint>, fromIdx: Int, toIdx: Int): Double {
        var total = 0.0
        for (i in (fromIdx + 1)..toIdx) {
            total += GeoMath.haversineMeters(points[i - 1].lat, points[i - 1].lng, points[i].lat, points[i].lng)
        }
        return total
    }

    private fun computeSlopePct(points: List<RoutePoint>, fromIdx: Int, toIdx: Int): Double {
        val dist = computeSliceDistanceM(points, fromIdx, toIdx)
        if (dist < 1.0) return 0.0
        val dEle = points[toIdx].ele - points[fromIdx].ele
        return ((dEle / dist) * 100.0).coerceIn(-35.0, 35.0)
    }

    internal fun round1(v: Double): Double = if (!v.isFinite()) 0.0 else (v * 10.0).roundToInt() / 10.0

    private class EnumMapLike {
        private val buckets = DoubleArray(SurfaceCategory.entries.size)
        fun add(cat: SurfaceCategory, dist: Double) {
            buckets[cat.ordinal] += dist
        }
        fun get(cat: SurfaceCategory): Double = buckets[cat.ordinal]
    }

    /**
     * O(1) amortized advancing cursor over GraphHopper sorted [PathDetail] ranges.
     */
    private class DetailCursor(private val details: List<PathDetail>?) {
        private var idx = 0

        fun valueAt(pointIdx: Int): Any? {
            val list = details ?: return null
            if (list.isEmpty()) return null
            while (idx < list.size && list[idx].last <= pointIdx) {
                idx++
            }
            if (idx < list.size && list[idx].first <= pointIdx && pointIdx < list[idx].last) {
                return list[idx].value
            }
            return null
        }

        fun valueAtExact(fromIdx: Int, toIdx: Int): Any? {
            val list = details ?: return null
            if (list.isEmpty()) return null
            while (idx < list.size && list[idx].first < fromIdx) {
                idx++
            }
            if (idx < list.size && list[idx].first == fromIdx && list[idx].last == toIdx) {
                return list[idx].value
            }
            return null
        }
    }
}
