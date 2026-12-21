package pl.routeplanner.geocoding

import pl.routeplanner.api.BBox
import pl.routeplanner.api.GeocodeResult

interface GeocodingProvider {
    fun search(
        query: String,
        biasLat: Double? = null,
        biasLng: Double? = null,
        bbox: BBox? = null,
        limit: Int = 7
    ): List<GeocodeResult>
}
