package pl.routeplanner.geocoding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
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
}
