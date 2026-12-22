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
    val corsAllowedOrigins: List<String> = listOf("*")
) {
    companion object {
        fun fromEnv(): AppConfig {
            val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
            val region = System.getenv("REGION")?.ifBlank { null } ?: "podkarpackie"
            val osmPbfPath = resolvePath(
                envVar = "OSM_PBF_PATH",
                candidates = listOf(
                    "../data/osm/${region}-latest.osm.pbf",
                    "data/osm/${region}-latest.osm.pbf",
                    "/app/data/osm/${region}-latest.osm.pbf"
                ),
                defaultFallback = "../data/osm/${region}-latest.osm.pbf"
            )
            val dataBaseDir = osmPbfPath.parent?.parent ?: Path.of("../data").toAbsolutePath().normalize()
            val graphCacheDir = System.getenv("GRAPH_CACHE_DIR")?.ifBlank { null }
                ?.let { Path.of(it).toAbsolutePath().normalize() }
                ?: dataBaseDir.resolve("graph-cache").resolve(region).toAbsolutePath().normalize()
            val elevationCacheDir = System.getenv("ELEVATION_CACHE_DIR")?.ifBlank { null }
                ?.let { Path.of(it).toAbsolutePath().normalize() }
                ?: dataBaseDir.resolve("elevation").toAbsolutePath().normalize()
            val enableElevation = System.getenv("ENABLE_ELEVATION")?.lowercase()?.let {
                it != "false" && it != "0"
            } ?: true
            val photonBaseUrl = System.getenv("PHOTON_BASE_URL")?.ifBlank { null }
                ?: "https://photon.komoot.io/api"
            val corsAllowedOrigins = parseCorsAllowedOrigins(System.getenv("CORS_ALLOWED_ORIGINS"))

            return AppConfig(
                port = port,
                region = region,
                osmPbfPath = osmPbfPath,
                graphCacheDir = graphCacheDir,
                elevationCacheDir = elevationCacheDir,
                enableElevation = enableElevation,
                photonBaseUrl = photonBaseUrl,
                corsAllowedOrigins = corsAllowedOrigins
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

        private fun resolvePath(envVar: String, candidates: List<String>, defaultFallback: String): Path {
            val fromEnv = System.getenv(envVar)?.ifBlank { null }
            if (fromEnv != null) {
                return Path.of(fromEnv).toAbsolutePath().normalize()
            }
            for (candidate in candidates) {
                val p = Path.of(candidate).toAbsolutePath().normalize()
                if (Files.exists(p)) return p
            }
            return Path.of(defaultFallback).toAbsolutePath().normalize()
        }
    }
}
