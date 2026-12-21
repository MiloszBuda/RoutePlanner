package pl.routeplanner.routing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.api.SurfaceCategory

class SpurTrimmerTest {

    @Test
    fun `removes dead-end out-and-back spur cleanly`() {
        // Path: P0 -> P1 -> P2 -> P3 (dead end) -> P2 -> P1 -> P4
        val points = listOf(
            RoutePoint(50.000, 22.000, 200.0), // 0
            RoutePoint(50.000, 22.010, 200.0), // 1
            RoutePoint(50.005, 22.010, 205.0), // 2 (spur)
            RoutePoint(50.010, 22.010, 210.0), // 3 (dead end)
            RoutePoint(50.005, 22.010, 205.0), // 4 (return from dead end)
            RoutePoint(50.000, 22.010, 200.0), // 5 (back to junction)
            RoutePoint(50.000, 22.020, 200.0)  // 6 (continue to destination)
        )
        val edges = listOf(
            EdgeMetadata(10, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 715.0, false),
            EdgeMetadata(20, 1, 2, SurfaceCategory.ASPHALT, false, "RESIDENTIAL", 1.0, 556.0, false),
            EdgeMetadata(21, 2, 3, SurfaceCategory.ASPHALT, false, "RESIDENTIAL", 1.0, 556.0, false),
            EdgeMetadata(21, 3, 4, SurfaceCategory.ASPHALT, false, "RESIDENTIAL", -1.0, 556.0, false),
            EdgeMetadata(20, 4, 5, SurfaceCategory.ASPHALT, false, "RESIDENTIAL", -1.0, 556.0, false),
            EdgeMetadata(30, 5, 6, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 715.0, false)
        )

        val trimmed = SpurTrimmer.trim(points, edges)

        assertEquals(1, trimmed.trimmedSpurCount)
        assertEquals(2, trimmed.edges.size)
        assertEquals(listOf(10, 30), trimmed.edges.map { it.edgeId })
        assertEquals(3, trimmed.points.size)
        assertTrue(trimmed.trimmedDistanceM > 2000.0)
        // Verify contiguous re-indexed points
        assertEquals(0, trimmed.edges[0].fromPointIdx)
        assertEquals(1, trimmed.edges[0].toPointIdx)
        assertEquals(1, trimmed.edges[1].fromPointIdx)
        assertEquals(2, trimmed.edges[1].toPointIdx)
    }

    @Test
    fun `keeps normal monotonic route untouched`() {
        val points = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.000, 22.010, 205.0),
            RoutePoint(50.000, 22.020, 210.0)
        )
        val edges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 715.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.COMPACTED_GRAVEL, false, "TRACK", 0.5, 715.0, false)
        )

        val trimmed = SpurTrimmer.trim(points, edges)
        assertEquals(0, trimmed.trimmedSpurCount)
        assertEquals(2, trimmed.edges.size)
        assertEquals(3, trimmed.points.size)
    }

    @Test
    fun `never trims forward continuation split on the same edgeId at a via-point`() {
        // Long forest road edge 42 split at via-point P2: P0 -> P1 -> P2 (edge 42) then P2 -> P3 -> P4 (edge 42)
        val points = listOf(
            RoutePoint(50.128, 21.856, 210.0), // 0
            RoutePoint(50.130, 21.860, 212.0), // 1
            RoutePoint(50.133, 21.866, 214.0), // 2 (via-point snapped mid-edge)
            RoutePoint(50.136, 21.872, 216.0), // 3
            RoutePoint(50.139, 21.878, 218.0)  // 4
        )
        val edges = listOf(
            EdgeMetadata(10, 0, 1, SurfaceCategory.DIRT_FOREST, false, "TRACK", 0.5, 360.0, false),
            EdgeMetadata(42, 1, 2, SurfaceCategory.DIRT_FOREST, false, "TRACK", 0.5, 540.0, false),
            EdgeMetadata(42, 2, 3, SurfaceCategory.DIRT_FOREST, false, "TRACK", 0.5, 540.0, false),
            EdgeMetadata(99, 3, 4, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 540.0, false)
        )

        val trimmed = SpurTrimmer.trim(points, edges)
        assertEquals(0, trimmed.trimmedSpurCount, "Forward split of same edgeId must NOT be treated as a spur")
        assertEquals(4, trimmed.edges.size)
        assertEquals(5, trimmed.points.size)
        assertTrue(SpurTrimmer.isStrictlyContiguous(trimmed.points, trimmed.edges))
    }

    @Test
    fun `trims partial out-and-back U-turn on the same edgeId cleanly with contiguous indices`() {
        // P0 -> P1 (edge 10), P1 -> P2 (edge 42 partial), P2 -> P1 (edge 42 reversed), P1 -> P4 (edge 30)
        val points = listOf(
            RoutePoint(50.000, 22.000, 200.0), // 0
            RoutePoint(50.000, 22.010, 200.0), // 1
            RoutePoint(50.005, 22.010, 205.0), // 2 (via turnaround mid-edge)
            RoutePoint(50.000, 22.010, 200.0), // 3 (back to junction P1)
            RoutePoint(50.000, 22.020, 200.0)  // 4
        )
        val edges = listOf(
            EdgeMetadata(10, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 715.0, false),
            EdgeMetadata(42, 1, 2, SurfaceCategory.DIRT_FOREST, false, "TRACK", 1.0, 556.0, false),
            EdgeMetadata(42, 2, 3, SurfaceCategory.DIRT_FOREST, false, "TRACK", -1.0, 556.0, false),
            EdgeMetadata(30, 3, 4, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.0, 715.0, false)
        )

        val trimmed = SpurTrimmer.trim(points, edges)
        assertEquals(1, trimmed.trimmedSpurCount)
        assertEquals(listOf(10, 30), trimmed.edges.map { it.edgeId })
        assertTrue(SpurTrimmer.isStrictlyContiguous(trimmed.points, trimmed.edges))
    }
}
