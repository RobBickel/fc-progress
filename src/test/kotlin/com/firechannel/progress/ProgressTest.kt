package com.firechannel.progress

import org.testcontainers.containers.PostgreSQLContainer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TestClock(var now: Instant = Instant.parse("2026-12-18T12:00:00Z")) : Clock() {
    override fun instant() = now
    override fun getZone() = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId?) = this
    fun advance(s: Long) { now = now.plusSeconds(s) }
}

/** Decision 005: the token names a random account and can't be forged or altered. */
class TokenTest {
    private val tokens = Tokens("test-secret-0123456789abcdef0123")
    @Test fun `a token issued for a new account verifies to that account`() {
        val (acct, token) = tokens.issue()
        assertEquals(acct, tokens.verify(token))
        assertNotEquals(acct, tokens.issue().first, "every registration is a new account")
    }
    @Test fun `altered or foreign tokens don't verify`() {
        val (_, token) = tokens.issue()
        assertNull(tokens.verify(token.dropLast(2) + "xx"))
        assertNull(tokens.verify(token.replaceAfter(".", "someone-else.") + token.substringAfterLast('.')))
        assertNull(Tokens("another-secret-0123456789abcdef01").verify(token))
        assertNull(tokens.verify("garbage"))
    }
}

/** The same behaviour from both stores (architecture §4: keyed by account, deletable). */
abstract class StoreContract {
    val clock = TestClock()
    abstract fun store(): ProgressStore

    @Test fun `last write wins, and 95 percent counts as finished`() {
        val s = store()
        s.put("a", "t", 100.0, 1000.0); clock.advance(30); s.put("a", "t", 130.5, 1000.0)
        val p = s.get("a", "t")!!
        assertEquals(130.5, p.positionSec); assertFalse(p.finished); assertEquals(clock.now.toString(), p.updatedAt)
        s.put("a", "t", 950.0, 1000.0)
        assertTrue(s.get("a", "t")!!.finished)
        assertNull(s.get("b", "t"), "another account sees nothing")
    }

    @Test fun `the most recently watched of a set of titles`() {
        val s = store()
        s.put("a", "e1", 10.0, 100.0); clock.advance(10); s.put("a", "e3", 10.0, 100.0); clock.advance(10); s.put("a", "e2", 10.0, 100.0)
        assertEquals("e2", s.latest("a", listOf("e1", "e2", "e3"))!!.titleId)
        assertEquals("e3", s.latest("a", listOf("e1", "e3"))!!.titleId)
        assertNull(s.latest("a", listOf("x")))
    }

    @Test fun `clearing removes only that account's history`() {
        val s = store()
        s.put("a", "t", 10.0, 100.0); s.put("b", "t", 20.0, 100.0)
        s.clear("a")
        assertNull(s.get("a", "t")); assertEquals(20.0, s.get("b", "t")!!.positionSec)
    }
}

class MemoryStoreTest : StoreContract() { override fun store() = MemoryStore(clock) }
class PostgresStoreTest : StoreContract() {
    companion object { val pg = PostgreSQLContainer("postgres:17-alpine").also { it.start() } }
    private val opened = mutableListOf<PostgresStore>()
    @AfterTest fun close() { opened.forEach { it.close() }; opened.clear() }
    override fun store(): ProgressStore {
        val db = "p${System.nanoTime()}"
        java.sql.DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password).use { it.createStatement().execute("CREATE DATABASE $db") }
        return PostgresStore.connect(pg.jdbcUrl.replaceAfterLast("/", db), pg.username, pg.password, clock, poolSize = 2).also { opened += it }
    }
}

/** progress.yaml nextEpisode: first, resume, next, caught_up. Episode order comes from the catalog. */
class NextEpisodeTest {
    private val clock = TestClock()
    private val store = MemoryStore(clock)
    private val order = SeriesEpisodes(listOf(
        Ep("sp1", 0), Ep("e1", 1), Ep("e2", 1), Ep("e3", 2)), nextReleaseAt = "2027-01-08T17:00:00Z")

    @Test fun `nothing watched - the first episode of the first numbered season`() =
        assertEquals(NextEpisode("e1", 0.0, "first"), nextEpisode(store, "a", order))
    @Test fun `an unfinished episode resumes where it stopped`() {
        store.put("a", "e2", 312.5, 1000.0)
        assertEquals(NextEpisode("e2", 312.5, "resume"), nextEpisode(store, "a", order))
    }
    @Test fun `a finished episode leads to the next, across seasons`() {
        store.put("a", "e2", 990.0, 1000.0)
        assertEquals(NextEpisode("e3", 0.0, "next"), nextEpisode(store, "a", order))
    }
    @Test fun `the most recently watched decides, not the highest number`() {
        store.put("a", "e3", 990.0, 1000.0); clock.advance(60); store.put("a", "e1", 40.0, 1000.0)
        assertEquals(NextEpisode("e1", 40.0, "resume"), nextEpisode(store, "a", order))
    }
    @Test fun `after the latest released episode - caught up, with the next release if announced`() {
        store.put("a", "e3", 999.0, 1000.0)
        assertEquals(NextEpisode("e3", 0.0, "caught_up", "2027-01-08T17:00:00Z"), nextEpisode(store, "a", order))
    }
    @Test fun `a series of only specials starts with them`() =
        assertEquals("sp1", nextEpisode(store, "a", SeriesEpisodes(listOf(Ep("sp1", 0)), null))!!.titleId)
}
