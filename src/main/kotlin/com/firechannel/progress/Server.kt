package com.firechannel.progress

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.plugins.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Clock

@Serializable data class Problem(val type: String, val title: String, val status: Int, val detail: String? = null)

/** progress.yaml. Logs never include tokens or account ids (architecture §4). */
fun Application.module(store: ProgressStore, tokens: Tokens, order: EpisodeOrder, clock: Clock = Clock.systemUTC(), registrationsPerMinute: Int = 10) {
    install(ContentNegotiation) { json(Json { explicitNulls = false }) }
    install(CORS) { anyHost(); allowMethod(HttpMethod.Put); allowMethod(HttpMethod.Delete); allowHeader(HttpHeaders.Authorization); allowHeader(HttpHeaders.ContentType) }
    val registrations = HashMap<String, MutableList<Long>>()

    suspend fun ApplicationCall.problem(s: HttpStatusCode, type: String, detail: String? = null) =
        respondText(Json.encodeToString(Problem.serializer(), Problem(type, s.description, s.value, detail)), ContentType.parse("application/problem+json"), s)
    suspend fun ApplicationCall.account(): String? {
        val a = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")?.trim()?.let { tokens.verify(it) }
        if (a == null) problem(HttpStatusCode.Unauthorized, "unauthenticated")
        return a
    }

    routing {
        get("/health") { call.respondText("""{"status":"ok"}""", ContentType.Application.Json) }
        post("/v1/devices") {
            // Unauthenticated by design (decision 005), so limited per address.
            val ip = call.request.origin.remoteAddress; val now = clock.millis()
            val allowed = synchronized(registrations) {
                val recent = registrations.getOrPut(ip) { mutableListOf() }.apply { removeIf { now - it >= 60_000 } }
                (recent.size < registrationsPerMinute).also { if (it) recent += now }
            }
            if (!allowed) return@post call.problem(HttpStatusCode.TooManyRequests, "rate_limited")
            call.respond(HttpStatusCode.Created, DeviceToken(tokens.issue().second))
        }
        delete("/v1/progress") { call.account()?.let { store.clear(it); call.respond(HttpStatusCode.NoContent) } }
        put("/v1/progress/{titleId}") {
            val acct = call.account() ?: return@put
            val r = runCatching { call.receive<ProgressReport>() }.getOrNull()
            if (r == null || r.positionSec < 0 || r.durationSec <= 0 || !r.positionSec.isFinite() || !r.durationSec.isFinite())
                return@put call.problem(HttpStatusCode.BadRequest, "bad_request", "positionSec >= 0 and durationSec > 0 are required")
            store.put(acct, call.parameters["titleId"]!!, minOf(r.positionSec, r.durationSec), r.durationSec)
            call.respond(HttpStatusCode.NoContent)
        }
        get("/v1/progress/{titleId}") {
            val acct = call.account() ?: return@get
            call.respond(store.get(acct, call.parameters["titleId"]!!) ?: return@get call.problem(HttpStatusCode.NotFound, "not_found"))
        }
        get("/v1/progress/series/{seriesId}/next") {
            val acct = call.account() ?: return@get
            // The catalog decides the order; if it can't be reached, say so (clients open the series the plain way).
            val eps = try { order.episodes(call.parameters["seriesId"]!!) }
                catch (e: java.io.IOException) { return@get call.problem(HttpStatusCode.ServiceUnavailable, "catalog_unavailable") }
                ?: return@get call.problem(HttpStatusCode.NotFound, "not_found")
            call.respond(nextEpisode(store, acct, eps) ?: return@get call.problem(HttpStatusCode.NotFound, "no_released_episodes"))
        }
    }
}
