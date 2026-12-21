package pl.routeplanner.api

import com.fasterxml.jackson.annotation.JsonIgnoreProperties

data class LatLng(
    val lat: Double,
    val lng: Double
)

data class BBox(
    val minLat: Double,
    val minLng: Double,
    val maxLat: Double,
    val maxLng: Double
)

data class HealthResponse(
    val status: String,
    val region: String,
    val osmFile: String,
    val bbox: BBox,
    val profiles: List<String>,
    val elevationEnabled: Boolean
)

data class GeocodeResult(
    val name: String,
    val label: String,
    val lat: Double,
    val lng: Double,
    val type: String
)

data class GeocodeResponse(
    val results: List<GeocodeResult>
)

enum class RouteMode {
    ONE_WAY,
    LOOP
}

enum class EffectiveLoopMode {
    VIA_TARGET,
    DIRECTION_ONLY,
    FREE_LOOP
}

enum class ActivityType {
    ROAD,
    GRAVEL,
    MTB,
    RUN,
    WALK
}

enum class SurfacePreference {
    ALLOW,
    PREFER,
    AVOID
}

enum class SurfaceMode {
    PREFER,
    STRICT
}

enum class ElevationPreference {
    ANY,
    FLAT,
    HILLY
}

enum class SurfaceCategory {
    ASPHALT,
    PAVING,
    COMPACTED_GRAVEL,
    LOOSE_GRAVEL,
    DIRT_FOREST,
    UNKNOWN
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class SurfacePreferences(
    val asphalt: SurfacePreference = SurfacePreference.ALLOW,
    val paving: SurfacePreference = SurfacePreference.ALLOW,
    val compactedGravel: SurfacePreference = SurfacePreference.ALLOW,
    val looseGravel: SurfacePreference = SurfacePreference.ALLOW,
    val dirtForest: SurfacePreference = SurfacePreference.ALLOW
) {
    fun preferenceFor(category: SurfaceCategory): SurfacePreference = when (category) {
        SurfaceCategory.ASPHALT -> asphalt
        SurfaceCategory.PAVING -> paving
        SurfaceCategory.COMPACTED_GRAVEL -> compactedGravel
        SurfaceCategory.LOOSE_GRAVEL -> looseGravel
        SurfaceCategory.DIRT_FOREST -> dirtForest
        SurfaceCategory.UNKNOWN -> SurfacePreference.ALLOW
    }

    companion object {
        fun defaultsFor(activity: ActivityType): SurfacePreferences = when (activity) {
            ActivityType.ROAD -> SurfacePreferences(
                asphalt = SurfacePreference.PREFER,
                paving = SurfacePreference.ALLOW,
                compactedGravel = SurfacePreference.AVOID,
                looseGravel = SurfacePreference.AVOID,
                dirtForest = SurfacePreference.AVOID
            )
            ActivityType.GRAVEL -> SurfacePreferences(
                asphalt = SurfacePreference.ALLOW,
                paving = SurfacePreference.ALLOW,
                compactedGravel = SurfacePreference.PREFER,
                looseGravel = SurfacePreference.PREFER,
                dirtForest = SurfacePreference.ALLOW
            )
            ActivityType.MTB -> SurfacePreferences(
                asphalt = SurfacePreference.AVOID,
                paving = SurfacePreference.ALLOW,
                compactedGravel = SurfacePreference.PREFER,
                looseGravel = SurfacePreference.PREFER,
                dirtForest = SurfacePreference.PREFER
            )
            ActivityType.RUN -> SurfacePreferences(
                asphalt = SurfacePreference.ALLOW,
                paving = SurfacePreference.ALLOW,
                compactedGravel = SurfacePreference.PREFER,
                looseGravel = SurfacePreference.ALLOW,
                dirtForest = SurfacePreference.PREFER
            )
            ActivityType.WALK -> SurfacePreferences(
                asphalt = SurfacePreference.ALLOW,
                paving = SurfacePreference.ALLOW,
                compactedGravel = SurfacePreference.PREFER,
                looseGravel = SurfacePreference.ALLOW,
                dirtForest = SurfacePreference.PREFER
            )
        }
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class RouteRequest(
    val start: LatLng,
    val target: LatLng? = null,
    val mode: RouteMode = RouteMode.ONE_WAY,
    val lengthKm: Double,
    val tolerancePct: Int = 10,
    val activity: ActivityType = ActivityType.GRAVEL,
    val surfaces: SurfacePreferences? = null,
    val surfaceMode: SurfaceMode = SurfaceMode.PREFER,
    val avoidBusyRoads: Boolean = true,
    val elevationPreference: ElevationPreference = ElevationPreference.ANY,
    val seed: Long? = null
) {
    fun resolvedSurfaces(): SurfacePreferences = surfaces ?: SurfacePreferences.defaultsFor(activity)
}

data class SurfaceBreakdown(
    val asphalt: Double,
    val paving: Double,
    val compactedGravel: Double,
    val looseGravel: Double,
    val dirtForest: Double,
    val unknown: Double,
    val estimatedPct: Double
) {
    fun percentageFor(category: SurfaceCategory): Double = when (category) {
        SurfaceCategory.ASPHALT -> asphalt
        SurfaceCategory.PAVING -> paving
        SurfaceCategory.COMPACTED_GRAVEL -> compactedGravel
        SurfaceCategory.LOOSE_GRAVEL -> looseGravel
        SurfaceCategory.DIRT_FOREST -> dirtForest
        SurfaceCategory.UNKNOWN -> unknown
    }
}

data class RouteWarning(
    val code: String,
    val message: String
)

object WarningCodes {
    const val SHORTEST_ROUTE_LONGER_THAN_REQUESTED = "SHORTEST_ROUTE_LONGER_THAN_REQUESTED"
    const val OUT_OF_TOLERANCE = "OUT_OF_TOLERANCE"
    const val HIGH_BACKTRACKING = "HIGH_BACKTRACKING"
    const val HIGH_UNKNOWN_SURFACE = "HIGH_UNKNOWN_SURFACE"
    const val ELEVATION_UNAVAILABLE = "ELEVATION_UNAVAILABLE"
    const val TARGET_USED_AS_DIRECTION = "TARGET_USED_AS_DIRECTION"
    const val HIGH_OVERLAP = "HIGH_OVERLAP"
}

data class GeoJsonLineString(
    val type: String = "LineString",
    val coordinates: List<List<Double>>
)

data class RouteSegment(
    val fromIdx: Int,
    val toIdx: Int,
    val surfaceCategory: SurfaceCategory,
    val surfaceEstimated: Boolean,
    val roadClass: String,
    val avgSlopePct: Double,
    val distanceM: Double
)

data class RouteVariant(
    val id: String,
    val rank: Int,
    val score: Double,
    val distanceKm: Double,
    val distanceErrorPct: Double,
    val estimatedTimeMin: Int,
    val elevationGainM: Int,
    val elevationLossM: Int,
    val backtrackPct: Double,
    val overlapPct: Double = 0.0,
    val turnaroundPoint: LatLng? = null,
    val withinTolerance: Boolean,
    val surfaceBreakdown: SurfaceBreakdown,
    val warnings: List<RouteWarning>,
    val geometry: GeoJsonLineString,
    val segments: List<RouteSegment>
)

data class RouteResponse(
    val seed: Long,
    val mode: RouteMode,
    val effectiveLoopMode: EffectiveLoopMode? = null,
    val shortestDirectKm: Double?,
    val computeTimeMs: Long,
    val routes: List<RouteVariant>
)

data class ErrorResponse(
    val error: String,
    val message: String
)
