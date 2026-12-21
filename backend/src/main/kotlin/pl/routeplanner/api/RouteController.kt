package pl.routeplanner.api

import io.javalin.Javalin
import io.javalin.http.Context
import org.slf4j.LoggerFactory
import pl.routeplanner.geocoding.GeocodingProvider
import pl.routeplanner.routing.GeoMath
import pl.routeplanner.routing.GraphHopperEngine
import pl.routeplanner.routing.LoopGenerator
import pl.routeplanner.routing.OneWayGenerator

class RouteController(
    private val engine: GraphHopperEngine,
    private val oneWayGenerator: OneWayGenerator,
    private val loopGenerator: LoopGenerator,
    private val geocoding: GeocodingProvider
) {
    private val logger = LoggerFactory.getLogger(RouteController::class.java)

    fun registerRoutes(app: Javalin) {
        app.get("/api/health", this::handleHealth)
        app.get("/api/geocode", this::handleGeocode)
        app.post("/api/routes", this::handleRoutes)
    }

    private fun handleHealth(ctx: Context) {
        val resp = HealthResponse(
            status = "ok",
            region = engine.getRegion(),
            osmFile = engine.getOsmFileName(),
            bbox = engine.getBBox(),
            profiles = engine.profileNames,
            elevationEnabled = engine.elevationEnabled
        )
        ctx.status(200).json(resp)
    }

    private fun handleGeocode(ctx: Context) {
        val query = ctx.queryParam("q")?.trim().orEmpty()
        if (query.length > 200) {
            ctx.status(400).json(
                ErrorResponse(
                    error = "QUERY_TOO_LONG",
                    message = "Zapytanie wyszukiwania jest zbyt długie (maks. 200 znaków)."
                )
            )
            return
        }
        if (query.length < 2) {
            ctx.status(200).json(GeocodeResponse(emptyList()))
            return
        }
        val rawLat = ctx.queryParam("lat")?.toDoubleOrNull()
        val rawLng = ctx.queryParam("lng")?.toDoubleOrNull()
        val validBias = rawLat != null && rawLng != null &&
            rawLat.isFinite() && rawLng.isFinite() &&
            rawLat in -90.0..90.0 && rawLng in -180.0..180.0
        val results = geocoding.search(
            query = query,
            biasLat = if (validBias) rawLat else null,
            biasLng = if (validBias) rawLng else null,
            bbox = engine.getBBox()
        )
        ctx.status(200).json(GeocodeResponse(results))
    }

    private fun handleRoutes(ctx: Context) {
        val request = try {
            ctx.bodyAsClass(RouteRequest::class.java)
        } catch (ex: Exception) {
            logger.debug("Invalid route request JSON: {}", ex.message)
            ctx.status(400).json(
                ErrorResponse(
                    error = "INVALID_REQUEST",
                    message = "Nieprawidłowy format zapytania JSON."
                )
            )
            return
        }

        val validationError = validateRequest(request)
        if (validationError != null) {
            ctx.status(400).json(validationError)
            return
        }

        try {
            val response = when (request.mode) {
                RouteMode.ONE_WAY -> oneWayGenerator.generate(request)
                RouteMode.LOOP -> loopGenerator.generate(request)
            }
            ctx.status(200).json(response)
        } catch (ex: IllegalStateException) {
            logger.warn("Routing failed: {}", ex.message)
            ctx.status(422).json(
                ErrorResponse(
                    error = "ROUTE_NOT_FOUND",
                    message = ex.message ?: "Nie udało się wyznaczyć trasy dla podanych punktów i filtrów."
                )
            )
        } catch (ex: Exception) {
            logger.error("Unexpected routing error", ex)
            ctx.status(500).json(
                ErrorResponse(
                    error = "INTERNAL_ERROR",
                    message = "Wystąpił wewnętrzny błąd podczas wyznaczania trasy."
                )
            )
        }
    }

    private fun validateRequest(req: RouteRequest): ErrorResponse? {
        if (!isValidCoord(req.start)) {
            return ErrorResponse("INVALID_START", "Współrzędne punktu startowego są nieprawidłowe.")
        }
        val target = req.target
        if (req.mode == RouteMode.ONE_WAY && target == null) {
            return ErrorResponse("MISSING_TARGET", "Dla trasy w jedną stronę wymagany jest punkt docelowy.")
        }
        if (target != null && !isValidCoord(target)) {
            return ErrorResponse("INVALID_TARGET", "Współrzędne punktu docelowego są nieprawidłowe.")
        }
        if (req.mode == RouteMode.ONE_WAY && target != null && GeoMath.haversineMeters(req.start, target) < 50.0) {
            return ErrorResponse(
                "START_EQUALS_TARGET",
                "Punkt startowy i docelowy są zbyt blisko siebie (< 50 m). Wybierz inny cel lub tryb pętli."
            )
        }
        if (!req.lengthKm.isFinite() || req.lengthKm < 0.5 || req.lengthKm > 400.0) {
            return ErrorResponse("INVALID_LENGTH", "Docelowa długość trasy musi mieścić się w zakresie 0.5–400 km.")
        }
        if (req.tolerancePct !in 1..50) {
            return ErrorResponse("INVALID_TOLERANCE", "Tolerancja długości musi mieścić się w zakresie 1–50%.")
        }
        val surfaces = req.resolvedSurfaces()
        val allAvoided = surfaces.asphalt == SurfacePreference.AVOID &&
            surfaces.paving == SurfacePreference.AVOID &&
            surfaces.compactedGravel == SurfacePreference.AVOID &&
            surfaces.looseGravel == SurfacePreference.AVOID &&
            surfaces.dirtForest == SurfacePreference.AVOID
        if (allAvoided) {
            return ErrorResponse(
                "ALL_SURFACES_AVOIDED",
                "Co najmniej jedna kategoria nawierzchni musi być dozwolona lub preferowana."
            )
        }
        val bbox = engine.getBBox()
        val margin = 0.05
        if (!isInsideBBox(req.start, bbox, margin)) {
            return ErrorResponse(
                "START_OUT_OF_REGION",
                "Punkt startowy znajduje się poza załadowanym obszarem mapy (${engine.getRegion()})."
            )
        }
        if (target != null && !isInsideBBox(target, bbox, margin)) {
            return ErrorResponse(
                "TARGET_OUT_OF_REGION",
                "Punkt docelowy znajduje się poza załadowanym obszarem mapy (${engine.getRegion()})."
            )
        }
        return null
    }

    private fun isValidCoord(pt: LatLng): Boolean =
        pt.lat.isFinite() && pt.lng.isFinite() && pt.lat in -90.0..90.0 && pt.lng in -180.0..180.0

    private fun isInsideBBox(pt: LatLng, bbox: BBox, margin: Double): Boolean =
        pt.lat in (bbox.minLat - margin)..(bbox.maxLat + margin) &&
            pt.lng in (bbox.minLng - margin)..(bbox.maxLng + margin)
}
