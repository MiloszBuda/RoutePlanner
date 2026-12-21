package pl.routeplanner.routing

import com.graphhopper.json.Statement
import com.graphhopper.util.CustomModel
import pl.routeplanner.api.*

/**
 * Builds dynamic GraphHopper [CustomModel] rules for each routing request.
 *
 * INVARIANT: Every dynamic priority/speed rule strictly uses `multiply_by <= 1.0`
 * (never > 1.0!) so GraphHopper Landmarks (LM) remain 100% admissible and fast.
 */
object CustomModelBuilder {

    const val AVOID_PREFER_MULTIPLIER = 0.18
    const val AVOID_STRICT_MULTIPLIER = 0.01
    const val ALLOW_WHEN_OTHERS_PREFERRED = 0.72

    fun baseProfileName(activity: ActivityType): String = when (activity) {
        ActivityType.ROAD, ActivityType.GRAVEL -> "bike"
        ActivityType.MTB -> "mtb"
        ActivityType.RUN, ActivityType.WALK -> "foot"
    }

    /**
     * Builds the base [CustomModel] baked into each profile at import/LM preparation time.
     * Hard-excludes MOTORWAY and TRUNK across all profiles so cyclists/runners/walkers
     * are never routed onto A4 / S19 / expressways.
     */
    fun buildBaseProfileModel(profileName: String, includeElevationSpeed: Boolean): CustomModel {
        val jarModel = when (profileName) {
            "bike" -> com.graphhopper.util.GHUtility.loadCustomModelFromJar("bike.json")
            "mtb" -> com.graphhopper.util.GHUtility.loadCustomModelFromJar("mtb.json")
            "foot" -> com.graphhopper.util.GHUtility.loadCustomModelFromJar("foot.json")
            else -> throw IllegalArgumentException("Unknown profile: $profileName")
        }

        val combined = if (includeElevationSpeed) {
            val eleFile = if (profileName == "foot") "foot_elevation.json" else "bike_elevation.json"
            CustomModel.merge(jarModel, com.graphhopper.util.GHUtility.loadCustomModelFromJar(eleFile))
        } else {
            CustomModel(jarModel)
        }

        // Hard exclusion of motorways and expressways (trunks) for all outdoor profiles
        combined.addToPriority(
            Statement.If("road_class == MOTORWAY || road_class == TRUNK", Statement.Op.MULTIPLY, "0")
        )
        // Discourage private roads by default
        combined.addToPriority(
            Statement.If("road_access == PRIVATE", Statement.Op.MULTIPLY, "0.05")
        )
        return combined
    }

