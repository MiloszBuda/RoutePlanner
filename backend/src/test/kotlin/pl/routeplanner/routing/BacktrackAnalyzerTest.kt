package pl.routeplanner.routing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.api.LatLng

class BacktrackAnalyzerTest {

    @Test
    fun `monotonic eastbound arc has zero backtracking`() {
        val start = LatLng(50.000, 22.000)
        val target = LatLng(50.000, 22.100)
        val points = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.015, 22.025, 210.0),
            RoutePoint(50.025, 22.050, 220.0),
            RoutePoint(50.015, 22.075, 210.0),
            RoutePoint(50.000, 22.100, 200.0)
        )
        val totalDist = points.zipWithNext { a, b ->
            GeoMath.haversineMeters(a.lat, a.lng, b.lat, b.lng)
        }.sum()

        val metrics = BacktrackAnalyzer.analyze(start, target, points, totalDist)
        assertEquals(0.0, metrics.backtrackPct, 0.01)
        assertEquals(0, metrics.sharpTurnCount)
    }

    @Test
    fun `route going behind start and reversing has high backtracking and sharp turns`() {
        val start = LatLng(50.000, 22.000)
        val target = LatLng(50.000, 22.100)
        val points = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.000, 21.950, 200.0), // goes WEST (backwards!) ~3.5km
            RoutePoint(50.000, 22.000, 200.0), // U-turn back east
            RoutePoint(50.000, 22.100, 200.0)
        )
        val totalDist = points.zipWithNext { a, b ->
            GeoMath.haversineMeters(a.lat, a.lng, b.lat, b.lng)
        }.sum()

        val metrics = BacktrackAnalyzer.analyze(start, target, points, totalDist)
        assertTrue(metrics.backtrackPct > 20.0, "Expected >20% backtracking, got ${metrics.backtrackPct}")
        assertTrue(metrics.sharpTurnCount >= 1, "Expected at least 1 sharp turn")
    }
}
