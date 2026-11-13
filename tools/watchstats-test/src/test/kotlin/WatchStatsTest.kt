import cc.animeon.tv.data.ApiException
import cc.animeon.tv.player.WatchStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeApi : WatchStats.Api {
    override var loggedIn = true
    val events = mutableListOf<Pair<Long, JSONObject>>()
    var now: () -> Long = { 0 }
    var latency = 0L
    var answer: (JSONObject) -> JSONObject = { JSONObject().put("ok", true) }
    val pstCalls = mutableListOf<String?>()
    var pst: () -> Pair<String, Long>? = { "pst2" to 0L }
    var fp = 0
    var list = 0
    override suspend fun watchEvent(body: JSONObject): JSONObject {
        events += now() to JSONObject(body.toString())
        if (latency > 0) delay(latency)
        return answer(body)
    }
    override suspend fun freshPst(animeId: String, episode: Int, translation: String, old: String?): Pair<String, Long>? {
        pstCalls += old
        return pst()
    }
    override suspend fun registerFp() { fp++ }
    override suspend fun ensureInList(animeId: String) { list++ }
}

/** A fixed "random" so limits are deterministic: nextDouble() = [d], nextLong(until) = 0. */
class FixedRandom(private val d: Double) : Random() {
    override fun nextBits(bitCount: Int): Int = 0
    override fun nextDouble(): Double = d
    override fun nextLong(until: Long): Long = 0
}

@OptIn(ExperimentalCoroutinesApi::class)
class Harness(val ts: TestScope, rnd: Random = FixedRandom(0.5)) {
    val api = FakeApi()
    var pos = 0L // ms
    val presence = mutableListOf<String>()
    val logs = mutableListOf<String>()
    val scope = CoroutineScope(StandardTestDispatcher(ts.testScheduler))
    val stats = WatchStats(api, scope, position = { pos / 1000 }, clock = { ts.testScheduler.currentTime }, rnd = rnd, log = { logs += it })
    init {
        api.now = { ts.testScheduler.currentTime }
        stats.onPresence = { presence += it }
    }
    /** plays [sec] seconds at normal speed with 500 ms ticks */
    fun play(sec: Double) {
        val ticks = (sec * 2).toInt()
        repeat(ticks) {
            ts.advanceTimeBy(500)
            pos += 500
            stats.tick(500, true)
            ts.runCurrent()
        }
    }
    fun idle(sec: Double) {
        repeat((sec * 2).toInt()) {
            ts.advanceTimeBy(500)
            stats.tick(0, false)
            ts.runCurrent()
        }
    }
    fun ev(i: Int) = api.events[i].second
}

@OptIn(ExperimentalCoroutinesApi::class)
class WatchStatsTest {
    @Test
    fun vodMinutes() = runTest {
        val h = Harness(this)
        h.stats.setEpisode("a1", 3, "AniLibria")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(59.5)
        assertEquals(0, h.api.events.size, "nothing before a full minute")
        h.play(0.5)
        assertEquals(1, h.api.events.size)
        val e = h.ev(0)
        assertEquals(60, e.getInt("watch_seconds"))
        assertEquals(60, e.getInt("position_seconds"))
        assertEquals("pstA", e.getString("pst"))
        assertEquals("animeon", e.getString("source"))
        assertEquals("a1", e.getString("anime_id"))
        assertEquals(3, e.getInt("episode_num"))
        assertEquals("AniLibria", e.getString("translation"))
        assertEquals(0, e.getInt("ia"))
        assertEquals(1, h.api.list, "title put into a list after the first minute")
        h.play(60.0)
        assertEquals(2, h.api.events.size)
        assertEquals(60, h.ev(1).getInt("watch_seconds"))
        assertEquals(120, h.ev(1).getInt("position_seconds"))
        assertEquals(1, h.api.list, "list check only once")
        assertTrue(h.stats.creditedAny)
    }

    @Test
    fun failedMinuteIsSentAgain() = runTest {
        val h = Harness(this)
        var fail = 1
        h.api.answer = { if (fail-- > 0) throw ApiException(500, "boom") else JSONObject() }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(60.0)
        assertEquals(1, h.api.events.size)
        h.play(4.5)
        assertEquals(1, h.api.events.size, "back-off 5 s")
        h.play(1.0)
        assertEquals(2, h.api.events.size)
        assertEquals(65, h.ev(1).getInt("watch_seconds"), "the failed minute is not lost")
        h.play(59.0)
        assertEquals(2, h.api.events.size)
        h.play(1.0)
        assertEquals(3, h.api.events.size)
        assertEquals(60, h.ev(2).getInt("watch_seconds"))
    }

