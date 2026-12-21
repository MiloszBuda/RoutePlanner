package pl.routeplanner.routing

import pl.routeplanner.api.LatLng
import kotlin.math.hypot

data class BacktrackMetrics(
    /** Percentage (0..100) of route distance moving negatively along the A -> B axis. */
    val backtrackPct: Double,
    /** Total meters moving negatively along the A -> B axis. */
    val backtrackMeters: Double,
    /** Number of abrupt hairpin/U-turn corners (> 145 deg) detected along the route. */
    val sharpTurnCount: Int
)

/**
 * Evaluates monotonic progress along the A -> B axis for one-way routes and detects
 * abrupt hairpin/U-turn reversals.
 */
object BacktrackAnalyzer {

    const val FREE_BUDGET_PCT = 6.0
    const val HIGH_BACKTRACK_WARNING_PCT = 15.0

    fun analyze(
        start: LatLng,
        target: LatLng,
        points: List<RoutePoint>,
        totalDistanceM: Double
    ): BacktrackMetrics {
        if (points.size < 2 || totalDistanceM <= 1.0) {
            return BacktrackMetrics(0.0, 0.0, 0)
        }

        val ab = GeoMath.toLocalXY(start, target)
        val abLen = hypot(ab.x, ab.y)
        if (abLen < 10.0) {
            return BacktrackMetrics(0.0, 0.0, countSharpTurns(points))
        }
        val ux = ab.x / abLen
        val uy = ab.y / abLen

        var backtrackMeters = 0.0
        var prevXY = GeoMath.toLocalXY(start, LatLng(points[0].lat, points[0].lng))

        for (i in 1 until points.size) {
            val currXY = GeoMath.toLocalXY(start, LatLng(points[i].lat, points[i].lng))
            val dx = currXY.x - prevXY.x
            val dy = currXY.y - prevXY.y
            val segLen = hypot(dx, dy)
            if (segLen > 0.5) {
                val projAlongAB = dx * ux + dy * uy
                // Count negative projection along A->B axis (only significant retrograde movement)
                if (projAlongAB < -0.1) {
                    // Use negative projection magnitude (or segment length weighted by retrograde cosine)
                    backtrackMeters += -projAlongAB
                }
            }
            prevXY = currXY
        }

        val pct = ((backtrackMeters / totalDistanceM) * 100.0).coerceIn(0.0, 100.0)
        val sharpTurns = countSharpTurns(points)
        return BacktrackMetrics(
            backtrackPct = pct,
            backtrackMeters = backtrackMeters,
            sharpTurnCount = sharpTurns
        )
    }

    /**
     * Counts abrupt U-turns (> 145 degrees) measured over ~25m smoothing windows so tiny
     * OSM node jitter or roundabout segments aren't falsely flagged.
     */
    private fun countSharpTurns(points: List<RoutePoint>): Int {
        if (points.size < 3) return 0
        // Downsample to ~20m spacing for turn angle measurement
        val sampled = ArrayList<LatLng>(points.size / 2 + 2)
        sampled.add(LatLng(points[0].lat, points[0].lng))
        var lastAdded = points[0]
        for (i in 1 until points.lastIndex) {
            val pt = points[i]
            if (GeoMath.haversineMeters(lastAdded.lat, lastAdded.lng, pt.lat, pt.lng) >= 20.0) {
                sampled.add(LatLng(pt.lat, pt.lng))
                lastAdded = pt
            }
        }
        sampled.add(LatLng(points.last().lat, points.last().lng))
        if (sampled.size < 3) return 0

        var sharpCount = 0
        for (i in 1 until sampled.lastIndex) {
            val angle = GeoMath.turnAngleDeg(sampled[i - 1], sampled[i], sampled[i + 1])
            if (angle >= 145.0) {
                sharpCount++
            }
        }
        return sharpCount
    }
}
