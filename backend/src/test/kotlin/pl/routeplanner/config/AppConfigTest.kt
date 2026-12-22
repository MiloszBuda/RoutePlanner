package pl.routeplanner.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppConfigTest {

    @Test
    fun `fromEnv defaults to full Poland region with MMAP dataAccess and bounded LM threads`() {
        val cfg = AppConfig.fromEnv(emptyMap())
        assertEquals(8080, cfg.port)
        assertEquals("poland", cfg.region)
        assertEquals("MMAP", cfg.dataAccess)
        assertTrue(cfg.lmPrepThreads in 1..4, "Default LM prep threads should be bounded to 1..4, got ${cfg.lmPrepThreads}")
        assertTrue(cfg.osmPbfPath.toString().endsWith("poland-latest.osm.pbf"))
        assertTrue(cfg.graphCacheDir.fileName.toString() == "poland")
        assertEquals(listOf("*"), cfg.corsAllowedOrigins)
    }

    @Test
    fun `parseDataAccess supports MMAP and RAM_STORE and falls back to MMAP on invalid input`() {
        assertEquals("MMAP", AppConfig.parseDataAccess(null))
        assertEquals("MMAP", AppConfig.parseDataAccess(""))
        assertEquals("MMAP", AppConfig.parseDataAccess("mmap"))
        assertEquals("RAM_STORE", AppConfig.parseDataAccess("ram_store"))
        assertEquals("RAM_STORE", AppConfig.parseDataAccess(" RAM_STORE "))
        assertEquals("MMAP", AppConfig.parseDataAccess("UNKNOWN_STORE"))
    }

    @Test
    fun `parseLmPrepThreads bounds default to max 4 and respects explicit env override`() {
        assertEquals(4, AppConfig.defaultLmPrepThreads(12))
        assertEquals(2, AppConfig.defaultLmPrepThreads(2))
        assertEquals(1, AppConfig.defaultLmPrepThreads(1))

        assertEquals(4, AppConfig.parseLmPrepThreads(null, availableProcessors = 12))
        assertEquals(4, AppConfig.parseLmPrepThreads("0", availableProcessors = 12))
        assertEquals(4, AppConfig.parseLmPrepThreads("-3", availableProcessors = 12))
        assertEquals(2, AppConfig.parseLmPrepThreads("2", availableProcessors = 12))
        assertEquals(6, AppConfig.parseLmPrepThreads("6", availableProcessors = 12))
        assertEquals(8, AppConfig.parseLmPrepThreads("64", availableProcessors = 8))
    }

    @Test
    fun `fromEnv respects explicit REGION, DATA_ACCESS, and LM_PREP_THREADS overrides`() {
        val cfg = AppConfig.fromEnv(
            mapOf(
                "PORT" to "8085",
                "REGION" to "podkarpackie",
                "DATA_ACCESS" to "RAM_STORE",
                "LM_PREP_THREADS" to "2",
                "CORS_ALLOWED_ORIGINS" to "https://routeplanner.vercel.app"
            )
        )
        assertEquals(8085, cfg.port)
        assertEquals("podkarpackie", cfg.region)
        assertEquals("RAM_STORE", cfg.dataAccess)
        assertEquals(2, cfg.lmPrepThreads)
        assertEquals(listOf("https://routeplanner.vercel.app"), cfg.corsAllowedOrigins)
        assertTrue(cfg.graphCacheDir.fileName.toString() == "podkarpackie")
    }
}
