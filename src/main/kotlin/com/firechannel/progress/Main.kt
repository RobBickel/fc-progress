package com.firechannel.progress

import io.ktor.server.engine.*
import io.ktor.server.netty.*

/** Configuration from the environment only. The token secret is never defaulted outside PROGRESS_ENV=dev. */
fun main() {
    val env = System.getenv()
    val dev = env["PROGRESS_ENV"] == "dev"
    val secret = env["PROGRESS_TOKEN_SECRET"] ?: if (dev) "dev-only-progress-secret-change-me-0123456789" else error("PROGRESS_TOKEN_SECRET is required")
    val store: ProgressStore = env["PROGRESS_DB_URL"]?.let { PostgresStore.connect(it, env["PROGRESS_DB_USER"] ?: "progress", env["PROGRESS_DB_PASSWORD"] ?: "") }
        ?: if (dev) MemoryStore() else error("PROGRESS_DB_URL is required")
    val order = CatalogEpisodeOrder(env["PROGRESS_CATALOG_URL"] ?: "http://localhost:8097")
    // Registrations per address per minute (decision 005: registration is unauthenticated). Load tests raise it.
    val perMinute = env["PROGRESS_REGISTRATIONS_PER_MINUTE"]?.toInt() ?: 10
    embeddedServer(Netty, port = env["PORT"]?.toInt() ?: 8096) { module(store, Tokens(secret), order, registrationsPerMinute = perMinute) }.start(wait = true)
}
