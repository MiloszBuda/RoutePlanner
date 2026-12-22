package pl.routeplanner.routing

import com.graphhopper.GHRequest
import com.graphhopper.GHResponse
import com.graphhopper.GraphHopper
import com.graphhopper.GraphHopperConfig
import com.graphhopper.config.LMProfile
import com.graphhopper.config.Profile
import com.graphhopper.reader.dem.SRTMProvider
import com.graphhopper.routing.DefaultWeightingFactory
import com.graphhopper.routing.WeightingFactory
import com.graphhopper.routing.ev.RoadClass
import com.graphhopper.routing.util.EdgeFilter
import com.graphhopper.routing.weighting.Weighting
import com.graphhopper.util.CustomModel
import com.graphhopper.util.PMap
import com.graphhopper.util.Parameters
import com.graphhopper.util.exceptions.ConnectionNotFoundException
import com.graphhopper.util.exceptions.PointNotFoundException
import com.graphhopper.util.shapes.GHPoint
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.routeplanner.api.BBox
import pl.routeplanner.api.LatLng
import pl.routeplanner.config.AppConfig
import java.nio.file.Files
import java.nio.file.Path
import java.util.BitSet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Embedded GraphHopper 10.2 routing engine managing OSM import, disk graph-cache,
 * DEM elevation tiles (with graceful offline fallback), and Landmarks (LM) preparation.
 */
