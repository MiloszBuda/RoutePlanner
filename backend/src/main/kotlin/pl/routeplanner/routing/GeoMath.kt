package pl.routeplanner.routing

import pl.routeplanner.api.LatLng
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object GeoMath {
    private const val EARTH_RADIUS_M = 6_371_000.0
    private const val METERS_PER_DEG_LAT = 111_320.0

    data class LocalXY(val x: Double, val y: Double)

    fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2.0).pow(2) + cos(rLat1) * cos(rLat2) * sin(dLng / 2.0).pow(2)
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return EARTH_RADIUS_M * c
    }

    fun haversineMeters(a: LatLng, b: LatLng): Double = haversineMeters(a.lat, a.lng, b.lat, b.lng)

    fun toLocalXY(origin: LatLng, point: LatLng): LocalXY {
        val cosLat = cos(Math.toRadians(origin.lat)).coerceAtLeast(0.01)
        val x = (point.lng - origin.lng) * METERS_PER_DEG_LAT * cosLat
        val y = (point.lat - origin.lat) * METERS_PER_DEG_LAT
        return LocalXY(x, y)
    }

    fun fromLocalXY(origin: LatLng, x: Double, y: Double): LatLng {
        val cosLat = cos(Math.toRadians(origin.lat)).coerceAtLeast(0.01)
        val lat = origin.lat + y / METERS_PER_DEG_LAT
        val lng = origin.lng + x / (METERS_PER_DEG_LAT * cosLat)
        return LatLng(lat, lng)
    }

    /**
     * Generates a via-point inside the monotonic corridor between [start] and [target].
     *
     * @param t longitudinal fraction along A->B (strictly inside (0, 1), e.g. [0.15, 0.85])
     * @param lateralOffsetM perpendicular distance in meters from the A->B axis
     * @param side +1 for left normal, -1 for right normal
     */
    fun corridorPoint(
        start: LatLng,
        target: LatLng,
        t: Double,
        lateralOffsetM: Double,
        side: Int
    ): LatLng {
        val clampedT = t.coerceIn(0.10, 0.90)
        val ab = toLocalXY(start, target)
        val dist = hypot(ab.x, ab.y)
        val ux: Double
        val uy: Double
        if (dist < 1.0) {
            // Degenerate case where A and B are almost identical: use arbitrary north axis
            ux = 0.0
            uy = 1.0
        } else {
            ux = ab.x / dist
            uy = ab.y / dist
        }
        // Perpendicular unit vector (-uy, ux) multiplied by side (+1 or -1)
        val nx = -uy * (if (side >= 0) 1.0 else -1.0)
        val ny = ux * (if (side >= 0) 1.0 else -1.0)

        val px = ab.x * clampedT + nx * lateralOffsetM
        val py = ab.y * clampedT + ny * lateralOffsetM
        return fromLocalXY(start, px, py)
    }

    /**
     * Estimates initial perpendicular offset h (in meters) for an arc route from A to B
     * with target distance [targetDistM] given straight-line distance [straightDistM]
     * and road detour factor [detourFactor] (typically ~1.25 - 1.35).
     *
     * For a 1-via triangular detour at midpoint: 2 * sqrt((D/2)^2 + h^2) = targetDist / detourFactor
     * => h = 0.5 * sqrt(max(0, (targetDist / detourFactor)^2 - D^2))
     */
    fun initialLateralOffsetM(
        straightDistM: Double,
        targetDistM: Double,
        detourFactor: Double = 1.30,
        twoViaPoints: Boolean = false
    ): Double {
        val effectiveTarget = (targetDistM / detourFactor).coerceAtLeast(straightDistM)
        val excessSq = effectiveTarget * effectiveTarget - straightDistM * straightDistM
        if (excessSq <= 0.0) return (targetDistM * 0.05).coerceAtLeast(150.0)
        val hTriangle = 0.5 * sqrt(excessSq)
        // A 2-via trapezoid (t1~0.33, t2~0.67) has a longer horizontal plateau,
        // so it needs slightly smaller h than a single midpoint triangle for the same perimeter.
        return if (twoViaPoints) hTriangle * 0.78 else hTriangle
    }

    /**
     * Computes the turn angle (in degrees, 0 = straight, 180 = U-turn) at B for segment A->B->C.
     */
    fun turnAngleDeg(a: LatLng, b: LatLng, c: LatLng): Double {
        val v1 = toLocalXY(a, b)
        val v2 = toLocalXY(b, c)
        val len1 = hypot(v1.x, v1.y)
        val len2 = hypot(v2.x, v2.y)
        if (len1 < 1e-3 || len2 < 1e-3) return 0.0
        val dot = ((v1.x * v2.x + v1.y * v2.y) / (len1 * len2)).coerceIn(-1.0, 1.0)
        return Math.acos(dot) * 180.0 / PI
    }

    /**
     * Compass bearing in radians (0 = North, PI/2 = East, PI = South, -PI/2 = West)
     * in local tangent plane from [from] to [to].
     */
    fun bearingRad(from: LatLng, to: LatLng): Double {
        val xy = toLocalXY(from, to)
        return atan2(xy.x, xy.y)
    }

    /**
     * Projects a point at [distanceM] meters from [origin] along compass [bearingRad]
     * (0 = North, PI/2 = East).
     */
    fun destinationPoint(origin: LatLng, bearingRad: Double, distanceM: Double): LatLng {
        val x = sin(bearingRad) * distanceM
        val y = cos(bearingRad) * distanceM
        return fromLocalXY(origin, x, y)
    }

    /**
     * Squared distance in meters^2 from point (px, py) to line segment (ax, ay)-(bx, by).
     */
    fun pointToSegmentDistSq(
        px: Double,
        py: Double,
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double
    ): Double {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-6) {
            val ex = px - ax
            val ey = py - ay
            return ex * ex + ey * ey
        }
        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = ax + t * dx
        val projY = ay + t * dy
        val ex = px - projX
        val ey = py - projY
        return ex * ex + ey * ey
    }
}
