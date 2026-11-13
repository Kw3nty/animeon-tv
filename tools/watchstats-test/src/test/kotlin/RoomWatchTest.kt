import cc.animeon.tv.data.ApiException
import cc.animeon.tv.player.RoomWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One history POST as the fake site got it. */
data class Hist(val anime: String, val ep: Int, val tr: String, val watched: Long, val pos: Long, val done: Boolean)

class FakeRoomApi : RoomWatch.Api {
    val stats = FakeApi()
    val history = mutableListOf<Hist>()
    val progress = mutableListOf<Pair<String, Int>>()
    var historyFails = false
    override var loggedIn: Boolean
        get() = stats.loggedIn
        set(v) { stats.loggedIn = v }
    override suspend fun watchEvent(body: JSONObject) = stats.watchEvent(body)
    override suspend fun freshPst(animeId: String, episode: Int, translation: String, old: String?) =
        stats.freshPst(animeId, episode, translation, old)
    override suspend fun registerFp() = stats.registerFp()
    override suspend fun ensureInList(animeId: String) = stats.ensureInList(animeId)
    override suspend fun saveHistory(animeId: String, ep: Int, translation: String, watchSec: Long, posSec: Long, completed: Boolean) {
        if (historyFails) throw ApiException(503, "down")
        history += Hist(animeId, ep, translation, watchSec, posSec, completed)
    }
    override suspend fun saveProgress(animeId: String, ep: Int, translation: String) {
        progress += animeId to ep
    }
}

