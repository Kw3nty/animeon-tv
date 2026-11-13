package cc.animeon.tv.player

import cc.animeon.tv.data.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Watch statistics for the site profile ("Время просмотра", "Аниме", "Серии"), XP, levels and quests.
 *
 * The site does NOT build them from /api/user/history (that only fills "История"): they come from
 * POST /api/analytics/watch-event. The TV app never sent it, so the profile stayed at 0 although the history updated.
 * This class repeats the site player (chunk AnimePlayer, 1-second ticker + pause handler) one to one:
 *
 *  - only media time that was really played counts; when 60 s or more are not credited yet, one event carries
 *    watch_seconds = min(300, uncredited) and position_seconds; a minute that fails is NOT lost, it is re-sent later;
 *  - a pause sends a position-only event (watch_seconds 0) at most once per 10 s; a minute that falls within 10 s
 *    after such a pause event is credited locally without a request (exactly like the site);
 *  - own player (source "animeon") needs the playback session token "pst" from /api/playback/resolve; without it
 *    nothing is sent; a pst that expires in < 30 s is renewed first; 400/403 drops it and gets a fresh one
 *    (at most 6 resolves a minute), exponential back-off 5 s .. 60 s;
 *    Kodik streams the site cannot give a pst for go as source "kodik" without pst (like the site's Kodik player);
 *  - 429 waits Retry-After (60 s when absent, 15 min at most), other errors back off 5 s .. 60 s;
 *  - "ia" = number of remote key presses since the previous event (at most one per 2 s), the site's presence signal;
 *  - "Вы ещё смотрите?": requested by the site (presence_required in resolve / watch-event answers), after 4-6 h of
 *    playback without a key press, or after 10-15 automatic next episodes in a row.
 *
 * Not thread-safe: every call and the [scope] must run on one thread (the app uses the main thread).
 */
class WatchStats(
    private val api: Api,
    private val scope: CoroutineScope,
    /** current playback position, seconds */
    private val position: () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val rnd: Random = Random.Default,
    private val log: (String) -> Unit = {},
) {
    interface Api {
        val loggedIn: Boolean
        suspend fun watchEvent(body: JSONObject): JSONObject
        /**
         * A fresh playback session token for the episode: pst to its expiry (unix seconds, 0 = unknown), or null.
         * [old] is the token to prolong (null after the site rejected it).
         */
        suspend fun freshPst(animeId: String, episode: Int, translation: String, old: String?): Pair<String, Long>?
        suspend fun registerFp()
        /** After the first credited minute: a title that is in none of the lists goes to "Смотрю" (as on the site). */
        suspend fun ensureInList(animeId: String)
    }

    companion object {
        const val SRC_ANIMEON = "animeon"
        const val SRC_KODIK = "kodik"
        private const val MIN_CREDIT_MS = 60_000L
        private const val MAX_EVENT_SEC = 300L
        private const val PAUSE_GAP_MS = 10_000L
        private const val PST_MIN_LEFT_MS = 30_000L
    }

    /** "Вы ещё смотрите?" is needed: [reason] = server / client_idle / client_chain. Playback must pause. */
    var onPresence: (reason: String) -> Unit = {}

    // ---- the episode being watched ----
    private var animeId = ""
    private var episode = 0
    private var translation = ""
    /** bumps on every episode / voice change: answers that arrive later for the old one are ignored */
    private var generation = 0
    private var classic = false
    var source = SRC_ANIMEON
        private set
    private var pst: String? = null
    /** pst lifetime left when it arrived and the local time of that moment (the TV clock may be off) */
    private var pstLeftMs: Long? = null
    private var pstAt = 0L
    private var classicPstFails = 0

    /** media time really played in this episode + voice, ms */
    var playedMs = 0L
        private set
    private var creditedMs = 0L
    private var inFlight = false
    private var notBefore = 0L
    private var block: String? = null
    private var errPst = 0
    private var errOther = 0
    private var lifeTries = 0
    private var renewing = false
    private var resolveWindowAt = 0L
    private var resolveCount = 0
    private var lastPauseEventAt = 0L
    private var lastPausePos = -1L
    private var pauseJob: Job? = null
    private var fpRegistered = false
    private var listChecked = false
    private var closed = false
    /** at least one minute went to the site in this player session (the profile XP / level should be reloaded) */
    var creditedAny = false
        private set

    // ---- presence ("Вы ещё смотрите?") ----
    var presenceRequired = false
        private set
    var presenceReason = ""
        private set
    private var interactions = 0
    private var lastCountedAt = -1L
    private var idleMs = 0L
    private var idleLimitMs = newIdleLimit()
    private var chain = 0
    private var chainLimit = newChainLimit()
    private var lastAdvanceAt = -1L
    private var lastTickAt = -1L

    private fun newIdleLimit(): Long = 14_400_000L + (7_200_000.0 * rnd.nextDouble()).roundToLong()
    private fun newChainLimit(): Int = min(15, 10 + floor(6 * rnd.nextDouble()).toInt())

    // ------------------------------------------------------------------ episode / stream

    /** The episode / voice being played. A change starts the counters from zero (the site does the same). */
    fun setEpisode(animeId: String, episode: Int, translation: String) {
        if (animeId == this.animeId && episode == this.episode && translation == this.translation) return
        val sameStream = animeId == this.animeId && episode == this.episode
        this.animeId = animeId
        this.episode = episode
        this.translation = translation
        generation++
        playedMs = 0
        creditedMs = 0
        inFlight = false
        renewing = false
        lifeTries = 0
        errPst = 0
        if (block != "other") {
            notBefore = 0
            block = null
            errOther = 0
        }
        pauseJob?.cancel()
        pauseJob = null
        lastPausePos = -1
        // a voice switched inside a multi-audio stream keeps its stream and token (the site keeps them as well)
        if (!sameStream) {
            pst = null
            pstLeftMs = null
            classic = false
            classicPstFails = 0
            source = SRC_ANIMEON
        }
    }

    /**
     * A stream was resolved for the current episode. [kind] is the app's Stream.source: "vod" (own AnimeOn player)
     * or "classic" (Kodik links). [pst] / [expSec] come from /api/playback/resolve.
     */
    fun setStream(kind: String, pst: String, expSec: Long, presence: Boolean) {
        classic = kind != "vod"
        classicPstFails = 0
        lifeTries = 0
        if (pst.isNotEmpty()) {
            source = SRC_ANIMEON
            setPst(pst, expSec)
        } else {
            this.pst = null
            pstLeftMs = null
            // a Kodik stream: like the site's "AnimeOn Classic" ask for a token; until then (or without it) - "kodik"
            source = if (classic) SRC_KODIK else SRC_ANIMEON
            if (classic && api.loggedIn) renewPst(old = null, afterFailure = false)
        }
        if (presence) requirePresence("server")
    }

    private fun setPst(p: String, expSec: Long) {
        pst = p
        pstAt = clock()
        // same sanity window as the site: an expiry more than ~2 h ahead or a week behind is ignored
        val left = if (expSec > 0) expSec * 1000 - pstAt else null
        pstLeftMs = left?.takeIf { it <= 7_500_000L && it >= -604_800_000L }
        if (classic) source = SRC_ANIMEON
    }

    private fun pstRemainingMs(): Long? = pstLeftMs?.let { it - (clock() - pstAt) }

    private fun allowResolve(): Boolean {
        val now = clock()
        if (now - resolveWindowAt > 60_000) {
            resolveWindowAt = now
            resolveCount = 0
        }
        if (resolveCount >= 6) return false
        resolveCount++
        return true
    }

    private fun renewPst(old: String?, afterFailure: Boolean) {
        if (renewing || !allowResolve()) return
        renewing = true
        val gen = generation
        scope.launch {
            try {
                val r = api.freshPst(animeId, episode, translation, old)
                if (gen != generation) return@launch
                if (r != null && r.first.isNotEmpty()) {
                    setPst(r.first, r.second)
                    log("pst ok src=$source")
                    if (afterFailure) {
                        errPst = 0
                        if (block == "pst") {
                            notBefore = 0
                            block = null
                        }
                    }
                } else if (classic) {
                    // the site has no token for this Kodik stream: it is reported like the site's Kodik player
                    pst = null
                    pstLeftMs = null
                    source = SRC_KODIK
                    if (block == "pst") {
                        notBefore = 0
                        block = null
                    }
                    log("no pst for the Kodik stream: source kodik")
                } else if (afterFailure) errPst++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("pst renew failed: $e")
                if (gen != generation) return@launch
                val code = (e as? ApiException)?.code ?: 0
                if (classic && pst == null && code in 400..499) {
                    // /api/playback/resolve refuses this Kodik-only episode: report it like the site's Kodik player
                    source = SRC_KODIK
                    if (block == "pst") {
                        notBefore = 0
                        block = null
                    }
                } else if (afterFailure) errPst++
            } finally {
                if (gen == generation) renewing = false
            }
        }
    }

    // ------------------------------------------------------------------ playback

    /**
     * Every player tick (the app ticks every 500 ms). [playedMs] = media time played since the previous tick
     * (0 while paused / buffering / seeking), [playing] = the video is running.
     */
    fun tick(playedMs: Long, playing: Boolean) {
        if (closed) return
        val now = clock()
        val wall = if (lastTickAt >= 0) (now - lastTickAt).coerceIn(0, 2_500) else 0
        lastTickAt = now
        if (playing && !presenceRequired) {
            idleMs += wall
            if (idleMs >= idleLimitMs) requirePresence("client_idle")
        }
        if (playedMs > 0) this.playedMs += playedMs
        if (playing) maybeCredit()
    }

    /** The site marks an episode watched at 80 % of its length with 10 % really played, or at 95 %. */
    fun completionReached(posMs: Long, durMs: Long): Boolean {
        if (durMs <= 0) return false
        val at = posMs.toDouble() / durMs
        return (at >= 0.8 && playedMs.toDouble() / durMs >= 0.1) || at >= 0.95
    }

    private fun maybeCredit() {
        val pending = playedMs - creditedMs
        if (pending < MIN_CREDIT_MS || inFlight || presenceRequired || clock() < notBefore || animeId.isEmpty() || !api.loggedIn) return
        if (source == SRC_ANIMEON && pst == null) {
            // no token yet: get one (the resolve limit and the back-off keep this to a few requests a minute)
            if (!renewing) {
                notBefore = clock() + min(60_000L, 5_000L shl errPst.coerceAtMost(4))
                block = "pst"
                renewPst(old = null, afterFailure = true)
            }
            return
        }
        val left = if (source == SRC_ANIMEON) pstRemainingMs() else null
        val expiring = left != null && left < PST_MIN_LEFT_MS
        if (!expiring) lifeTries = 0
        if (expiring && lifeTries < 3) {
            lifeTries++
            renewPst(old = pst, afterFailure = false)
            return
        }
        val sec = min(MAX_EVENT_SEC, pending / 1000)
        if (clock() - lastPauseEventAt <= PAUSE_GAP_MS) {
            // the site skips the request when its pause event went out less than 10 s ago
            creditedMs += sec * 1000
            return
        }
        inFlight = true
        val ia = takeInteractions()
        val usedPst = if (source == SRC_ANIMEON) pst else null
        val pos = position()
        val body = body(sec, pos, usedPst, ia)
        val gen = generation
        scope.launch {
            try {
                val r = api.watchEvent(body)
                if (gen != generation) return@launch
                inFlight = false
                errPst = 0
                errOther = 0
                block = null
                classicPstFails = 0
                creditedMs += sec * 1000
                creditedAny = true
                log("watch-event ok ws=$sec pos=$pos src=$source ia=$ia xp=${r.optLong("total_xp", -1)}")
                if (r.optBoolean("presence_required", false)) requirePresence("server")
                if (!listChecked) {
                    listChecked = true
                    try {
                        api.ensureInList(animeId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("list check failed: $e")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != generation) return@launch
                interactions += ia
                inFlight = false
                failed(e, usedPst)
            }
        }
    }

    private fun failed(e: Exception, usedPst: String?) {
        val code = (e as? ApiException)?.code ?: 0
        val now = clock()
        log("watch-event failed: $code ${e.message}")
        if (code != 400 && code != 403) {
            val wait = if (code == 429) {
                val ra = retryAfterSec(e as ApiException)
                if (ra > 0) min(900_000L, ra * 1000) else 60_000L
            } else {
                errOther = min(errOther + 1, 8)
                min(60_000L, 5_000L shl (errOther - 1).coerceAtMost(4)) + rnd.nextLong(2_000)
            }
            notBefore = now + wait
            block = "other"
            return
        }
        notBefore = now + min(60_000L, 5_000L shl errPst.coerceAtMost(4)) + rnd.nextLong(2_000)
        block = "pst"
        if (code == 403 && !fpRegistered) {
            // the token is bound to the device fingerprint (X-Watch-FP): register it again, as the site does on 403
            fpRegistered = true
            scope.launch {
                try {
                    api.registerFp()
                } catch (e: CancellationException) {
                    throw e
                } catch (ignored: Exception) {
                }
            }
        }
        if (usedPst == null) return
        pst = null
        pstLeftMs = null
        if (classic && ++classicPstFails >= 3) {
            // the site keeps rejecting the token for this Kodik stream: report it as the Kodik player does
            source = SRC_KODIK
            notBefore = 0
            block = null
            log("pst rejected 3 times: source kodik")
            return
        }
        renewPst(old = null, afterFailure = true)
    }

    private fun retryAfterSec(e: ApiException): Long {
        if (e.retryAfter > 0) return e.retryAfter
        return try {
            JSONObject(e.body).optLong("retry_after", 0)
        } catch (ignored: Exception) {
            0
        }
    }

    private fun body(sec: Long, pos: Long, usedPst: String?, ia: Int): JSONObject {
        val o = JSONObject()
            .put("anime_id", animeId)
            .put("episode_num", episode)
            .put("translation", translation)
            .put("watch_seconds", sec)
            .put("position_seconds", pos.coerceAtLeast(0))
        if (usedPst != null) o.put("pst", usedPst)
        return o.put("source", source).put("ia", ia)
    }

    // ------------------------------------------------------------------ pause / exit

    /** The user paused: position-only event, at most once per 10 s (later calls wait for the window). */
    fun paused() {
        if (closed) return
        pauseJob?.cancel()
        pauseJob = null
        val since = clock() - lastPauseEventAt
        if (since >= PAUSE_GAP_MS) {
            sendPause()
            return
        }
        // nothing new since the last event (e.g. the pause that follows leaving the player)
        if (position() == lastPausePos) return
        val gen = generation
        pauseJob = scope.launch {
            delay(PAUSE_GAP_MS - since)
            pauseJob = null
            if (gen == generation) sendPause()
        }
    }

    /** Leaving the player: a waiting pause event goes now; otherwise one is sent unless there was one < 10 s ago. */
    fun exit() {
        if (closed) return
        val waiting = pauseJob
        if (waiting != null) {
            waiting.cancel()
            pauseJob = null
            sendPause()
        } else if (clock() - lastPauseEventAt >= PAUSE_GAP_MS) sendPause()
    }

    /** The player is gone: no more events (requests already started still complete). */
    fun close() {
        closed = true
        pauseJob?.cancel()
        pauseJob = null
    }

    private fun sendPause() {
        if (animeId.isEmpty() || !api.loggedIn) return
        val pos = position()
        lastPausePos = pos
        lastPauseEventAt = clock()
        if (source == SRC_ANIMEON && pst == null) return
        val ia = takeInteractions()
        val usedPst = if (source == SRC_ANIMEON) pst else null
        val body = body(0, pos, usedPst, ia)
        val gen = generation
        scope.launch {
            try {
                val r = api.watchEvent(body)
                log("watch-event ok ws=0 pos=$pos src=$source")
                if (gen == generation && r.optBoolean("presence_required", false)) requirePresence("server")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) interactions += ia
                log("pause event failed: $e")
            }
        }
    }

    // ------------------------------------------------------------------ presence

    /** A remote key press (repeats excluded). */
    fun interaction() {
        val now = clock()
        if (lastCountedAt < 0 || now - lastCountedAt >= 2_000) {
            interactions++
            lastCountedAt = now
        }
        chain = 0
        idleMs = 0
        idleLimitMs = newIdleLimit()
        chainLimit = newChainLimit()
    }

    private fun takeInteractions(): Int {
        val n = interactions
        interactions = 0
        return n
    }

    /** Before an automatic next episode: false = ask "Вы ещё смотрите?" first ([onPresence] is called). */
    fun allowAutoAdvance(): Boolean {
        if (presenceRequired) return false
        val now = clock()
        if (lastAdvanceAt >= 0 && now - lastAdvanceAt < 10_000) return true
        chain++
        lastAdvanceAt = now
        if (chain >= chainLimit) {
            requirePresence("client_chain")
            return false
        }
        return true
    }

    private fun requirePresence(reason: String) {
        if (presenceRequired) return
        presenceRequired = true
        presenceReason = reason
        log("presence $reason")
        onPresence(reason)
    }

    /** The answer to "Вы ещё смотрите?": [watching] = "Продолжить просмотр", false = "Хватит на сегодня". */
    fun resolvePresence(watching: Boolean) {
        presenceRequired = false
        presenceReason = ""
        lastAdvanceAt = -1
        if (watching) {
            chain = 0
            idleMs = 0
            idleLimitMs = newIdleLimit()
            chainLimit = newChainLimit()
        }
    }
}
