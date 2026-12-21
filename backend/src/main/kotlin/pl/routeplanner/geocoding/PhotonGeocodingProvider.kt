package pl.routeplanner.geocoding

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import pl.routeplanner.api.BBox
import pl.routeplanner.api.GeocodeResult
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Collections
import java.util.Locale

class PhotonGeocodingProvider(
    private val baseUrl: String = "https://photon.komoot.io/api",
    private val objectMapper: ObjectMapper,
    private val maxCacheEntries: Int = 256,
    private val cacheTtlMs: Long = 10 * 60 * 1000L
) : GeocodingProvider {

    private val logger = LoggerFactory.getLogger(PhotonGeocodingProvider::class.java)
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private data class CacheEntry(val results: List<GeocodeResult>, val expiresAt: Long)

    private val cache: MutableMap<String, CacheEntry> = Collections.synchronizedMap(
        object : LinkedHashMap<String, CacheEntry>(maxCacheEntries + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
                return size > maxCacheEntries
            }
        }
    )

    override fun search(
        query: String,
        biasLat: Double?,
        biasLng: Double?,
        bbox: BBox?,
        limit: Int
    ): List<GeocodeResult> {
        val cleaned = query.trim()
        if (cleaned.length < 2) return emptyList()

        val key = buildCacheKey(cleaned, biasLat, biasLng, bbox, limit)
        val now = System.currentTimeMillis()
        synchronized(cache) {
            val cached = cache[key]
            if (cached != null && cached.expiresAt > now) {
                return cached.results
            }
        }

        // Photon supports lang=default, en, de, fr; lang=pl may return 400 on some Photon instances.
        // Try lang=pl first as specified, and gracefully fall back to lang=default if Photon rejects it.
        val results = fetchFromPhoton(cleaned, biasLat, biasLng, bbox, limit, lang = "pl")
            ?: fetchFromPhoton(cleaned, biasLat, biasLng, bbox, limit, lang = "default")
            ?: emptyList()

        synchronized(cache) {
            cache[key] = CacheEntry(results, now + cacheTtlMs)
        }
        return results
    }

    private fun fetchFromPhoton(
        query: String,
        biasLat: Double?,
        biasLng: Double?,
        bbox: BBox?,
        limit: Int,
        lang: String
    ): List<GeocodeResult>? {
        return try {
            val params = mutableListOf(
                "q=${URLEncoder.encode(query, StandardCharsets.UTF_8)}",
                "limit=$limit",
                "lang=$lang"
            )
            if (biasLat != null && biasLng != null) {
                params += String.format(Locale.US, "lat=%.5f", biasLat)
                params += String.format(Locale.US, "lon=%.5f", biasLng)
            } else if (bbox != null) {
                val centerLat = (bbox.minLat + bbox.maxLat) / 2.0
                val centerLng = (bbox.minLng + bbox.maxLng) / 2.0
                params += String.format(Locale.US, "lat=%.5f", centerLat)
                params += String.format(Locale.US, "lon=%.5f", centerLng)
            }
            if (bbox != null) {
                // Photon bbox format: minLon,minLat,maxLon,maxLat
                val padLat = 0.5
                val padLng = 0.5
                params += String.format(
                    Locale.US,
                    "bbox=%.4f,%.4f,%.4f,%.4f",
                    bbox.minLng - padLng,
                    bbox.minLat - padLat,
                    bbox.maxLng + padLng,
                    bbox.maxLat + padLat
                )
            }

            val url = "$baseUrl?${params.joinToString("&")}"
            val req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(5))
                .header("User-Agent", "RoutePlanner/1.0 (Polish outdoor route planner)")
                .header("Accept", "application/json")
                .GET()
                .build()

            val resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (resp.statusCode() !in 200..299) {
                logger.debug("Photon request (lang={}) returned status {}", lang, resp.statusCode())
                return null
            }
            parseFeatures(resp.body())
        } catch (ex: Exception) {
            logger.warn("Photon geocoding error (lang={}): {}", lang, ex.message)
            null
        }
    }

    internal fun parseFeatures(json: String): List<GeocodeResult> {
        val root: JsonNode = objectMapper.readTree(json)
        val features = root.path("features")
        if (!features.isArray) return emptyList()

        val seen = HashSet<String>()
        val results = mutableListOf<GeocodeResult>()
        for (feature in features) {
            val coords = feature.path("geometry").path("coordinates")
            if (!coords.isArray || coords.size() < 2) continue
            val lng = coords[0].asDouble()
            val lat = coords[1].asDouble()
            val props = feature.path("properties")

            val name = props.path("name").asText("").ifBlank {
                props.path("street").asText("").ifBlank {
                    props.path("city").asText("")
                }
            }
            if (name.isBlank()) continue

            val parts = linkedSetOf<String>()
            parts.add(name)
            val street = props.path("street").asText("")
            val houseNumber = props.path("housenumber").asText("")
            if (street.isNotBlank() && street != name) {
                parts.add(if (houseNumber.isNotBlank()) "$street $houseNumber" else street)
            }
            val city = props.path("city").asText("")
                .ifBlank { props.path("town").asText("") }
                .ifBlank { props.path("village").asText("") }
                .ifBlank { props.path("locality").asText("") }
            if (city.isNotBlank()) parts.add(city)
            val state = props.path("state").asText("")
            if (state.isNotBlank()) parts.add(state)
            val country = props.path("country").asText("")
            if (country.isNotBlank() && country != "Polska" && country != "Poland") {
                parts.add(country)
            }

            val label = parts.joinToString(", ")
            val type = props.path("type").asText("")
                .ifBlank { props.path("osm_value").asText("place") }

            val dedupKey = "${label.lowercase()}|${"%.4f".format(Locale.US, lat)}|${"%.4f".format(Locale.US, lng)}"
            if (seen.add(dedupKey)) {
                results.add(
                    GeocodeResult(
                        name = name,
                        label = label,
                        lat = lat,
                        lng = lng,
                        type = type
                    )
                )
            }
        }
        return results
    }

    private fun buildCacheKey(
        query: String,
        biasLat: Double?,
        biasLng: Double?,
        bbox: BBox?,
        limit: Int
    ): String {
        val latKey = biasLat?.let { String.format(Locale.US, "%.2f", it) } ?: "-"
        val lngKey = biasLng?.let { String.format(Locale.US, "%.2f", it) } ?: "-"
        val bboxKey = bbox?.let {
            String.format(Locale.US, "%.1f,%.1f,%.1f,%.1f", it.minLat, it.minLng, it.maxLat, it.maxLng)
        } ?: "-"
        return "${query.lowercase()}|$latKey|$lngKey|$bboxKey|$limit"
    }
}
