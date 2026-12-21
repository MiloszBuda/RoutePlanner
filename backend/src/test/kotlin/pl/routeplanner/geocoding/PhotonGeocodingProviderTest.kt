package pl.routeplanner.geocoding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.api.BBox
import pl.routeplanner.api.GeocodeResult
import pl.routeplanner.createObjectMapper

class PhotonGeocodingProviderTest {

    @Test
    fun `parseFeatures extracts Polish location name, label, coordinates and type`() {
        val sampleJson = """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [22.0047, 50.0375] },
                  "properties": {
                    "name": "Rzeszów",
                    "state": "Województwo podkarpackie",
                    "country": "Polska",
                    "type": "city"
                  }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [22.2294, 50.0686] },
                  "properties": {
                    "name": "Łańcut",
                    "state": "Województwo podkarpackie",
                    "country": "Polska",
                    "type": "city"
                  }
                }
              ]
            }
        """.trimIndent()

        val provider = PhotonGeocodingProvider(objectMapper = createObjectMapper())
        val results = provider.parseFeatures(sampleJson)

        assertEquals(2, results.size)
        assertEquals("Rzeszów", results[0].name)
        assertEquals("Rzeszów, Województwo podkarpackie", results[0].label)
        assertEquals(50.0375, results[0].lat, 1e-6)
        assertEquals(22.0047, results[0].lng, 1e-6)
        assertEquals("city", results[0].type)
    }

    @Test
    fun `does not negative-cache transient failures and remembers lang=pl 400 fallback`() {
        val langsCalled = mutableListOf<String>()
        var failNext = true
        var lastLat: Double? = -999.0
        var lastLng: Double? = -999.0

        val provider = object : PhotonGeocodingProvider(objectMapper = createObjectMapper()) {
            override fun fetchFromPhoton(
                query: String,
                biasLat: Double?,
                biasLng: Double?,
                bbox: BBox?,
                limit: Int,
                lang: String
            ): FetchOutcome {
                langsCalled.add(lang)
                lastLat = biasLat
                lastLng = biasLng
                if (lang == "pl") return FetchOutcome.BadRequest
                if (failNext) return FetchOutcome.TransientFailure
                return FetchOutcome.Success(listOf(GeocodeResult("Rzeszów", "Rzeszów", 50.0375, 22.0047, "city")))
            }
        }

        // 1. Transient failure with NaN/Infinity bias coords -> ignored bias, returns empty, NOT cached
        val first = provider.search("Rzeszów", biasLat = Double.NaN, biasLng = Double.POSITIVE_INFINITY)
        assertTrue(first.isEmpty())
        assertNull(lastLat)
        assertNull(lastLng)
        assertEquals(listOf("pl", "default"), langsCalled)

        // 2. Retry same query once Photon recovers -> skips lang=pl (remembered 400!) and succeeds
        failNext = false
        val second = provider.search("Rzeszów")
        assertEquals(1, second.size)
        assertEquals(listOf("pl", "default", "default"), langsCalled)

        // 3. Third call hits cache -> zero extra Photon calls
        val third = provider.search("Rzeszów")
        assertEquals(1, third.size)
        assertEquals(3, langsCalled.size)

        // 4. Over-200-char query rejected cleanly
        assertTrue(provider.search("a".repeat(201)).isEmpty())
    }
}
