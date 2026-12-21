package pl.routeplanner

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.javalin.Javalin
import io.javalin.json.JavalinJackson
import org.slf4j.LoggerFactory
import pl.routeplanner.api.ErrorResponse
import pl.routeplanner.api.RouteController
import pl.routeplanner.config.AppConfig
import pl.routeplanner.geocoding.PhotonGeocodingProvider
import pl.routeplanner.routing.GraphHopperEngine
import pl.routeplanner.routing.LoopGenerator
import pl.routeplanner.routing.OneWayGenerator

fun createObjectMapper(): ObjectMapper = ObjectMapper()
    .registerKotlinModule()
    .registerModule(JavaTimeModule())
    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)

fun createApp(
    engine: GraphHopperEngine,
    objectMapper: ObjectMapper = createObjectMapper(),
    photonBaseUrl: String = "https://photon.komoot.io/api"
): Javalin {
    val oneWayGenerator = OneWayGenerator(engine)
    val loopGenerator = LoopGenerator(engine)
    val geocoding = PhotonGeocodingProvider(baseUrl = photonBaseUrl, objectMapper = objectMapper)
    val controller = RouteController(engine, oneWayGenerator, loopGenerator, geocoding)

    val app = Javalin.create { cfg ->
        cfg.jsonMapper(JavalinJackson(objectMapper))
        cfg.bundledPlugins.enableCors { cors ->
            cors.addRule { rule ->
                rule.anyHost()
            }
        }
        cfg.http.defaultContentType = "application/json"
    }

    controller.registerRoutes(app)

    app.exception(Exception::class.java) { ex, ctx ->
        LoggerFactory.getLogger("RoutePlanner").error("Unhandled exception", ex)
        ctx.status(500).json(
            ErrorResponse(
                error = "INTERNAL_ERROR",
                message = ex.message ?: "Unexpected server error"
            )
        )
    }

    return app
}

fun main() {
    val logger = LoggerFactory.getLogger("RoutePlanner")
    val config = AppConfig.fromEnv()
    logger.info(
        "Starting RoutePlanner backend on port {} (region={}, osm={})",
        config.port, config.region, config.osmPbfPath
    )

    val engine = GraphHopperEngine(config)
    engine.start()

    val app = createApp(engine = engine, photonBaseUrl = config.photonBaseUrl)

    Runtime.getRuntime().addShutdownHook(Thread {
        logger.info("Shutting down RoutePlanner backend...")
        app.stop()
        engine.close()
    })

    app.start(config.port)
    logger.info("RoutePlanner API listening at http://localhost:{}", config.port)
}