/** A room client: the controller ticks every 200 ms like CoController. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomHarness(val ts: TestScope) {
    val api = FakeRoomApi()
    var pos = 0L // ms
    var dur = 24 * 60_000L
    val scope = CoroutineScope(StandardTestDispatcher(ts.testScheduler))
    val w = RoomWatch(api, scope, positionMs = { pos }, durationMs = { dur }, clock = { ts.testScheduler.currentTime })
    val presence = mutableListOf<String>()
    init {
        api.stats.now = { ts.testScheduler.currentTime }
        w.stats.onPresence = { presence += it }
    }
    /** plays [sec] seconds at playback [rate] (sync catch-up runs at up to x1.08) */
    fun play(sec: Double, rate: Double = 1.0) {
        repeat((sec * 5).toInt()) {
            ts.advanceTimeBy(200)
            pos += (200 * rate).toLong()
            w.tick(true)
            ts.runCurrent()
        }
    }
    fun paused(sec: Double) {
        repeat((sec * 5).toInt()) {
            ts.advanceTimeBy(200)
            w.tick(false)
            ts.runCurrent()
        }
    }
    val events get() = api.stats.events
    /** the first controller tick after a new stream / seek only takes the position (nothing known before it) */
    fun begin() {
        w.tick(true)
        ts.runCurrent()
    }
    fun media(anime: String, ep: Int, tr: String, pst: String, presence: Boolean = false) {
        w.media(anime, ep, tr, pst, 0, presence)
        begin()
    }
    fun seek(toMs: Long) {
        pos = toMs
        w.seeked()
        begin()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RoomWatchTest {
    @Test
    fun roomTokenUsedForMinutes() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 2, "AniLibria_TV", "roomPst")
        h.play(60.0)
        assertEquals(1, h.events.size)
        val e = h.events[0].second
        assertEquals(60, e.getInt("watch_seconds"))
        assertEquals("roomPst", e.getString("pst"))
        assertEquals("animeon", e.getString("source"))
        assertEquals("a1", e.getString("anime_id"))
        assertEquals(2, e.getInt("episode_num"))
        assertEquals("AniLibria_TV", e.getString("translation"))
        assertTrue(h.api.stats.pstCalls.isEmpty(), "the room's token is enough")
    }

    @Test
    fun tokenFetchedWhenRoomGivesNone() = runTest {
        val h = RoomHarness(this)
        h.api.stats.pst = { "ownPst" to 0L }
        h.media("a1", 1, "v", "")
        runCurrent()
        assertEquals(listOf<String?>(null), h.api.stats.pstCalls, "one /api/playback/resolve for the room's episode")
        h.play(60.0)
        assertEquals(1, h.events.size)
        assertEquals("ownPst", h.events[0].second.getString("pst"))
        assertEquals("animeon", h.events[0].second.getString("source"))
    }

    @Test
    fun noOwnStreamGoesAsKodik() = runTest {
        val h = RoomHarness(this)
        h.api.stats.pst = { throw ApiException(404, "stream_not_available") }
        h.media("a1", 1, "v", "")
        h.play(60.0)
        assertEquals(1, h.events.size)
        assertEquals("kodik", h.events[0].second.getString("source"))
        assertFalse(h.events[0].second.has("pst"))
    }

    @Test
    fun syncSeeksAndPausesAreNotWatchTime() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 1, "v", "p")
        h.play(30.0)
        // the room jumps ahead (host seek / catching up): no time is credited for the jump
        h.seek(h.pos + 120_000)
        h.play(10.0)
        // a jump the controller did not announce is not counted either (larger than the elapsed time)
        h.pos += 1_900
        h.play(10.0)
        h.paused(120.0)
        h.begin()
        h.play(9.8)
        assertEquals(0, h.events.count { it.second.getInt("watch_seconds") > 0 }, "59.6 s played (two baseline ticks lost): no minute yet")
        h.play(0.4)
        val m = h.events.filter { it.second.getInt("watch_seconds") > 0 }
        assertEquals(1, m.size)
        assertEquals(60, m[0].second.getInt("watch_seconds"))
    }

    @Test
    fun catchUpRateCounts() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 1, "v", "p")
        h.play(56.0, rate = 1.08) // 60.48 s of media
        assertEquals(1, h.events.count { it.second.getInt("watch_seconds") == 60 })
    }

    @Test
    fun historyEvery30sAndOnExit() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 4, "v", "p")
        h.play(31.0)
        assertEquals(1, h.api.history.size)
        assertEquals(Hist("a1", 4, "v", 30, 30, false), h.api.history[0], "first save after 30 s")
        h.play(9.8)
        h.w.leaving()
        runCurrent()
        assertEquals(2, h.api.history.size)
        assertEquals(10, h.api.history[1].watched, "the rest (0.2 s + 9.8 s) on exit")
        assertEquals(40, h.api.history[1].pos)
        // a second exit right after (onStop + onDestroy) does not send an empty duplicate
        h.w.leaving()
        runCurrent()
        assertEquals(2, h.api.history.size)
    }

    @Test
    fun watchedEpisodeMarkedOnce() = runTest {
        val h = RoomHarness(this)
        h.dur = 600_000
        h.media("a1", 5, "v", "p")
        // join late: the room is at 85 % already, but only 10 % really watched counts (site rule)
        h.seek(510_000)
        h.play(30.0)
        assertFalse(h.api.history.any { it.done }, "5 % watched is not enough at 85 %+")
        h.play(30.0)
        val done = h.api.history.filter { it.done }
        assertEquals(1, done.size, "80 % reached + 10 % watched")
        assertEquals(listOf("a1" to 5), h.api.progress)
        h.play(20.0)
        assertEquals(1, h.api.history.count { it.done }, "only once")
    }

    @Test
    fun episodeChangeFlushesOldEpisode() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 1, "v", "p")
        h.play(20.0)
        assertEquals(0, h.api.history.size)
        // host: NEXT_EP -> new epoch, new stream
        h.pos = 0
        h.media("a1", 2, "v", "p2")
        runCurrent()
        assertEquals(1, h.api.history.size)
        assertEquals(Hist("a1", 1, "v", 20, 0, false), h.api.history[0].copy(pos = 0))
        h.play(60.0)
        val m = h.events.filter { it.second.getInt("watch_seconds") > 0 }
        assertEquals(1, m.size, "the 20 s of episode 1 are not added to episode 2")
        assertEquals(2, m[0].second.getInt("episode_num"))
        assertEquals("p2", m[0].second.getString("pst"))
    }

    @Test
    fun sameEpisodeReloadKeepsCounters() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 1, "v", "p")
        h.play(40.0)
        // a link expired / quality changed: the same episode is resolved again
        h.media("a1", 1, "v", "p")
        h.play(20.0)
        assertEquals(1, h.events.count { it.second.getInt("watch_seconds") == 60 })
    }

    @Test
    fun pauseSendsPositionEvent() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 1, "v", "p")
        h.play(65.0)
        h.w.paused()
        runCurrent()
        val last = h.events.last().second
        assertEquals(0, last.getInt("watch_seconds"))
        assertEquals(65, last.getInt("position_seconds"))
    }

    @Test
    fun presenceStopsCreditUntilAnswered() = runTest {
        val h = RoomHarness(this)
        h.api.stats.answer = { JSONObject().put("ok", true).put("presence_required", true) }
        h.media("a1", 1, "v", "p")
        h.play(60.0)
        assertEquals(listOf("server"), h.presence)
        h.api.stats.answer = { JSONObject().put("ok", true) }
        h.play(120.0)
        assertEquals(1, h.events.count { it.second.getInt("watch_seconds") > 0 }, "nothing while unanswered")
        h.w.resolvePresence(true)
        h.play(0.2)
        assertEquals(2, h.events.count { it.second.getInt("watch_seconds") > 0 }, "the waiting minutes go after the answer")
    }

    @Test
    fun keyPressesReportedAsActivity() = runTest {
        val h = RoomHarness(this)
        h.media("a1", 1, "v", "p")
        h.w.interaction()
        h.play(3.0)
        h.w.interaction()
        h.play(57.0)
        assertEquals(2, h.events[0].second.getInt("ia"))
    }

    @Test
    fun nothingWhenLoggedOutOrClosed() = runTest {
        val h = RoomHarness(this)
        h.api.loggedIn = false
        h.media("a1", 1, "v", "p")
        h.play(70.0)
        h.w.leaving()
        runCurrent()
        assertTrue(h.events.isEmpty())
        assertTrue(h.api.history.isEmpty())
        h.api.loggedIn = true
        h.w.close()
        h.play(70.0)
        h.w.leaving()
        runCurrent()
        assertTrue(h.events.isEmpty())
        assertTrue(h.api.history.isEmpty())
    }

    @Test
    fun historyErrorDoesNotBreakStats() = runTest {
        val h = RoomHarness(this)
        h.api.historyFails = true
        h.media("a1", 1, "v", "p")
        h.play(61.0)
        assertEquals(1, h.events.count { it.second.getInt("watch_seconds") == 60 })
    }
}
