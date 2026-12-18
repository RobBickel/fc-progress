package com.firechannel.progress

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApiTest {
    private val clock = TestClock()
    private val store = MemoryStore(clock)
    private val tokens = Tokens("test-secret-0123456789abcdef0123")
    private val catalog = object : EpisodeOrder {
        override fun episodes(seriesId: String) = if (seriesId == "fargo") SeriesEpisodes(listOf(Ep("fargo-s1e1", 1), Ep("fargo-s1e2", 1)), null) else null
    }
    private fun ApplicationTestBuilder.app(registrationsPerMinute: Int = 10) =
        application { module(store, tokens, catalog, clock, registrationsPerMinute) }
    private suspend fun ApplicationTestBuilder.register() =
        Json.parseToJsonElement(client.post("/v1/devices").bodyAsText()).jsonObject["token"]!!.jsonPrimitive.content
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun `register, report a position, read it back`() = testApplication {
        app()
        val res = client.post("/v1/devices")
        assertEquals(HttpStatusCode.Created, res.status)
        val token = json(res.bodyAsText())["token"]!!.jsonPrimitive.content
        val put = client.put("/v1/progress/sintel") { bearerAuth(token); contentType(ContentType.Application.Json); setBody("""{"positionSec":312.5,"durationSec":888}""") }
        assertEquals(HttpStatusCode.NoContent, put.status)
        val p = json(client.get("/v1/progress/sintel") { bearerAuth(token) }.bodyAsText())
        assertEquals(312.5, p["positionSec"]!!.jsonPrimitive.double); assertEquals(false, p["finished"]!!.jsonPrimitive.boolean)
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/progress/never") { bearerAuth(token) }.status)
    }

    @Test fun `no token, or someone else's, sees nothing`() = testApplication {
        app()
        val a = register(); val b = register()
        client.put("/v1/progress/sintel") { bearerAuth(a); contentType(ContentType.Application.Json); setBody("""{"positionSec":10,"durationSec":888}""") }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/progress/sintel").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/progress/sintel") { bearerAuth("v1.forged.sig") }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/progress/sintel") { bearerAuth(b) }.status)
    }

    @Test fun `bad reports are rejected`() = testApplication {
        app()
        val t = register()
        for (body in listOf("""{"positionSec":-1,"durationSec":10}""", """{"positionSec":1,"durationSec":0}""", """{"positionSec":1}""", "nope"))
            assertEquals(HttpStatusCode.BadRequest, client.put("/v1/progress/x") { bearerAuth(t); contentType(ContentType.Application.Json); setBody(body) }.status, body)
    }

    @Test fun `next episode for a series, and 404 for an unknown one`() = testApplication {
        app()
        val t = register()
        client.put("/v1/progress/fargo-s1e1") { bearerAuth(t); contentType(ContentType.Application.Json); setBody("""{"positionSec":999,"durationSec":1000}""") }
        val n = json(client.get("/v1/progress/series/fargo/next") { bearerAuth(t) }.bodyAsText())
        assertEquals("fargo-s1e2", n["titleId"]!!.jsonPrimitive.content); assertEquals("next", n["reason"]!!.jsonPrimitive.content)
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/progress/series/nope/next") { bearerAuth(t) }.status)
    }

    @Test fun `when the catalog can't be reached, next episode says so (503) instead of failing`() = testApplication {
        application { module(store, tokens, { throw java.net.ConnectException("Connection refused") }, clock) }
        val t = register()
        val res = client.get("/v1/progress/series/fargo/next") { bearerAuth(t) }
        assertEquals(HttpStatusCode.ServiceUnavailable, res.status)
        assertTrue(res.bodyAsText().contains("catalog_unavailable"))
    }

    @Test fun `a viewer can delete their whole history`() = testApplication {
        app()
        val t = register()
        client.put("/v1/progress/sintel") { bearerAuth(t); contentType(ContentType.Application.Json); setBody("""{"positionSec":10,"durationSec":888}""") }
        assertEquals(HttpStatusCode.NoContent, client.delete("/v1/progress") { bearerAuth(t) }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/progress/sintel") { bearerAuth(t) }.status)
    }

    @Test fun `registrations are rate limited per address`() = testApplication {
        app(registrationsPerMinute = 3)
        val codes = (1..4).map { client.post("/v1/devices").status }
        assertEquals(listOf(HttpStatusCode.Created, HttpStatusCode.Created, HttpStatusCode.Created, HttpStatusCode.TooManyRequests), codes)
        clock.advance(61)
        assertTrue(client.post("/v1/devices").status == HttpStatusCode.Created, "a minute later it's allowed again")
    }
}
