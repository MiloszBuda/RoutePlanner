package pl.routeplanner.routing

import pl.routeplanner.api.SurfaceCategory

data class ClassifiedSurface(
    val category: SurfaceCategory,
    val estimated: Boolean
)

/**
 * Classifies OSM/GraphHopper surface + road_class + track_type into the 5 user-facing
 * surface categories (+ UNKNOWN), applying smart inference when surface is MISSING.
 */
object SurfaceClassifier {

    private val asphaltSurfaces = setOf(
        "ASPHALT", "CONCRETE", "PAVED"
    )

    private val pavingSurfaces = setOf(
        "PAVING_STONES", "COBBLESTONE", "WOOD", "METAL"
    )

    private val compactedGravelSurfaces = setOf(
        "COMPACTED", "FINE_GRAVEL"
    )

    private val looseGravelSurfaces = setOf(
        "GRAVEL", "PEBBLESTONE"
    )

    private val dirtForestSurfaces = setOf(
        "DIRT", "GROUND", "EARTH", "GRASS", "MUD", "SAND", "UNPAVED", "WOODCHIPS"
    )

    private val pavedRoadClasses = setOf(
        "MOTORWAY", "TRUNK", "PRIMARY", "SECONDARY", "TERTIARY",
        "RESIDENTIAL", "LIVING_STREET", "CYCLEWAY", "SERVICE"
    )

    private val unpavedRoadClasses = setOf(
        "TRACK", "PATH", "BRIDLEWAY", "FOOTWAY"
    )

    fun classify(
        surface: String?,
        roadClass: String?,
        trackType: String?
    ): ClassifiedSurface {
        val s = surface?.trim()?.uppercase()?.ifBlank { "MISSING" } ?: "MISSING"
        val rc = roadClass?.trim()?.uppercase()?.ifBlank { "OTHER" } ?: "OTHER"
        val tt = trackType?.trim()?.uppercase()?.ifBlank { "MISSING" } ?: "MISSING"

        when {
            s in asphaltSurfaces -> return ClassifiedSurface(SurfaceCategory.ASPHALT, estimated = false)
            s in pavingSurfaces -> return ClassifiedSurface(SurfaceCategory.PAVING, estimated = false)
            s in compactedGravelSurfaces -> return ClassifiedSurface(SurfaceCategory.COMPACTED_GRAVEL, estimated = false)
            s in looseGravelSurfaces -> return ClassifiedSurface(SurfaceCategory.LOOSE_GRAVEL, estimated = false)
            s in dirtForestSurfaces -> return ClassifiedSurface(SurfaceCategory.DIRT_FOREST, estimated = false)
        }

        // Surface is MISSING or OTHER -> smart inference from track_type and road_class
        return when {
            tt == "GRADE1" -> ClassifiedSurface(SurfaceCategory.ASPHALT, estimated = true)
            tt == "GRADE2" -> ClassifiedSurface(SurfaceCategory.COMPACTED_GRAVEL, estimated = true)
            tt == "GRADE3" || tt == "GRADE4" || tt == "GRADE5" ->
                ClassifiedSurface(SurfaceCategory.DIRT_FOREST, estimated = true)
            rc in pavedRoadClasses -> ClassifiedSurface(SurfaceCategory.ASPHALT, estimated = true)
            rc == "UNCLASSIFIED" -> ClassifiedSurface(SurfaceCategory.ASPHALT, estimated = true)
            rc == "PEDESTRIAN" || rc == "STEPS" -> ClassifiedSurface(SurfaceCategory.PAVING, estimated = true)
            rc == "TRACK" || rc == "PATH" || rc == "BRIDLEWAY" ->
                ClassifiedSurface(SurfaceCategory.DIRT_FOREST, estimated = true)
            rc == "FOOTWAY" -> ClassifiedSurface(SurfaceCategory.PAVING, estimated = true)
            else -> ClassifiedSurface(SurfaceCategory.UNKNOWN, estimated = true)
        }
    }
}
