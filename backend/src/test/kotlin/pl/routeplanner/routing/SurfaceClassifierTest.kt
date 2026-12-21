package pl.routeplanner.routing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.api.SurfaceCategory

class SurfaceClassifierTest {

    @Test
    fun `known OSM surface tags map directly without estimation`() {
        assertEquals(ClassifiedSurface(SurfaceCategory.ASPHALT, false), SurfaceClassifier.classify("ASPHALT", "TERTIARY", "MISSING"))
        assertEquals(ClassifiedSurface(SurfaceCategory.PAVING, false), SurfaceClassifier.classify("PAVING_STONES", "CYCLEWAY", "MISSING"))
        assertEquals(ClassifiedSurface(SurfaceCategory.COMPACTED_GRAVEL, false), SurfaceClassifier.classify("COMPACTED", "TRACK", "GRADE2"))
        assertEquals(ClassifiedSurface(SurfaceCategory.LOOSE_GRAVEL, false), SurfaceClassifier.classify("GRAVEL", "TRACK", "GRADE3"))
        assertEquals(ClassifiedSurface(SurfaceCategory.DIRT_FOREST, false), SurfaceClassifier.classify("DIRT", "PATH", "MISSING"))
    }

    @Test
    fun `missing surface uses smart inference with estimated flag`() {
        val residential = SurfaceClassifier.classify("MISSING", "RESIDENTIAL", "MISSING")
        assertEquals(SurfaceCategory.ASPHALT, residential.category)
        assertTrue(residential.estimated)

        val grade1 = SurfaceClassifier.classify("MISSING", "TRACK", "GRADE1")
        assertEquals(SurfaceCategory.ASPHALT, grade1.category)
        assertTrue(grade1.estimated)

        val grade2 = SurfaceClassifier.classify("MISSING", "TRACK", "GRADE2")
        assertEquals(SurfaceCategory.COMPACTED_GRAVEL, grade2.category)
        assertTrue(grade2.estimated)

        val grade4 = SurfaceClassifier.classify("MISSING", "TRACK", "GRADE4")
        assertEquals(SurfaceCategory.DIRT_FOREST, grade4.category)
        assertTrue(grade4.estimated)

        val forestPath = SurfaceClassifier.classify("MISSING", "PATH", "MISSING")
        assertEquals(SurfaceCategory.DIRT_FOREST, forestPath.category)
        assertTrue(forestPath.estimated)

        val unknown = SurfaceClassifier.classify("MISSING", "OTHER", "MISSING")
        assertEquals(SurfaceCategory.UNKNOWN, unknown.category)
        assertTrue(unknown.estimated)
    }

    @Test
    fun `explicit surface overrides road class inference`() {
        val gravelResidential = SurfaceClassifier.classify("GRAVEL", "RESIDENTIAL", "MISSING")
        assertEquals(SurfaceCategory.LOOSE_GRAVEL, gravelResidential.category)
        assertFalse(gravelResidential.estimated)
    }
}