    @Test
    fun retryAfterAndCap300() = runTest {
        val h = Harness(this)
        var fail = 1
        h.api.answer = { if (fail-- > 0) throw ApiException(429, "slow down", "", retryAfter = 400) else JSONObject() }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 0, false)
        h.play(60.0)
        h.play(399.0)
        assertEquals(1, h.api.events.size, "Retry-After respected")
        h.play(1.5)
        assertEquals(3, h.api.events.size)
        assertEquals(300, h.ev(1).getInt("watch_seconds"), "at most 300 s per event")
        assertEquals(160, h.ev(2).getInt("watch_seconds"), "the rest right after")
    }

    @Test
    fun rejectedPstIsReplaced() = runTest {
        val h = Harness(this)
        var fail = 1
        h.api.answer = { if (fail-- > 0) throw ApiException(403, "bad pst") else JSONObject() }
        h.api.pst = { "pstB" to 3600L }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(60.0)
        assertEquals(1, h.api.fp, "fingerprint registered again on 403")
        assertEquals(listOf<String?>(null), h.api.pstCalls, "fresh resolve, the rejected token is not prolonged")
        h.play(0.5)
        assertEquals(2, h.api.events.size, "retried at once with the new token")
        assertEquals("pstB", h.ev(1).getString("pst"))
    }

    @Test
    fun expiringPstRenewedFirst() = runTest {
        val h = Harness(this)
        h.api.pst = { "pstB" to 3600L }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 80, false) // expires 80 s after start
        h.play(60.0)
        assertEquals(0, h.api.events.size, "renew first")
        assertEquals(listOf<String?>("pstA"), h.api.pstCalls, "prolongs the current token")
        h.play(0.5)
        assertEquals(1, h.api.events.size)
        assertEquals("pstB", h.ev(0).getString("pst"))
    }

    @Test
    fun kodikWithoutToken() = runTest {
        val h = Harness(this)
        h.api.pst = { null }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("classic", "", 0, false)
        runCurrent()
        assertEquals("kodik", h.stats.source)
        h.play(60.0)
        assertEquals(1, h.api.events.size)
        assertEquals("kodik", h.ev(0).getString("source"))
        assertFalse(h.ev(0).has("pst"))
    }

    @Test
    fun kodikTokenRefusedByResolve() = runTest {
        val h = Harness(this)
        h.api.pst = { throw ApiException(404, "not self hosted") }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("classic", "", 0, false)
        h.play(60.0)
        assertEquals(1, h.api.events.size)
        assertEquals("kodik", h.ev(0).getString("source"))
    }

    @Test
    fun classicWithToken() = runTest {
        val h = Harness(this)
        h.api.pst = { "pstK" to 3600L }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("classic", "", 0, false)
        h.play(60.0)
        assertEquals("animeon", h.ev(0).getString("source"))
        assertEquals("pstK", h.ev(0).getString("pst"))
    }

    @Test
    fun vodWithoutTokenSendsNothing() = runTest {
        val h = Harness(this)
        h.api.pst = { null }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "", 0, false)
        h.play(300.0)
        assertEquals(0, h.api.events.size)
        assertTrue(h.api.pstCalls.size in 1..12, "token asked with back-off: ${h.api.pstCalls.size}")
        h.api.pst = { "late" to 0L }
        h.play(61.0)
        assertEquals(2, h.api.events.size, "the 6 minutes go out as 300 s + the rest once a token arrives")
        assertEquals(300, h.ev(0).getInt("watch_seconds"))
        assertEquals("late", h.ev(0).getString("pst"))
        assertTrue(h.ev(1).getInt("watch_seconds") >= 60)
    }

    @Test
    fun pauseEvents() = runTest {
        val h = Harness(this)
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(30.0)
        h.stats.paused(); runCurrent()
        assertEquals(1, h.api.events.size)
        assertEquals(0, h.ev(0).getInt("watch_seconds"))
        assertEquals(30, h.ev(0).getInt("position_seconds"))
        h.play(5.0)
        h.stats.paused(); runCurrent()
        assertEquals(1, h.api.events.size, "second pause within 10 s waits")
        h.idle(5.0)
        assertEquals(2, h.api.events.size)
        assertEquals(35, h.ev(1).getInt("position_seconds"))
        // a minute that completes < 10 s after a pause event is credited without a request (site behaviour)
        h.play(20.0) // played 55 s
        assertEquals(2, h.api.events.size)
        h.stats.paused(); runCurrent()
        assertEquals(3, h.api.events.size)
        h.play(5.0) // played 60 s, 5 s after the pause event
        assertEquals(3, h.api.events.size, "minute 1 credited locally")
        h.play(59.5)
        assertEquals(3, h.api.events.size)
        h.play(0.5)
        assertEquals(4, h.api.events.size)
        assertEquals(60, h.ev(3).getInt("watch_seconds"))
    }

    @Test
    fun exitFlush() = runTest {
        val h = Harness(this)
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(20.0)
        h.stats.exit(); runCurrent()
        assertEquals(1, h.api.events.size)
        // the pause that follows leaving: nothing new -> no second event
        h.stats.paused(); runCurrent()
        h.idle(15.0)
        assertEquals(1, h.api.events.size)
        // a pending pause event is sent at once on exit
        h.play(3.0)
        h.stats.paused(); runCurrent()
        h.stats.exit(); runCurrent()
        assertEquals(2, h.api.events.size)
        h.stats.close()
        h.play(120.0)
        assertEquals(2, h.api.events.size, "closed")
    }

    @Test
    fun interactionsCounted() = runTest {
        val h = Harness(this)
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(10.0)
        h.stats.interaction(); h.stats.interaction() // second within 2 s is not counted
        h.play(3.0)
        h.stats.interaction()
        h.play(47.0)
        assertEquals(2, h.ev(0).getInt("ia"))
        h.play(60.0)
        assertEquals(0, h.ev(1).getInt("ia"))
    }

    @Test
    fun presenceFromSite() = runTest {
        val h = Harness(this)
        h.api.answer = { JSONObject().put("presence_required", true).put("total_xp", 1234) }
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(60.0)
        assertEquals(listOf("server"), h.presence)
        assertTrue(h.stats.presenceRequired)
        h.play(120.0)
        assertEquals(1, h.api.events.size, "nothing credited until answered")
        h.api.answer = { JSONObject() }
        h.stats.resolvePresence(true)
        h.play(0.5)
        assertEquals(2, h.api.events.size)
    }

    @Test
    fun presenceFromResolve() = runTest {
        val h = Harness(this)
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, true)
        assertEquals(listOf("server"), h.presence)
    }

    @Test
    fun autoNextChain() = runTest {
        val h = Harness(this, FixedRandom(0.0)) // chain limit 10
        var allowed = 0
        while (h.stats.allowAutoAdvance()) {
            allowed++
            h.idle(20.0)
            assertTrue(allowed < 20)
        }
        assertEquals(9, allowed)
        assertEquals(listOf("client_chain"), h.presence)
        h.stats.resolvePresence(true)
        assertTrue(h.stats.allowAutoAdvance())
        // a key press resets the chain
        val h2 = Harness(this, FixedRandom(0.0))
        repeat(30) { assertTrue(h2.stats.allowAutoAdvance()); h2.stats.interaction(); h2.idle(20.0) }
    }

    @Test
    fun idleLimit() = runTest {
        val h = Harness(this, FixedRandom(0.0)) // 4 h
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 0, false)
        h.play(3.9 * 3600)
        assertTrue(h.presence.isEmpty())
        h.stats.interaction()
        h.play(3.9 * 3600)
        assertTrue(h.presence.isEmpty(), "key press restarts the idle time")
        h.play(0.2 * 3600)
        assertEquals(listOf("client_idle"), h.presence)
    }

    @Test
    fun staleAnswerIgnoredAfterEpisodeChange() = runTest {
        val h = Harness(this)
        h.api.latency = 5_000
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(60.0)
        assertEquals(1, h.api.events.size)
        h.stats.setEpisode("a1", 2, "v")
        h.stats.setStream("vod", "pstE2", 3600, false)
        h.play(59.5)
        assertEquals(1, h.api.events.size)
        h.play(0.5)
        assertEquals(2, h.api.events.size)
        assertEquals(2, h.ev(1).getInt("episode_num"))
        assertEquals(60, h.ev(1).getInt("watch_seconds"))
        assertEquals("pstE2", h.ev(1).getString("pst"))
    }

    @Test
    fun voiceSwitchInsideStreamKeepsToken() = runTest {
        val h = Harness(this)
        h.stats.setEpisode("a1", 1, "v1")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(50.0)
        h.stats.setEpisode("a1", 1, "v2") // audio track switch, no new resolve
        h.play(59.5)
        assertEquals(0, h.api.events.size, "counters restart on a voice change (site behaviour)")
        h.play(0.5)
        assertEquals("v2", h.ev(0).getString("translation"))
        assertEquals("pstA", h.ev(0).getString("pst"))
    }

    @Test
    fun completion() = runTest {
        val h = Harness(this)
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 0, false)
        val dur = 1_440_000L // 24 min
        assertFalse(h.stats.completionReached(1_200_000, dur), "80 % but nothing watched (resumed)")
        assertTrue(h.stats.completionReached(1_370_000, dur), "95 %")
        h.play(150.0) // > 10 %
        assertTrue(h.stats.completionReached(1_160_000, dur))
        assertFalse(h.stats.completionReached(1_100_000, dur))
        assertFalse(h.stats.completionReached(10, 0))
    }

    @Test
    fun guestSendsNothing() = runTest {
        val h = Harness(this)
        h.api.loggedIn = false
        h.stats.setEpisode("a1", 1, "v")
        h.stats.setStream("vod", "pstA", 3600, false)
        h.play(120.0)
        h.stats.paused(); h.stats.exit(); runCurrent()
        assertEquals(0, h.api.events.size)
        assertNull(h.api.events.firstOrNull())
    }
}
