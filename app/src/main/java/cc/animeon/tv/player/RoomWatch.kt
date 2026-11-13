package cc.animeon.tv.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * History ("История", continue watching) and profile statistics (watch time / titles / episodes, XP, quests)
 * for a watch-together room. Until 1.2.9 a room sent neither of them, so an episode watched together was lost
 * for the account.
 *
 * Same two channels as the regular player (see [PlayerController.saveProgress] and [WatchStats]):
 *  - POST /api/user/history every 30 s, when the episode changes, on exit and once when the episode is watched
 *    (+ PUT /api/user/watchlist/progress at that moment);
 *  - POST /api/analytics/watch-event through [WatchStats]: one event per minute of really played video.
 *    The room's /resolve answer may carry its own playback token (pst). Without one WatchStats asks
 *    /api/playback/resolve for the room's episode (the token is bound to the account + device fingerprint, not to
 *    the stream that plays); if the site has no own stream for it, the events go as source "kodik" without a token.
 *
 * Every member reports for their own account, exactly what was played on this device: time spent paused, buffering
 * or jumping to the room's position (sync seeks) is not counted.
 *
 * The main live channel is NOT reported: the site's live player sends neither history nor watch events.
 *
 * Not thread-safe: all calls on one thread (the app uses the main thread).
 */
class RoomWatch(
    private val api: Api,
    private val scope: CoroutineScope,
    /** current playback position / duration of the player, ms */
    private val positionMs: () -> Long,
    private val durationMs: () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    /** the regular player's statistics engine; replaceable for tests */
    statsFactory: ((WatchStats.Api) -> WatchStats)? = null,
) {
    interface Api : WatchStats.Api {
        suspend fun saveHistory(animeId: String, ep: Int, translation: String, watchSec: Long, posSec: Long, completed: Boolean)
        suspend fun saveProgress(animeId: String, ep: Int, translation: String)
    }

    companion object {
        private const val SAVE_EVERY_MS = 30_000L
        /** played media time may run a little faster than the wall clock (catch-up rate up to x1.08) */
        private const val MAX_RATE = 1.25
    }

    val stats: WatchStats = statsFactory?.invoke(api)
        ?: WatchStats(api, scope, position = { positionMs().coerceAtLeast(0) / 1000 }, clock = clock, log = log)

    /** the episode being watched (empty before the first stream of the room) */
    var animeId = ""
        private set
    var episode = 0
        private set
    var translation = ""
        private set

    /** media time played since the last history save, ms */
    private var unsavedMs = 0L
    private var lastSaveAt = 0L
    private var completedSent = false
    private var lastPos = -1L
    private var lastTickAt = -1L
    private var closed = false

    /**
     * A stream of the room starts playing: [animeId] / [ep] / [tr] are the room's episode and voice,
     * [pst] / [pstExp] / [presence] come from the room's /resolve answer (empty / 0 / false when absent).
     */
    fun media(animeId: String, ep: Int, tr: String, pst: String, pstExp: Long, presence: Boolean) {
        if (closed || animeId.isEmpty() || ep <= 0) return
        val changed = animeId != this.animeId || ep != episode || tr != translation
        if (changed) {
            // what was watched of the previous episode goes to the history first
            if (this.animeId.isNotEmpty()) saveHistory(force = true)
            this.animeId = animeId
            episode = ep
            translation = tr
            unsavedMs = 0
            completedSent = false
            lastSaveAt = clock()
        }
        lastPos = -1
        stats.setEpisode(animeId, ep, tr)
        // the own player's stream comes with a token; without one WatchStats gets it for this episode itself
        // (or reports the minutes like the site's Kodik player when the site has no own stream for it)
        stats.setStream(if (pst.isNotEmpty()) "vod" else "classic", pst, pstExp, presence)
        log("room media ep=$ep voice=$tr pst=${pst.isNotEmpty()}")
    }

    /** The player jumped (sync seek, the user's seek, a new stream): the jump is not watching time. */
    fun seeked() {
        lastPos = -1
    }

    /**
     * Every controller tick. [playing] = the video really runs (ready, not buffering, not while a seek settles).
     */
    fun tick(playing: Boolean) {
        if (closed) return
        val now = clock()
        val wall = if (lastTickAt >= 0) now - lastTickAt else 0
        lastTickAt = now
        if (!playing || animeId.isEmpty()) {
            lastPos = -1
            stats.tick(0, false)
            return
        }
        val pos = positionMs()
        var played = 0L
        if (lastPos >= 0) {
            val d = pos - lastPos
            // a forward jump larger than the elapsed time is a seek, not playback
            if (d > 0 && d <= (wall * MAX_RATE).toLong() + 100 && d <= 2_500) played = d
        }
        lastPos = pos
        unsavedMs += played
        stats.tick(played, true)
        val dur = durationMs()
        if (!completedSent && stats.completionReached(pos, dur)) saveHistory(force = true, completed = true)
        else if (now - lastSaveAt > SAVE_EVERY_MS) saveHistory()
    }

    /** The room paused (or the player stopped): a position-only watch event, like the site on "pause". */
    fun paused() {
        if (closed) return
        lastPos = -1
        stats.paused()
    }

    /** The room screen goes away / to the background: the last history entry + a final position event. */
    fun leaving() {
        if (closed) return
        saveHistory(force = true)
        stats.exit()
        lastPos = -1
    }

    fun interaction() = stats.interaction()

    fun resolvePresence(watching: Boolean) = stats.resolvePresence(watching)

    /** No more reports (requests already started still complete). */
    fun close() {
        closed = true
        stats.close()
    }

    /**
     * POST /api/user/history (+ PUT /api/user/watchlist/progress when the episode is watched). [force] also sends
     * when less than 5 s of the episode were reached (exit, episode change).
     */
    fun saveHistory(force: Boolean = false, completed: Boolean = false) {
        if (animeId.isEmpty() || episode <= 0 || !api.loggedIn) return
        val pos = positionMs().coerceAtLeast(0) / 1000
        if (!force && pos < 5) return
        val watched = unsavedMs / 1000
        if (force && !completed && watched <= 0 && lastSaveAt > 0 && clock() - lastSaveAt < 2_000) return
        lastSaveAt = clock()
        unsavedMs -= watched * 1000
        val markDone = completed && !completedSent
        if (markDone) completedSent = true
        val id = animeId
        val ep = episode
        val tr = translation
        scope.launch {
            try {
                api.saveHistory(id, ep, tr, watched, pos, markDone)
                if (markDone) api.saveProgress(id, ep, tr)
                log("room saved ep=$ep pos=$pos watched=$watched done=$markDone")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("room save failed: $e")
            }
        }
    }
}
