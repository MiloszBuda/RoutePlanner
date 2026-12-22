package pl.routeplanner.config

import java.nio.file.Files
import java.nio.file.Path

data class AppConfig(
    val port: Int,
    val region: String,
    val osmPbfPath: Path,
    val graphCacheDir: Path,
    val elevationCacheDir: Path,
    val enableElevation: Boolean,
    val photonBaseUrl: String,
    val corsAllowedOrigins: List<String> = listOf("*"),
    val dataAccess: String = DEFAULT_DATA_ACCESS,
    val lmPrepThreads: Int = defaultLmPrepThreads()
) {
    companion object {
        const val DEFAULT_REGION = "poland"
        const val DEFAULT_DATA_ACCESS = "MMAP"

        private val supportedDataAccessTypes = setOf("MMAP", "MMAP_RO", "RAM_STORE", "RAM")

        fun fromEnv(env: Map<String, String> = System.getenv()): AppConfig {
            val port = env["PORT"]?.toIntOrNull() ?: 8080
            val region = env["REGION"]?.trim()?.lowercase()?.ifBlank { null } ?: DEFAULT_REGION
            val osmPbfPath = resolvePath(
                explicitPath = env["OSM_PBF_PATH"],
                candidates = defaultOsmCandidates(region),
                defaultFallback = "../data/osm/${region}-latest.osm.pbf"
            )
            val dataBaseDir = osmPbfPath.parent?.parent ?: Path.of("../data").toAbsolutePath().normalize()
            val graphCacheDir = env["GRAPH_CACHE_DIR"]?.ifBlank { null }
                ?.let { Path.of(it).toAbsolutePath().normalize() }
                ?: dataBaseDir.resolve("graph-cache").resolve(region).toAbsolutePath().normalize()
            val elevationCacheDir = env["ELEVATION_CACHE_DIR"]?.ifBlank { null }
                ?.let { Path.of(it).toAbsolutePath().normalize() }
                ?: dataBaseDir.resolve("elevation").toAbsolutePath().normalize()
            val enableElevation = env["ENABLE_ELEVATION"]?.lowercase()?.let {
                it != "false" && it != "0"
            } ?: true
            val photonBaseUrl = env["PHOTON_BASE_URL"]?.ifBlank { null }
                ?: "https://photon.komoot.io/api"
            val corsAllowedOrigins = parseCorsAllowedOrigins(env["CORS_ALLOWED_ORIGINS"])
            val dataAccess = parseDataAccess(env["DATA_ACCESS"])
            val lmPrepThreads = parseLmPrepThreads(env["LM_PREP_THREADS"])

            return AppConfig(
                port = port,
                region = region,
                osmPbfPath = osmPbfPath,
                graphCacheDir = graphCacheDir,
                elevationCacheDir = elevationCacheDir,
                enableElevation = enableElevation,
                photonBaseUrl = photonBaseUrl,
                corsAllowedOrigins = corsAllowedOrigins,
                dataAccess = dataAccess,
                lmPrepThreads = lmPrepThreads
            )
        }

        /**
         * Creates a config explicitly pinned to [region] (e.g. `"podkarpackie"` for fast
         * regional integration tests regardless of default `REGION=poland`).
         */
        fun forRegion(
            region: String,
            dataAccess: String = DEFAULT_DATA_ACCESS,
            enableElevation: Boolean = true
        ): AppConfig {
            val normalizedRegion = region.trim().lowercase()
            val osmPbfPath = resolvePath(
                explicitPath = null,
                candidates = defaultOsmCandidates(normalizedRegion),
                defaultFallback = "../data/osm/${normalizedRegion}-latest.osm.pbf"
            )
            val dataBaseDir = osmPbfPath.parent?.parent ?: Path.of("../data").toAbsolutePath().normalize()
            return AppConfig(
                port = 8080,
                region = normalizedRegion,
                osmPbfPath = osmPbfPath,
                graphCacheDir = dataBaseDir.resolve("graph-cache").resolve(normalizedRegion).toAbsolutePath().normalize(),
                elevationCacheDir = dataBaseDir.resolve("elevation").toAbsolutePath().normalize(),
                enableElevation = enableElevation,
                photonBaseUrl = "https://photon.komoot.io/api",
                corsAllowedOrigins = listOf("*"),
                dataAccess = parseDataAccess(dataAccess),
                lmPrepThreads = defaultLmPrepThreads()
            )
        }

        fun parseCorsAllowedOrigins(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return listOf("*")
            val parsed = raw.split(",")
                .map { it.trim().trimEnd('/') }
                .filter { it.isNotBlank() }
                .distinct()
            if (parsed.isEmpty() || parsed.contains("*")) {
                return listOf("*")
            }
            return parsed
        }

        fun parseDataAccess(raw: String?): String {
            val normalized = raw?.trim()?.uppercase()?.ifBlank { null } ?: return DEFAULT_DATA_ACCESS
            return if (normalized in supportedDataAccessTypes) normalized else DEFAULT_DATA_ACCESS
        }

        fun defaultLmPrepThreads(availableProcessors: Int = Runtime.getRuntime().availableProcessors()): Int =
            minOf(4, availableProcessors.coerceAtLeast(1))

        fun parseLmPrepThreads(
            raw: String?,
            availableProcessors: Int = Runtime.getRuntime().availableProcessors()
        ): Int {
            val maxCores = availableProcessors.coerceAtLeast(1)
            val parsed = raw?.trim()?.toIntOrNull()
            return if (parsed == null || parsed <= 0) {
                defaultLmPrepThreads(maxCores)
            } else {
                parsed.coerceIn(1, maxCores)
            }
        }

        private fun defaultOsmCandidates(region: String): List<String> = listOf(
            "../data/osm/${region}-latest.osm.pbf",
            "data/osm/${region}-latest.osm.pbf",
            "/app/data/osm/${region}-latest.osm.pbf"
        )

        private fun resolvePath(
            explicitPath: String?,
            candidates: List<String>,
            defaultFallback: String
        ): Path {
            if (!explicitPath.isNullOrBlank()) {
                return Path.of(explicitPath).toAbsolutePath().normalize()
            }
            for (candidate in candidates) {
                val p = Path.of(candidate).toAbsolutePath().normalize()
                if (Files.exists(p)) return p
            }
            return Path.of(defaultFallback).toAbsolutePath().normalize()
        }
    }
}
