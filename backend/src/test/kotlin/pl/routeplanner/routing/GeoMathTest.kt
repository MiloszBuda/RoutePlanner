package pl.routeplanner.routing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.api.LatLng
import kotlin.math.abs

class GeoMathTest {

    private val rzeszow = LatLng(50.0375, 22.0047)
    private val lancut = LatLng(50.0686, 22.2294)

    @Test
    fun `haversine distance between Rzeszow and Lancut is approx 16_4 km`() {
        val distM = GeoMath.haversineMeters(rzeszow, lancut)
        assertTrue(distM in 15_500.0..17_200.0, "Expected ~16.4km, got ${distM / 1000.0} km")
    }

    @Test
    fun `corridorPoint stays strictly between A and B longitudinally and on requested side`() {
        val ab = GeoMath.toLocalXY(rzeszow, lancut)
        val abLen = kotlin.math.hypot(ab.x, ab.y)
        val ux = ab.x / abLen
        val uy = ab.y / abLen

        val leftPt = GeoMath.corridorPoint(rzeszow, lancut, t = 0.5, lateralOffsetM = 3000.0, side = 1)
        val rightPt = GeoMath.corridorPoint(rzeszow, lancut, t = 0.5, lateralOffsetM = 3000.0, side = -1)

        val leftXY = GeoMath.toLocalXY(rzeszow, leftPt)
        val rightXY = GeoMath.toLocalXY(rzeszow, rightPt)

        // Longitudinal projection should be ~0.5 * abLen
        val projLeft = leftXY.x * ux + leftXY.y * uy
        val projRight = rightXY.x * ux + rightXY.y * uy
        assertEquals(0.5 * abLen, projLeft, 50.0)
        assertEquals(0.5 * abLen, projRight, 50.0)

        // Lateral distance should be ~3000m on opposite sides
        val crossLeft = -uy * leftXY.x + ux * leftXY.y
        val crossRight = -uy * rightXY.x + ux * rightXY.y
        assertEquals(3000.0, crossLeft, 50.0)
        assertEquals(-3000.0, crossRight, 50.0)
    }

    @Test
    fun `initialLateralOffsetM grows with target distance and is smaller for 2 via points`() {
        val h1 = GeoMath.initialLateralOffsetM(straightDistM = 16_000.0, targetDistM = 28_000.0, twoViaPoints = false)
        val h2 = GeoMath.initialLateralOffsetM(straightDistM = 16_000.0, targetDistM = 28_000.0, twoViaPoints = true)
        val hLong = GeoMath.initialLateralOffsetM(straightDistM = 16_000.0, targetDistM = 40_000.0, twoViaPoints = false)

        assertTrue(h1 > 2000.0, "Expected significant lateral offset for 28km vs 16km straight")
        assertTrue(h2 < h1, "2-via trapezoid should use smaller lateral offset than 1-via triangle")
        assertTrue(hLong > h1, "Longer target distance should produce larger initial lateral offset")
    }

    @Test
    fun `turnAngleDeg detects straight vs right angle vs U-turn`() {
        val a = LatLng(50.000, 22.000)
        val b = LatLng(50.000, 22.010)
        val straight = LatLng(50.000, 22.020)
        val rightAngle = LatLng(50.010, 22.010)
        val uTurn = LatLng(50.000, 22.001)

        assertTrue(GeoMath.turnAngleDeg(a, b, straight) < 2.0)
        assertTrue(abs(GeoMath.turnAngleDeg(a, b, rightAngle) - 90.0) < 3.0)
        assertTrue(GeoMath.turnAngleDeg(a, b, uTurn) > 175.0)
    }
}
