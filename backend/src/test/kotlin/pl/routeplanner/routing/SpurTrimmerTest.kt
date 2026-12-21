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

    @Test
    fun `trimLoopSeam peels multi-edge turnaround tail back to clean junction and updates turnaround`() {
        // Outbound: Start(0) -> P1(1) -> J(2) -> M(3, purple) -> T'(4, green)
        val outPoints = listOf(
            RoutePoint(50.000, 22.000, 200.0), // 0 Start
            RoutePoint(50.005, 22.008, 205.0), // 1
            RoutePoint(50.010, 22.005, 210.0), // 2 Junction J
            RoutePoint(50.013, 22.007, 215.0), // 3 M (purple)
            RoutePoint(50.016, 22.009, 220.0)  // 4 T' (green tip)
        )
        val outEdges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 800.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 600.0, false),
            EdgeMetadata(30, 2, 3, SurfaceCategory.PAVING, false, "RESIDENTIAL", 1.0, 360.0, false),
            EdgeMetadata(31, 3, 4, SurfaceCategory.DIRT_FOREST, false, "TRACK", 1.0, 360.0, false)
        )
        // Return: T'(0) -> M(1, green) -> J(2, purple) -> P5(3) -> Start(4)
        val retPoints = listOf(
            RoutePoint(50.016, 22.009, 220.0), // 0 T'
            RoutePoint(50.013, 22.007, 215.0), // 1 M
            RoutePoint(50.010, 22.005, 210.0), // 2 Junction J
            RoutePoint(50.005, 21.995, 205.0), // 3 West return
            RoutePoint(50.000, 22.000, 200.0)  // 4 Start
        )
        val retEdges = listOf(
            EdgeMetadata(31, 0, 1, SurfaceCategory.DIRT_FOREST, false, "TRACK", -1.0, 360.0, false),
            EdgeMetadata(30, 1, 2, SurfaceCategory.PAVING, false, "RESIDENTIAL", -1.0, 360.0, false),
            EdgeMetadata(4, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 900.0, false),
            EdgeMetadata(5, 3, 4, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 680.0, false)
        )

        val outData = SegmentExtractor.buildExtractedData(outPoints, outEdges, elevationEnabled = true)
        val retData = SegmentExtractor.buildExtractedData(retPoints, retEdges, elevationEnabled = true)
        val origTurnaround = pl.routeplanner.api.LatLng(50.016, 22.009)

        val peeled = SpurTrimmer.trimLoopSeam(outData, retData, origTurnaround, elevationEnabled = true)

        assertEquals(2, peeled.trimmedEdgePairs)
        assertEquals(listOf(1, 2), peeled.outbound.edges.map { it.edgeId })
        assertEquals(listOf(4, 5), peeled.returnLeg.edges.map { it.edgeId })
        assertEquals(50.010, peeled.turnaround.lat, 1e-6)
        assertEquals(22.005, peeled.turnaround.lng, 1e-6)
        assertTrue(SpurTrimmer.isStrictlyContiguous(peeled.outbound.points, peeled.outbound.edges))
        assertTrue(SpurTrimmer.isStrictlyContiguous(peeled.returnLeg.points, peeled.returnLeg.edges))

        val merged = SegmentExtractor.mergeLoopLegs(peeled.outbound, peeled.returnLeg, elevationEnabled = true)
        assertTrue(SpurTrimmer.isStrictlyContiguous(merged.points, merged.edges))
        assertEquals(0, merged.segments.first().fromIdx)
        assertEquals(merged.points.lastIndex, merged.segments.last().toIdx)
    }

    @Test
    fun `trimLoopSeam peels split-edge turnaround tail sharing edgeId back to junction`() {
        val outPoints = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.006, 22.008, 205.0),
            RoutePoint(50.012, 22.004, 210.0), // Junction J
            RoutePoint(50.015, 22.006, 215.0)  // Mid-edge snap T'
        )
        val outEdges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 900.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 750.0, false),
            EdgeMetadata(42, 2, 3, SurfaceCategory.COMPACTED_GRAVEL, false, "TRACK", 1.0, 360.0, false)
        )
        val retPoints = listOf(
            RoutePoint(50.015, 22.006, 215.0), // Mid-edge snap T'
            RoutePoint(50.012, 22.004, 210.0), // Junction J
            RoutePoint(50.006, 21.994, 205.0),
            RoutePoint(50.000, 22.000, 200.0)
        )
        val retEdges = listOf(
            EdgeMetadata(42, 0, 1, SurfaceCategory.COMPACTED_GRAVEL, false, "TRACK", -1.0, 360.0, false),
            EdgeMetadata(4, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 950.0, false),
            EdgeMetadata(5, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 780.0, false)
        )

        val outData = SegmentExtractor.buildExtractedData(outPoints, outEdges, elevationEnabled = true)
        val retData = SegmentExtractor.buildExtractedData(retPoints, retEdges, elevationEnabled = true)
        val peeled = SpurTrimmer.trimLoopSeam(
            outData, retData, pl.routeplanner.api.LatLng(50.015, 22.006), elevationEnabled = true
        )

        assertEquals(1, peeled.trimmedEdgePairs)
        assertEquals(listOf(1, 2), peeled.outbound.edges.map { it.edgeId })
        assertEquals(listOf(4, 5), peeled.returnLeg.edges.map { it.edgeId })
        assertEquals(50.012, peeled.turnaround.lat, 1e-6)
        assertEquals(22.004, peeled.turnaround.lng, 1e-6)
    }

    @Test
    fun `trimLoopSeam peels parallel footpath tail within 25m back to shared intersection`() {
        val outPoints = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.006, 22.008, 205.0),
            RoutePoint(50.012, 22.004, 210.0), // Shared junction J
            RoutePoint(50.015, 22.004, 215.0)  // Road tip T'
        )
        val outEdges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 900.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 750.0, false),
            EdgeMetadata(70, 2, 3, SurfaceCategory.ASPHALT, false, "RESIDENTIAL", 0.5, 333.0, false)
        )
        // Return walks back on parallel sidewalk ~12m east (different edgeId 71) rejoining at J
        val retPoints = listOf(
            RoutePoint(50.015, 22.00415, 215.0), // ~11m east of T'
            RoutePoint(50.0135, 22.00415, 212.5),
            RoutePoint(50.012, 22.004, 210.0),   // Rejoins exact shared junction J
            RoutePoint(50.006, 21.994, 205.0),
            RoutePoint(50.000, 22.000, 200.0)
        )
        val retEdges = listOf(
            EdgeMetadata(71, 0, 2, SurfaceCategory.PAVING, false, "FOOTWAY", -0.5, 335.0, false),
            EdgeMetadata(4, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 950.0, false),
            EdgeMetadata(5, 3, 4, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 780.0, false)
        )

        val outData = SegmentExtractor.buildExtractedData(outPoints, outEdges, elevationEnabled = true)
        val retData = SegmentExtractor.buildExtractedData(retPoints, retEdges, elevationEnabled = true)
        val peeled = SpurTrimmer.trimLoopSeam(
            outData, retData, pl.routeplanner.api.LatLng(50.015, 22.004), elevationEnabled = true
        )

        assertEquals(1, peeled.trimmedEdgePairs)
        assertEquals(listOf(1, 2), peeled.outbound.edges.map { it.edgeId })
        assertEquals(listOf(4, 5), peeled.returnLeg.edges.map { it.edgeId })
        assertEquals(50.012, peeled.turnaround.lat, 1e-6)
        assertEquals(22.004, peeled.turnaround.lng, 1e-6)
    }

    @Test
    fun `trimLoopSeam preserves clean open loop with no tail`() {
        val outPoints = listOf(
            RoutePoint(50.000, 22.000, 200.0),
            RoutePoint(50.006, 22.010, 205.0),
            RoutePoint(50.012, 22.008, 210.0),
            RoutePoint(50.016, 22.000, 215.0) // Clean top of loop T'
        )
        val outEdges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 950.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 700.0, false),
            EdgeMetadata(3, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 720.0, false)
        )
        val retPoints = listOf(
            RoutePoint(50.016, 22.000, 215.0), // Clean top of loop T'
            RoutePoint(50.012, 21.992, 210.0), // Diverges west immediately!
            RoutePoint(50.006, 21.990, 205.0),
            RoutePoint(50.000, 22.000, 200.0)
        )
        val retEdges = listOf(
            EdgeMetadata(4, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 720.0, false),
            EdgeMetadata(5, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 700.0, false),
            EdgeMetadata(6, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 950.0, false)
        )

        val outData = SegmentExtractor.buildExtractedData(outPoints, outEdges, elevationEnabled = true)
        val retData = SegmentExtractor.buildExtractedData(retPoints, retEdges, elevationEnabled = true)
        val peeled = SpurTrimmer.trimLoopSeam(
            outData, retData, pl.routeplanner.api.LatLng(50.016, 22.000), elevationEnabled = true
        )

        assertEquals(0, peeled.trimmedEdgePairs)
        assertEquals(3, peeled.outbound.edges.size)
        assertEquals(3, peeled.returnLeg.edges.size)
        assertEquals(50.016, peeled.turnaround.lat, 1e-6)
    }

    @Test
    fun `trimLoopSeam peels short under-5m 2-vertex tip stub followed by multi-edge tail`() {
        // Outbound: Start -> P1 -> J -> M (400m) -> T' (3.8m 2-vertex stub!)
        val outPoints = listOf(
            RoutePoint(50.000, 22.000, 200.0), // 0 Start
            RoutePoint(50.006, 22.008, 205.0), // 1
            RoutePoint(50.012, 22.004, 210.0), // 2 Junction J
            RoutePoint(50.0155, 22.006, 215.0), // 3 M
            RoutePoint(50.015534, 22.006, 215.0) // 4 T' (~3.8m stub past M!)
        )
        val outEdges = listOf(
            EdgeMetadata(1, 0, 1, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 950.0, false),
            EdgeMetadata(2, 1, 2, SurfaceCategory.ASPHALT, false, "TERTIARY", 0.5, 750.0, false),
            EdgeMetadata(50, 2, 3, SurfaceCategory.DIRT_FOREST, false, "TRACK", 1.0, 415.0, false),
            EdgeMetadata(51, 3, 4, SurfaceCategory.DIRT_FOREST, false, "TRACK", 0.0, 3.8, false)
        )
        // Return: T' -> M (3.8m stub) -> J (415m) -> West -> Start
        val retPoints = listOf(
            RoutePoint(50.015534, 22.006, 215.0), // 0 T'
            RoutePoint(50.0155, 22.006, 215.0),   // 1 M
            RoutePoint(50.012, 22.004, 210.0),    // 2 Junction J
            RoutePoint(50.006, 21.994, 205.0),    // 3 West
            RoutePoint(50.000, 22.000, 200.0)     // 4 Start
        )
        val retEdges = listOf(
            EdgeMetadata(51, 0, 1, SurfaceCategory.DIRT_FOREST, false, "TRACK", 0.0, 3.8, false),
            EdgeMetadata(50, 1, 2, SurfaceCategory.DIRT_FOREST, false, "TRACK", -1.0, 415.0, false),
            EdgeMetadata(4, 2, 3, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 950.0, false),
            EdgeMetadata(5, 3, 4, SurfaceCategory.ASPHALT, false, "TERTIARY", -0.5, 780.0, false)
        )

        val outData = SegmentExtractor.buildExtractedData(outPoints, outEdges, elevationEnabled = true)
        val retData = SegmentExtractor.buildExtractedData(retPoints, retEdges, elevationEnabled = true)
        val peeled = SpurTrimmer.trimLoopSeam(
            outData, retData, pl.routeplanner.api.LatLng(50.015534, 22.006), elevationEnabled = true
        )

        assertEquals(2, peeled.trimmedEdgePairs, "3.8m stub AND 415m tail behind it must both peel!")
        assertEquals(listOf(1, 2), peeled.outbound.edges.map { it.edgeId })
        assertEquals(listOf(4, 5), peeled.returnLeg.edges.map { it.edgeId })
        assertEquals(50.012, peeled.turnaround.lat, 1e-6)
        assertEquals(22.004, peeled.turnaround.lng, 1e-6)
    }
}