    /**
     * Builds a request-specific dynamic [CustomModel] merged on top of the base profile model.
     * Every multiplier is strictly in [0.0, 1.0].
     */
    fun buildRequestModel(request: RouteRequest, elevationEnabled: Boolean): CustomModel {
        val model = CustomModel()

        // 1. Always enforce hard exclusion of MOTORWAY & TRUNK
        model.addToPriority(
            Statement.If("road_class == MOTORWAY || road_class == TRUNK", Statement.Op.MULTIPLY, "0")
        )

        // 2. Activity-specific safety & smoothness adjustments (all <= 1.0)
        when (request.activity) {
            ActivityType.ROAD -> {
                model.addToPriority(Statement.If("road_class == STEPS", Statement.Op.MULTIPLY, "0.02"))
                model.addToPriority(Statement.If("get_off_bike", Statement.Op.MULTIPLY, "0.15"))
                model.addToPriority(
                    Statement.If(
                        "smoothness == BAD || smoothness == VERY_BAD || smoothness == HORRIBLE || smoothness == VERY_HORRIBLE || smoothness == IMPASSABLE",
                        Statement.Op.MULTIPLY,
                        "0.15"
                    )
                )
            }
            ActivityType.GRAVEL -> {
                model.addToPriority(Statement.If("road_class == STEPS", Statement.Op.MULTIPLY, "0.1"))
                model.addToPriority(Statement.If("get_off_bike", Statement.Op.MULTIPLY, "0.35"))
            }
            ActivityType.MTB -> {
                model.addToPriority(Statement.If("road_class == STEPS", Statement.Op.MULTIPLY, "0.3"))
            }
            ActivityType.RUN, ActivityType.WALK -> {
                // Keep foot access clean; lightly penalize service alleys if nicer options exist
                model.addToPriority(Statement.If("road_class == SERVICE", Statement.Op.MULTIPLY, "0.75"))
            }
        }

        // 3. Busy road avoidance
        if (request.avoidBusyRoads) {
            val isFoot = request.activity == ActivityType.RUN || request.activity == ActivityType.WALK
            val networkCheck = if (isFoot) "foot_network == MISSING" else "bike_network == MISSING"
            model.addToPriority(
                Statement.If("road_class == PRIMARY && $networkCheck", Statement.Op.MULTIPLY, "0.12")
            )
            model.addToPriority(
                Statement.If(
                    "road_class == SECONDARY && max_speed >= 70 && $networkCheck",
                    Statement.Op.MULTIPLY,
                    "0.25"
                )
            )
            if (isFoot) {
                model.addToPriority(
                    Statement.If("road_class == SECONDARY && $networkCheck", Statement.Op.MULTIPLY, "0.35")
                )
            }
        }

        // 4. Surface rules (5 categories + smart inference for surface == MISSING/OTHER)
        val prefs = request.resolvedSurfaces()
        val hasAnyPreferred = listOf(
            prefs.asphalt, prefs.paving, prefs.compactedGravel, prefs.looseGravel, prefs.dirtForest
        ).any { it == SurfacePreference.PREFER }

        val avoidMultiplier = if (request.surfaceMode == SurfaceMode.STRICT) {
            AVOID_STRICT_MULTIPLIER
        } else {
            AVOID_PREFER_MULTIPLIER
        }

        fun multiplierFor(pref: SurfacePreference): Double = when (pref) {
            SurfacePreference.PREFER -> 1.0
            SurfacePreference.ALLOW -> if (hasAnyPreferred) ALLOW_WHEN_OTHERS_PREFERRED else 1.0
            SurfacePreference.AVOID -> avoidMultiplier
        }

        val asphaltMult = multiplierFor(prefs.asphalt)
        val pavingMult = multiplierFor(prefs.paving)
        val compactedMult = multiplierFor(prefs.compactedGravel)
        val looseMult = multiplierFor(prefs.looseGravel)
        val dirtMult = multiplierFor(prefs.dirtForest)

        // Explicit surface tags
        addIfBelowOne(
            model,
            "surface == ASPHALT || surface == CONCRETE || surface == PAVED",
            asphaltMult
        )
        addIfBelowOne(
            model,
            "surface == PAVING_STONES || surface == COBBLESTONE || surface == WOOD",
            pavingMult
        )
        addIfBelowOne(
            model,
            "surface == COMPACTED || surface == FINE_GRAVEL",
            compactedMult
        )
        addIfBelowOne(
            model,
            "surface == GRAVEL",
            looseMult
        )
        addIfBelowOne(
            model,
            "surface == DIRT || surface == GROUND || surface == GRASS || surface == SAND || surface == UNPAVED",
            dirtMult
        )

        // Smart inference when surface == MISSING or OTHER (keeps exact precedence parity with SurfaceClassifier:
        // track_type takes priority over road_class so edges are never double-penalized!)
        val missingSurface = "(surface == MISSING || surface == OTHER)"
        addIfBelowOne(
            model,
            "$missingSurface && (track_type == GRADE1 || (track_type == MISSING && (road_class == PRIMARY || road_class == SECONDARY || road_class == TERTIARY || road_class == RESIDENTIAL || road_class == UNCLASSIFIED || road_class == LIVING_STREET || road_class == CYCLEWAY || road_class == SERVICE)))",
            asphaltMult
        )
        addIfBelowOne(
            model,
            "$missingSurface && track_type == GRADE2",
            compactedMult
        )
        addIfBelowOne(
            model,
            "$missingSurface && (track_type == GRADE3 || track_type == GRADE4 || track_type == GRADE5 || (track_type == MISSING && (road_class == TRACK || road_class == PATH || road_class == BRIDLEWAY)))",
            dirtMult
        )
        addIfBelowOne(
            model,
            "$missingSurface && track_type == MISSING && (road_class == PEDESTRIAN || road_class == FOOTWAY || road_class == STEPS)",
            pavingMult
        )

        // 5. Elevation preference (strictly <= 1.0!)
        if (elevationEnabled) {
            when (request.elevationPreference) {
                ElevationPreference.FLAT -> {
                    model.addToPriority(
                        Statement.If("average_slope >= 8 || average_slope <= -8", Statement.Op.MULTIPLY, "0.25")
                    )
                    model.addToPriority(
                        Statement.ElseIf("average_slope >= 5 || average_slope <= -5", Statement.Op.MULTIPLY, "0.5")
                    )
                    model.addToPriority(
                        Statement.ElseIf("average_slope >= 3 || average_slope <= -3", Statement.Op.MULTIPLY, "0.75")
                    )
                }
                ElevationPreference.HILLY -> {
                    // Penalize flat segments slightly (strictly <= 1.0 so LM stays admissible)
                    model.addToPriority(
                        Statement.If("average_slope > -1.5 && average_slope < 1.5", Statement.Op.MULTIPLY, "0.70")
                    )
                }
                ElevationPreference.ANY -> Unit
            }
        }

        return model
    }

    private fun addIfBelowOne(model: CustomModel, condition: String, multiplier: Double) {
        val clamped = multiplier.coerceIn(0.0, 1.0)
        if (clamped < 0.999) {
            model.addToPriority(Statement.If(condition, Statement.Op.MULTIPLY, formatDecimal(clamped)))
        }
    }

    private fun formatDecimal(value: Double): String =
        String.format(java.util.Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')
}