class GraphHopperEngine(
    private val config: AppConfig
) : AutoCloseable {

    private val logger = LoggerFactory.getLogger(GraphHopperEngine::class.java)

    private data class CorridorPenaltyConfig(
        val penalizedEdges: BitSet,
        val penaltyMultiplier: Double
    )

    private val activeCorridorPenalties = ConcurrentHashMap<String, CorridorPenaltyConfig>()

    @Volatile
    private var hopper: GraphHopper? = null

    @Volatile
    var elevationEnabled: Boolean = false
        private set

    val profileNames: List<String> = listOf("bike", "mtb", "foot")

    fun start() {
        val osmFile = config.osmPbfPath
        require(Files.exists(osmFile)) {
            "OSM PBF file not found at: $osmFile (set OSM_PBF_PATH or run infra/scripts/download-data.ps1)"
        }
        Files.createDirectories(config.graphCacheDir)
        Files.createDirectories(config.elevationCacheDir)

        val tryElevation = config.enableElevation
        if (tryElevation) {
            try {
                val freshImport = !Files.exists(config.graphCacheDir.resolve("nodes"))
                logger.info(
                    "Initializing GraphHopper (region={}, dataAccess={}, lmPrepThreads={}, freshImport={}, elevationCache={})...",
                    config.region, config.dataAccess, config.lmPrepThreads, freshImport, config.elevationCacheDir
                )
                if (freshImport) {
                    logger.info(
                        "No cached graph found at {} — importing {} (with SRTM 3D elevation & LM preparation; nationwide Poland import may take several minutes)...",
                        config.graphCacheDir, config.osmPbfPath.fileName
                    )
                }
                val gh = initGraphHopper(withElevation = true, cacheDir = config.graphCacheDir)
                hopper = gh
                elevationEnabled = gh.hasElevation()
                logger.info(
                    "GraphHopper ready! region={}, dataAccess={}, elevationEnabled={}, bbox={}",
                    config.region, config.dataAccess, elevationEnabled, getBBox()
                )
                return
            } catch (ex: Exception) {
                logger.warn(
                    "GraphHopper initialization with elevation failed ({}). Falling back to 2D routing without elevation.",
                    ex.message
                )
            }
        }

        // Fallback without elevation (uses separate cache subfolder so 2D/3D caches never conflict)
        val noEleCacheDir = config.graphCacheDir.resolveSibling("${config.graphCacheDir.fileName}-noele")
        Files.createDirectories(noEleCacheDir)
        logger.info(
            "Initializing GraphHopper without elevation (region={}, dataAccess={}, cache={})...",
            config.region, config.dataAccess, noEleCacheDir
        )
        val gh = initGraphHopper(withElevation = false, cacheDir = noEleCacheDir)
        hopper = gh
        elevationEnabled = false
        logger.info(
            "GraphHopper ready (no elevation)! region={}, dataAccess={}, bbox={}",
            config.region, config.dataAccess, getBBox()
        )
    }

    private fun initGraphHopper(withElevation: Boolean, cacheDir: Path): GraphHopper {
        // Pre-flight DEM tile check if cache doesn't exist yet and elevation is requested,
        // so unreachable DEM servers trigger immediate fallback instead of failing deep in import.
        if (withElevation && !Files.exists(cacheDir.resolve("nodes"))) {
            probeElevationAvailability()
        }

        val baseEncodedValues = mutableListOf(
            "road_class",
            "road_environment",
            "road_access",
            "max_speed",
            "toll",
            "get_off_bike",
            "surface",
            "track_type",
            "smoothness",
            "bike_network",
            "foot_network",
            "roundabout",
            "mtb_rating",
            "hike_rating",
            "bike_access",
            "bike_average_speed",
            "bike_priority",
            "mtb_access",
            "mtb_average_speed",
            "mtb_priority",
            "foot_access",
            "foot_average_speed",
            "foot_priority"
        )
        if (withElevation) {
            baseEncodedValues += "average_slope"
            baseEncodedValues += "max_slope"
        }

        val profiles = profileNames.map { name ->
            Profile(name)
                .setCustomModel(CustomModelBuilder.buildBaseProfileModel(name, includeElevationSpeed = withElevation))
        }

        val lmProfiles = profileNames.map { LMProfile(it) }

        val ghConfig = GraphHopperConfig()
        ghConfig.putObject("datareader.file", config.osmPbfPath.toString())
        ghConfig.putObject("graph.location", cacheDir.toString())
        ghConfig.putObject("graph.dataaccess.default_type", config.dataAccess)
        ghConfig.putObject("import.osm.ignored_highways", "motorway")
        ghConfig.putObject("graph.encoded_values", baseEncodedValues.joinToString(","))
        ghConfig.putObject("prepare.min_network_size", 200)
        // Enable Landmarks with bounded thread count to prevent peak RAM spikes during nationwide Poland import
        ghConfig.putObject("prepare.lm.threads", config.lmPrepThreads)
        ghConfig.putObject("routing.lm.active_landmarks", 8)
        ghConfig.putObject("routing.max_visited_nodes", 2_000_000)

        if (withElevation) {
            ghConfig.putObject("graph.elevation.provider", "srtm")
            ghConfig.putObject("graph.elevation.cache_dir", config.elevationCacheDir.toString())
            ghConfig.putObject("graph.elevation.dataaccess", config.dataAccess)
            ghConfig.putObject("graph.elevation.calc_mean", true)
        } else {
            ghConfig.putObject("graph.elevation.provider", "noop")
        }

        ghConfig.setProfiles(profiles)
        ghConfig.setLMProfiles(lmProfiles)

        val penaltiesMap = activeCorridorPenalties
        val gh = object : GraphHopper() {
            override fun createWeightingFactory(): WeightingFactory {
                val defaultFactory = DefaultWeightingFactory(baseGraph, encodingManager)
                return WeightingFactory { profile, hints, disableTurnCosts ->
                    val baseWeighting = defaultFactory.createWeighting(profile, hints, disableTurnCosts)
                    val penaltyId = hints.getString(CorridorPenaltyWeighting.HINT_KEY, "")
                    if (penaltyId.isNotBlank()) {
                        val cfg = penaltiesMap[penaltyId]
                        if (cfg != null) {
                            return@WeightingFactory CorridorPenaltyWeighting(
                                delegate = baseWeighting,
                                penalizedEdges = cfg.penalizedEdges,
                                penaltyMultiplier = cfg.penaltyMultiplier
                            )
                        }
                    }
                    baseWeighting
                }
            }
        }
        gh.init(ghConfig)
        gh.importOrLoad()
        return gh
    }

    /**
     * Quick check that SRTM DEM provider can fetch or read a tile for Podkarpackie (Rzeszów)
     * before committing to a full OSM import.
     */
    private fun probeElevationAvailability() {
        val provider = SRTMProvider(config.elevationCacheDir.toString())
        try {
            val ele = provider.getEle(50.0375, 22.0047)
            if (ele.isNaN() || ele < -500.0 || ele > 9000.0) {
                throw IllegalStateException("SRTM probe returned invalid elevation: $ele")
            }
            logger.info("SRTM elevation probe succeeded (Rzeszow ele={}m)", ele.toInt())
        } finally {
            provider.release()
        }
    }

    fun getBBox(): BBox {
        val gh = requireHopper()
        val bounds = gh.baseGraph.bounds
        return BBox(
            minLat = bounds.minLat,
            minLng = bounds.minLon,
            maxLat = bounds.maxLat,
            maxLng = bounds.maxLon
        )
    }

    fun getOsmFileName(): String = config.osmPbfPath.fileName.toString()

    fun getRegion(): String = config.region

    fun route(
        points: List<LatLng>,
        profile: String,
        customModel: CustomModel,
        includePathDetails: Boolean = true,
        corridorPenaltyId: String? = null
    ): GHResponse {
        val gh = requireHopper()
        val req = GHRequest(points.map { GHPoint(it.lat, it.lng) })
            .setProfile(profile)
            .setCustomModel(customModel)
            .setSnapPreventions(listOf("motorway", "trunk", "ferry", "tunnel"))
            .putHint(Parameters.Routing.PASS_THROUGH, false)
            .putHint(Parameters.Routing.INSTRUCTIONS, false)
            .putHint(Parameters.Routing.CALC_POINTS, true)
            .putHint(Parameters.Routing.WAY_POINT_MAX_DISTANCE, 0.0) // No RDP simplification so edge details align cleanly
            .putHint(Parameters.Landmark.DISABLE, false)

        if (!corridorPenaltyId.isNullOrBlank()) {
            req.putHint(CorridorPenaltyWeighting.HINT_KEY, corridorPenaltyId)
        }

        if (includePathDetails) {
            val details = mutableListOf(
                Parameters.Details.EDGE_ID,
                Parameters.Details.DISTANCE,
                "surface",
                "road_class",
                "track_type",
                "max_speed",
                "bike_network",
                "foot_network"
            )
            if (elevationEnabled) {
                details += "average_slope"
            }
            req.setPathDetails(details)
        }

        return gh.route(req)
    }

    /**
     * Registers a transient corridor penalty [BitSet] for a return-leg query and returns its ID.
     * Caller MUST invoke [unregisterCorridorPenalty] in a `finally` block.
     */
    fun registerCorridorPenalty(
        penalizedEdges: BitSet,
        penaltyMultiplier: Double = CorridorPenaltyWeighting.DEFAULT_PENALTY_MULTIPLIER
    ): String {
        val id = UUID.randomUUID().toString()
        activeCorridorPenalties[id] = CorridorPenaltyConfig(penalizedEdges, penaltyMultiplier)
        return id
    }

    fun unregisterCorridorPenalty(penaltyId: String) {
        activeCorridorPenalties.remove(penaltyId)
    }

    /**
     * Builds the 40 m penalized edge [BitSet] around an outbound leg using the live graph's
     * [com.graphhopper.storage.index.LocationIndex].
     */
    fun buildOutboundCorridorBitSet(
        outboundPoints: List<RoutePoint>,
        outboundEdges: List<EdgeMetadata>,
        start: LatLng,
        turnaround: LatLng,
        exemptRadiusM: Double,
        corridorRadiusM: Double = CorridorBuilder.DEFAULT_CORRIDOR_RADIUS_M
    ): BitSet {
        val gh = requireHopper()
        return CorridorBuilder.buildPenalizedBitSet(
            baseGraph = gh.baseGraph,
            locationIndex = gh.locationIndex,
            outboundPoints = outboundPoints,
            outboundEdges = outboundEdges,
            start = start,
            turnaround = turnaround,
            exemptRadiusM = exemptRadiusM,
            corridorRadiusM = corridorRadiusM
        )
    }

    /**
     * Snaps a candidate virtual turnaround point onto the nearest routable non-motorway/non-trunk
     * edge for [profile] within [maxSnapDistM] meters. Returns null if no routable edge is found.
     */
    fun snapRoutablePoint(
        point: LatLng,
        profile: String,
        maxSnapDistM: Double = 2500.0
    ): LatLng? {
        val gh = requireHopper()
        val em = gh.encodingManager
        val accessKey = "${profile}_access"
        val accessEnc = if (em.hasEncodedValue(accessKey)) em.getBooleanEncodedValue(accessKey) else null
        val roadClassEnc = if (em.hasEncodedValue(RoadClass.KEY)) {
            em.getEnumEncodedValue(RoadClass.KEY, RoadClass::class.java)
        } else {
            null
        }

        val filter = EdgeFilter { edge ->
            if (roadClassEnc != null) {
                val rc = edge.get(roadClassEnc)
                if (rc == RoadClass.MOTORWAY || rc == RoadClass.TRUNK) return@EdgeFilter false
            }
            if (accessEnc != null) {
                edge.get(accessEnc) || edge.getReverse(accessEnc)
            } else {
                true
            }
        }

        val snap = gh.locationIndex.findClosest(point.lat, point.lng, filter)
        if (!snap.isValid || snap.queryDistance > maxSnapDistM) return null
        val snapped = snap.snappedPoint
        return LatLng(snapped.lat, snapped.lon)
    }

    private fun requireHopper(): GraphHopper =
        hopper ?: throw IllegalStateException("GraphHopperEngine has not been started")

    override fun close() {
        hopper?.close()
        hopper = null
    }

    companion object {
        /**
         * Logs raw GraphHopper routing errors server-side and returns a clean localized
         * Polish user-facing error message without leaking raw English exception internals.
         */
        fun localizeRoutingErrors(errors: List<Throwable>, logger: Logger, context: String): String {
            val raw = errors.joinToString("; ") { "${it.javaClass.simpleName}: ${it.message}" }
            logger.warn("GraphHopper routing error ({}): {}", context, raw)
            return when {
                errors.any { it is PointNotFoundException } ->
                    "Nie znaleziono dostępnej drogi w pobliżu jednego z wybranych punktów. Przesuń znacznik bliżej drogi w granicach załadowanej mapy."
                errors.any { it is ConnectionNotFoundException } ->
                    "Nie udało się znaleźć połączenia między wybranymi punktami dla aktualnych filtrów nawierzchni i aktywności."
                else ->
                    "Nie udało się wyznaczyć trasy dla wybranych punktów i ustawień."
            }
        }
    }
}
