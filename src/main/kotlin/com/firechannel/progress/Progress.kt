package com.firechannel.progress

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.serialization.Serializable
import org.flywaydb.core.Flyway
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Clock
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** fc-contracts progress.yaml */
@Serializable data class ProgressReport(val positionSec: Double, val durationSec: Double)
@Serializable data class Progress(val titleId: String, val positionSec: Double, val durationSec: Double, val finished: Boolean, val updatedAt: String)
@Serializable data class NextEpisode(val titleId: String, val resumeSec: Double, val reason: String, val nextReleaseAt: String? = null)
@Serializable data class DeviceToken(val token: String)

/** Watched to 95 % counts as finished (architecture §6.1c; no credits markers in the catalog yet). */
const val FINISHED_AT = 0.95
fun finished(position: Double, duration: Double) = position >= duration * FINISHED_AT

/**
 * Decision 005: a device's token names a random account id and is signed (HMAC-SHA256), so it can't be forged or
 * pointed at someone else's history. Format: v1.<account>.<signature>.
 */
class Tokens(secret: String) {
    init { require(secret.length >= 32) { "the token secret must be at least 32 characters" } }
    private val key = SecretKeySpec(secret.toByteArray(), "HmacSHA256")
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val random = SecureRandom()
    private fun sign(account: String) = b64.encodeToString(Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("v1.$account".toByteArray()))

    fun issue(): Pair<String, String> {
        val account = b64.encodeToString(ByteArray(16).also { random.nextBytes(it) })
        return account to "v1.$account.${sign(account)}"
    }
    fun verify(token: String): String? {
        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != "v1" || parts[1].isEmpty()) return null
        return parts[1].takeIf { MessageDigest.isEqual(sign(it).toByteArray(), parts[2].toByteArray()) }
    }
}

interface ProgressStore {
    fun put(account: String, titleId: String, position: Double, duration: Double)
    fun get(account: String, titleId: String): Progress?
    /** Of these titles, the one this account watched most recently. */
    fun latest(account: String, titleIds: List<String>): Progress?
    fun clear(account: String)
}

class MemoryStore(private val clock: Clock = Clock.systemUTC()) : ProgressStore {
    private val rows = HashMap<Pair<String, String>, Progress>()
    @Synchronized override fun put(account: String, titleId: String, position: Double, duration: Double) {
        rows[account to titleId] = Progress(titleId, position, duration, finished(position, duration), clock.instant().toString())
    }
    @Synchronized override fun get(account: String, titleId: String) = rows[account to titleId]
    @Synchronized override fun latest(account: String, titleIds: List<String>) =
        titleIds.mapNotNull { rows[account to it] }.maxByOrNull { it.updatedAt }
    @Synchronized override fun clear(account: String) { rows.keys.removeIf { it.first == account } }
}

class PostgresStore(private val ds: HikariDataSource, private val clock: Clock) : ProgressStore, AutoCloseable {
    companion object {
        fun connect(url: String, user: String, password: String, clock: Clock = Clock.systemUTC(), poolSize: Int = 8): PostgresStore {
            val ds = HikariDataSource(HikariConfig().apply { jdbcUrl = url; username = user; this.password = password; maximumPoolSize = poolSize; minimumIdle = 1 })
            Flyway.configure().dataSource(ds).load().migrate()
            return PostgresStore(ds, clock)
        }
    }
    override fun close() = ds.close()
    private fun row(rs: java.sql.ResultSet) = Progress(rs.getString("title_id"), rs.getDouble("position_sec"), rs.getDouble("duration_sec"),
        rs.getBoolean("finished"), rs.getTimestamp("updated_at").toInstant().toString())

    override fun put(account: String, titleId: String, position: Double, duration: Double) { ds.connection.use { c ->
        c.prepareStatement("""INSERT INTO progress (account_ref, title_id, position_sec, duration_sec, finished, updated_at) VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (account_ref, title_id) DO UPDATE SET position_sec = EXCLUDED.position_sec, duration_sec = EXCLUDED.duration_sec,
            finished = EXCLUDED.finished, updated_at = EXCLUDED.updated_at""").use {
            it.setString(1, account); it.setString(2, titleId); it.setDouble(3, position); it.setDouble(4, duration)
            it.setBoolean(5, finished(position, duration)); it.setTimestamp(6, Timestamp.from(clock.instant())); it.executeUpdate()
        }
    } }
    override fun get(account: String, titleId: String): Progress? = ds.connection.use { c ->
        c.prepareStatement("SELECT * FROM progress WHERE account_ref = ? AND title_id = ?").use { st ->
            st.setString(1, account); st.setString(2, titleId); st.executeQuery().use { if (it.next()) row(it) else null }
        }
    }
    override fun latest(account: String, titleIds: List<String>): Progress? = ds.connection.use { c ->
        c.prepareStatement("SELECT * FROM progress WHERE account_ref = ? AND title_id = ANY(?) ORDER BY updated_at DESC LIMIT 1").use { st ->
            st.setString(1, account); st.setArray(2, c.createArrayOf("text", titleIds.toTypedArray())); st.executeQuery().use { if (it.next()) row(it) else null }
        }
    }
    override fun clear(account: String) { ds.connection.use { c -> c.prepareStatement("DELETE FROM progress WHERE account_ref = ?").use { it.setString(1, account); it.executeUpdate() } } }
}

/** A series' released episodes in watching order, from the catalog's read API. */
data class Ep(val titleId: String, val season: Int)
data class SeriesEpisodes(val episodes: List<Ep>, val nextReleaseAt: String?)

/**
 * progress.yaml nextEpisode. The most recently watched episode decides: unfinished resumes, finished moves to the next
 * released one in season order (specials don't lead into season 1), the latest one finished is caught_up.
 */
fun nextEpisode(store: ProgressStore, account: String, s: SeriesEpisodes): NextEpisode? {
    if (s.episodes.isEmpty()) return null
    val last = store.latest(account, s.episodes.map { it.titleId })
        ?: return NextEpisode((s.episodes.firstOrNull { it.season > 0 } ?: s.episodes.first()).titleId, 0.0, "first")
    if (!last.finished) return NextEpisode(last.titleId, last.positionSec, "resume")
    val i = s.episodes.indexOfFirst { it.titleId == last.titleId }
    val following = s.episodes.drop(i + 1).firstOrNull { s.episodes[i].season > 0 || it.season == 0 }
    return following?.let { NextEpisode(it.titleId, 0.0, "next") } ?: NextEpisode(last.titleId, 0.0, "caught_up", s.nextReleaseAt)
}
