package pl.routeplanner.routing

import com.graphhopper.json.Statement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.api.*

class CustomModelBuilderTest {

    private fun sampleRequest(
        activity: ActivityType = ActivityType.ROAD,
        surfaceMode: SurfaceMode = SurfaceMode.PREFER,
        avoidBusyRoads: Boolean = true,
        elevationPreference: ElevationPreference = ElevationPreference.ANY
    ) = RouteRequest(
        start = LatLng(50.0375, 22.0047),
        target = LatLng(50.0686, 22.2294),
        mode = RouteMode.ONE_WAY,
        lengthKm = 28.0,
        tolerancePct = 10,
        activity = activity,
        surfaces = SurfacePreferences.defaultsFor(activity),
        surfaceMode = surfaceMode,
        avoidBusyRoads = avoidBusyRoads,
        elevationPreference = elevationPreference
    )

    @Test
    fun `every dynamic multiplier is strictly less than or equal to 1_0 for LM admissibility`() {
        for (activity in ActivityType.entries) {
            for (surfaceMode in SurfaceMode.entries) {
                for (elePref in ElevationPreference.entries) {
                    val req = sampleRequest(activity, surfaceMode, true, elePref)
                    val model = CustomModelBuilder.buildRequestModel(req, elevationEnabled = true)

                    for (stmt in model.priority) {
                        if (stmt.operation() == Statement.Op.MULTIPLY) {
                            val num = stmt.value().toDoubleOrNull()
                            assertTrue(
                                num != null && num in 0.0..1.0,
                                "Multiplier must be in [0, 1] for LM admissibility, got ${stmt.value()} in $stmt"
                            )
                        }
                    }
                    assertTrue(model.speed.isEmpty(), "Dynamic speed rules should not boost speed above base model")
                }
            }
        }
    }

    @Test
    fun `always excludes MOTORWAY and TRUNK with multiplier 0`() {
        val model = CustomModelBuilder.buildRequestModel(sampleRequest(), elevationEnabled = false)
        val hasExclusion = model.priority.any {
            it.condition().contains("MOTORWAY") && it.condition().contains("TRUNK") && it.value() == "0"
        }
        assertTrue(hasExclusion, "Expected hard MOTORWAY/TRUNK exclusion")
    }

    @Test
    fun `STRICT mode applies much stronger avoid penalty than PREFER mode`() {
        val preferModel = CustomModelBuilder.buildRequestModel(
            sampleRequest(ActivityType.ROAD, SurfaceMode.PREFER),
            elevationEnabled = false
        )
        val strictModel = CustomModelBuilder.buildRequestModel(
            sampleRequest(ActivityType.ROAD, SurfaceMode.STRICT),
            elevationEnabled = false
        )

        val preferDirt = preferModel.priority.first { it.condition().contains("surface == DIRT") }.value().toDouble()
        val strictDirt = strictModel.priority.first { it.condition().contains("surface == DIRT") }.value().toDouble()

        assertTrue(strictDirt < preferDirt, "STRICT avoid ($strictDirt) should be smaller than PREFER avoid ($preferDirt)")
        assertEquals(CustomModelBuilder.AVOID_STRICT_MULTIPLIER, strictDirt, 0.001)
    }

    @Test
    fun `elevation rules are omitted when elevation is disabled and included when enabled`() {
        val flatReq = sampleRequest(elevationPreference = ElevationPreference.FLAT)
        val hillyReq = sampleRequest(elevationPreference = ElevationPreference.HILLY)

        val noEleModel = CustomModelBuilder.buildRequestModel(flatReq, elevationEnabled = false)
        val flatModel = CustomModelBuilder.buildRequestModel(flatReq, elevationEnabled = true)
        val hillyModel = CustomModelBuilder.buildRequestModel(hillyReq, elevationEnabled = true)

        assertTrue(noEleModel.priority.none { it.condition().contains("average_slope") })
        assertTrue(flatModel.priority.any { it.condition().contains("average_slope >= 8") })
        assertTrue(hillyModel.priority.any { it.condition().contains("average_slope > -1.5") })
    }

    @Test
    fun `base profile mapping matches spec`() {
        assertEquals("bike", CustomModelBuilder.baseProfileName(ActivityType.ROAD))
        assertEquals("bike", CustomModelBuilder.baseProfileName(ActivityType.GRAVEL))
        assertEquals("mtb", CustomModelBuilder.baseProfileName(ActivityType.MTB))
        assertEquals("foot", CustomModelBuilder.baseProfileName(ActivityType.RUN))
        assertEquals("foot", CustomModelBuilder.baseProfileName(ActivityType.WALK))
    }

    @Test
    fun `missing-surface road_class fallback rules guard track_type == MISSING to avoid double penalties`() {
        val req = sampleRequest(activity = ActivityType.MTB, surfaceMode = SurfaceMode.PREFER)
        val model = CustomModelBuilder.buildRequestModel(req, elevationEnabled = false)

        val roadClassFallbacks = model.priority.filter {
            it.condition().contains("surface == MISSING") &&
                (it.condition().contains("road_class == SERVICE") || it.condition().contains("road_class == FOOTWAY"))
        }
        assertTrue(roadClassFallbacks.isNotEmpty())
        for (stmt in roadClassFallbacks) {
            assertTrue(
                stmt.condition().contains("track_type == MISSING"),
                "Missing-surface road_class fallback must guard track_type == MISSING: ${stmt.condition()}"
            )
        }
    }
}
