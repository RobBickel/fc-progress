package com.firechannel.progress

import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

fun interface EpisodeOrder { fun episodes(seriesId: String): SeriesEpisodes? }

/**
 * Episode order from fc-catalog's read API (released episodes only, so nothing scheduled is ever chosen). Cached for
 * at most [ttl] and never past a cache max-age the catalog sends, so a new release is picked up on time.
 */
class CatalogEpisodeOrder(private val base: String, private val ttl: Duration = Duration.ofSeconds(30)) : EpisodeOrder {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private val cache = ConcurrentHashMap<String, Pair<Long, SeriesEpisodes?>>()
    private fun get(path: String): Pair<JsonObject?, Long> {
        val res = http.send(HttpRequest.newBuilder(URI(base.trimEnd('/') + path)).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString())
        val maxAge = res.headers().firstValue("Cache-Control").orElse("").substringAfter("max-age=", "").toLongOrNull()
        return (if (res.statusCode() == 200) Json.parseToJsonElement(res.body()).jsonObject else null) to (maxAge ?: ttl.seconds)
    }
    override fun episodes(seriesId: String): SeriesEpisodes? {
        cache[seriesId]?.let { (until, v) -> if (System.currentTimeMillis() < until) return v }
        val id = URLEncoder.encode(seriesId, Charsets.UTF_8)
        val (page, maxAge) = get("/v1/series/$id")
        val result = page?.let { p ->
            val eps = p["seasons"]!!.jsonArray.map { it.jsonObject["season"]!!.jsonPrimitive.int }.flatMap { n ->
                get("/v1/series/$id/seasons/$n").first?.get("episodes")?.jsonArray?.map { Ep(it.jsonObject["id"]!!.jsonPrimitive.content, n) } ?: emptyList()
            }.sortedWith(compareBy({ if (it.season == 0) Int.MAX_VALUE else it.season }))
            SeriesEpisodes(eps, p["series"]?.jsonObject?.get("series")?.jsonObject?.get("nextReleaseAt")?.jsonPrimitive?.contentOrNull)
        }
        cache[seriesId] = System.currentTimeMillis() + minOf(ttl.seconds, maxAge) * 1000 to result
        return result
    }
}
