package pl.routeplanner.config

import io.javalin.Javalin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.routeplanner.configureCors
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class CorsConfigTest {

    @Test
    fun `parseCorsAllowedOrigins handles default wildcard, blanks, trimming, and deduplication`() {
        assertEquals(listOf("*"), AppConfig.parseCorsAllowedOrigins(null))
        assertEquals(listOf("*"), AppConfig.parseCorsAllowedOrigins(""))
        assertEquals(listOf("*"), AppConfig.parseCorsAllowedOrigins("   , , "))
        assertEquals(listOf("*"), AppConfig.parseCorsAllowedOrigins("*"))
        assertEquals(listOf("*"), AppConfig.parseCorsAllowedOrigins("https://routeplanner.vercel.app, *"))

        assertEquals(
            listOf("https://routeplanner.vercel.app", "http://localhost:5173"),
            AppConfig.parseCorsAllowedOrigins(" https://routeplanner.vercel.app/ , http://localhost:5173/ , https://routeplanner.vercel.app ")
        )
    }

    @Test
    fun `Javalin CORS allows any origin with wildcard and restricts origins when configured`() {
        val client = HttpClient.newHttpClient()

        // 1. Default wildcard (*) allows arbitrary Origin
        val wildcardApp = Javalin.create { cfg -> configureCors(cfg, listOf("*")) }
        wildcardApp.get("/ping") { it.result("ok") }
        wildcardApp.start(0)
        try {
            val port = wildcardApp.port()
            val resp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/ping"))
                    .header("Origin", "https://any-frontend.vercel.app")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, resp.statusCode())
            assertEquals("*", resp.headers().firstValue("Access-Control-Allow-Origin").orElse(null))
        } finally {
            wildcardApp.stop()
        }

        // 2. Restricted list allows configured origins and omits header for disallowed origins
        val restrictedOrigins = AppConfig.parseCorsAllowedOrigins(
            "https://routeplanner.vercel.app, http://localhost:5173"
        )
        val restrictedApp = Javalin.create { cfg -> configureCors(cfg, restrictedOrigins) }
        restrictedApp.get("/ping") { it.result("ok") }
        restrictedApp.start(0)
        try {
            val port = restrictedApp.port()

            val allowedResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/ping"))
                    .header("Origin", "https://routeplanner.vercel.app")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals(200, allowedResp.statusCode())
            assertEquals(
                "https://routeplanner.vercel.app",
                allowedResp.headers().firstValue("Access-Control-Allow-Origin").orElse(null)
            )

            val disallowedResp = client.send(
                HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:$port/ping"))
                    .header("Origin", "https://evil.example.com")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertTrue(
                disallowedResp.headers().firstValue("Access-Control-Allow-Origin").isEmpty,
                "Disallowed origin must not receive Access-Control-Allow-Origin header"
            )
        } finally {
            restrictedApp.stop()
        }
    }
}
