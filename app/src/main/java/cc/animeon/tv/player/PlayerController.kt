package cc.animeon.tv.player

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import cc.animeon.tv.data.BlackApi
import cc.animeon.tv.data.BlackError
import cc.animeon.tv.data.Details
import cc.animeon.tv.data.Kodik
import cc.animeon.tv.data.NetErrors
import cc.animeon.tv.data.PlayerSource
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.SkipSeg
import cc.animeon.tv.data.Stream
import cc.animeon.tv.data.Voice
import cc.animeon.tv.data.voiceLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.media3.common.C as MC

/** Scope that survives the activity so the last progress update is still delivered. */
object BgScope : CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Main-thread scope that survives the activity: [WatchStats] keeps its state on the main thread (requests go to IO in Net). */
object StatsScope : CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

data class TrackOpt(val group: Tracks.Group, val index: Int, val label: String, val selected: Boolean, val height: Int = 0)

class PlayerController internal constructor(
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    val animeId: String,
    val slug: String,
    private val black: BlackApi? = null,
    initialDetails: Details? = null,
) {
    private val tag = "AnimeOnPlayer"
    val isBlack get() = black != null

    var details by mutableStateOf(initialDetails)
    var voice by mutableStateOf<Voice?>(null)
    var episode by mutableIntStateOf(0)
    var stream by mutableStateOf<Stream?>(null)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var isPlaying by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var buffered by mutableLongStateOf(0L)
    var speed by mutableFloatStateOf(1f)
    var tracksVersion by mutableIntStateOf(0)
    /** 500 ms ticks spent loading/buffering in a row (UI shows a hint when the source is slow). */
    var stallTicks by mutableIntStateOf(0)
    var classicQuality by mutableIntStateOf(0)
    /** the stream needs an account (401): the error screen offers "Войти" and resumes after login */
    var needLogin by mutableStateOf(false)
    /** "Вы ещё смотрите?" is shown (asked by the site, after hours without a key press or a long auto-next chain) */
    var presenceAsk by mutableStateOf(false)
    private var advanceAfterPresence = false

    private var loadJob: Job? = null
    private var appliedAudioFor: String? = null
    private var lastSaveAt = 0L
    private var watchedMs = 0L
    private var lastTickPos = -1L
    private var completedSent = false
    private val autoSkipped = HashSet<String>()
    private var retried = false
    var autoStarted = false

    /** profile statistics / XP: /api/analytics/watch-event (history alone does not count there) */
    private val stats = WatchStats(
        api = object : WatchStats.Api {
            override val loggedIn: Boolean get() = !isBlack && Session.loggedIn
            override suspend fun watchEvent(body: org.json.JSONObject): org.json.JSONObject = Repo.watchEvent(body)
            override suspend fun freshPst(animeId: String, episode: Int, translation: String, old: String?): Pair<String, Long>? =
                Repo.freshPst(animeId, episode, translation, old)
            override suspend fun registerFp() = Repo.registerFp()
            override suspend fun ensureInList(animeId: String) {
                val a = details?.anime ?: return
                if (a.id == animeId && Repo.entry(a.id) == null) Repo.setStatus(a, "watching")
            }
        },
        scope = StatsScope,
        position = { player.currentPosition.coerceAtLeast(0) / 1000 },
        log = { if (!isBlack) Log.i("AnimeOnE2E", "stats $it") },
    ).also { it.onPresence = { reason -> askPresence(reason) } }

    val title: String get() = details?.anime?.title ?: ""
    /** Episodes of the current voice that can be opened now (a guest: the ones Kodik has). */
    val episodes: List<Int> get() = voice?.let { PlayerSource.episodes(it).ifEmpty { it.episodes } }?.sorted() ?: emptyList()
    val nextEpisode: Int? get() = episodes.firstOrNull { it > episode }
    val prevEpisode: Int? get() = episodes.lastOrNull { it < episode }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            // paused by the user (not buffering, not the end): position-only watch event, like the site on "pause"
            if (!playing && !player.playWhenReady && player.playbackState == Player.STATE_READY) stats.paused()
        }

        override fun onPlaybackStateChanged(state: Int) {
            buffering = state == Player.STATE_BUFFERING
            if (state == Player.STATE_READY) {
                loading = false
                retried = false
            }
            if (state == Player.STATE_ENDED) {
                ended = true
                saveProgress(force = true, completed = true)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            tracksVersion++
            applyDefaultTracks()
        }

        override fun onPlayerError(e: PlaybackException) {
            val host = stream?.url?.let { runCatching { java.net.URI(it).host }.getOrNull() }
            if (!isBlack) Log.w(tag, "player error ${e.errorCodeName}: ${e.message} (host $host)")
            // the data source already retried network errors (QuickRetryPolicy) - a fresh re-resolve only helps for expired links
            val netDown = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            // ... or for Kodik, where the other route (direct / through the site) may name a server that answers
            if (!retried && (!netDown || stream?.source == PlayerSource.CLASSIC)) {
                retried = true
                val pos = player.currentPosition
                load(episode, voice?.name ?: "", pos / 1000, fresh = true)
            } else {
                loading = false
                error = if (netDown) {
                    val who = if (stream?.source == "classic") "Сервер Kodik" else "Сервер видео"
                    "$who не отвечает. Выберите другую озвучку или повторите позже."
                } else "Ошибка воспроизведения (${e.errorCodeName})"
            }
        }
    }

    init {
        player.addListener(listener)
        scope.launch {
            while (isActive) {
                tick()
                delay(500)
            }
        }
    }

    fun release() {
        player.removeListener(listener)
        stats.close()
        // credited minutes give XP: reload the profile so the level / XP shown in the app is current
        if (stats.creditedAny) StatsScope.launch { Repo.refreshMe() }
    }

    fun load(ep: Int, voiceName: String, startSec: Long, fresh: Boolean = false) {
        loadJob?.cancel()
        if (isBlack) player.stop()
        if (episode != 0 && (ep != episode)) saveProgress(force = true)
        loading = true
        error = null
        needLogin = false
        ended = false
        loadJob = scope.launch {
            try {
                val key = slug.ifEmpty { animeId }
                val d = details ?: (black?.details(key) ?: Repo.details(key)).also { details = it }
                // a guest only gets what Kodik has: the asked voice when it can be opened, then any voice that can;
                // when none can, the asked one is kept and the error screen offers to log in
                fun ok(x: Voice) = PlayerSource.playable(x, ep)
                val asked = d.voices.firstOrNull { it.name == voiceName && ep in it.episodes }
                val v = asked?.takeIf { ok(it) }
                    ?: d.voices.firstOrNull { it.name == Prefs.voiceFor(d.anime.id) && ok(it) }
                    ?: cc.animeon.tv.data.FavVoices.best(d.voices, ep)?.takeIf { ok(it) }
                    ?: d.voices.firstOrNull { ok(it) }
                    ?: asked
                    ?: d.voices.firstOrNull { ep in it.episodes }
                    ?: throw IllegalStateException("Серия $ep недоступна")
                voice = v
                if (episode != ep) {
                    completedSent = false
                    autoSkipped.clear()
                    watchedMs = 0
                }
                episode = ep
                val s = resolve(d, v, ep, fresh)
                stream = s
                appliedAudioFor = null
                if (!isBlack) {
                    Prefs.setVoiceFor(d.anime.id, v.name)
                    Prefs.lastVoice = v.name
                }
                val item = MediaItem.Builder().setUri(s.url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                val params = player.trackSelectionParameters.buildUpon()
                    .clearOverrides()
                    .setMaxVideoSize(Int.MAX_VALUE, if (Prefs.quality > 0 && s.source == "vod") Prefs.quality else Int.MAX_VALUE)
                params.setTrackTypeDisabled(MC.TRACK_TYPE_TEXT, Prefs.subtitles.isEmpty())
                player.trackSelectionParameters = params.build()
                player.setMediaItem(item, startSec.coerceAtLeast(0) * 1000)
                player.prepare()
                player.playWhenReady = true
                lastTickPos = -1
                stats.setEpisode(d.anime.id, ep, v.name)
                stats.setStream(s.source, s.pst, s.pstExp, s.presenceRequired)
                if (!isBlack) Log.i("AnimeOnE2E", "loaded ep=$ep voice=${v.name} src=${s.source} start=$startSec skips=${s.skips.size}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                if (!isBlack) Log.w(tag, "load failed: $e")
                loading = false
                error = if (isBlack && e !is BlackError) "Не удалось подключиться к плееру Black." else e.message ?: "Не удалось загрузить серию"
            }
        }
    }

    /** The site's own player; without multi-audio when the multi-audio stream fails. */
    private suspend fun resolveVod(d: Details, v: Voice, ep: Int): Stream =
        try {
            Repo.resolveVod(d.anime.id, ep, v.name, true)
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e)
            Log.w(tag, "vod multi failed: $e")
            Repo.resolveVod(d.anime.id, ep, v.name, false)
        }

    /** How the Kodik stream that is playing was resolved: straight from Kodik or through the site. */
    private var kodikDirect = true

    /**
     * Kodik: straight from its embed page first. Kodik hands out a video server for the network that asks; through
     * the site that is the site's server, not this TV, and such a server may be unreachable from here. The site
     * (accounts only) is the fallback, and a retry after a playback failure ([fresh]) starts with the other route.
     */
    private suspend fun resolveKodik(d: Details, v: Voice, ep: Int, link: String, fresh: Boolean): Stream {
        val site = Session.loggedIn
        val directFirst = !(fresh && site && kodikDirect)
        var first: Exception? = null
        for (direct in if (site) listOf(directFirst, !directFirst) else listOf(true)) {
            try {
                val s = if (direct) Kodik.resolve(link) else Repo.resolveClassic(d.anime.id, ep, v.name, link, fresh)
                kodikDirect = direct
                Log.i("AnimeOnE2E", "kodik via=${if (direct) "direct" else "site"} host=${runCatching { java.net.URI(s.url).host }.getOrNull()}")
                return s
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e)
                if (first == null) first = e
                Log.w(tag, "kodik ${if (direct) "direct" else "through the site"} failed: $e")
            }
        }
        throw first ?: IllegalStateException("Поток недоступен")
    }

    private suspend fun resolve(d: Details, v: Voice, ep: Int, fresh: Boolean): Stream {
        if (black != null) return black.resolve(d.anime.id, ep, v.name)
        var last: Exception? = null
        // the preferred player first ("Плеер" setting), the other one when it fails or lacks the episode
        for (src in PlayerSource.order(v, ep)) {
            try {
                if (src == PlayerSource.VOD) return resolveVod(d, v, ep)
                val s = resolveKodik(d, v, ep, v.classicLinks.getValue(ep), fresh)
                classicQuality = s.qualities.entries.firstOrNull { it.value == s.url }?.key ?: 0
                return s
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e)
                last = e
                Log.w(tag, "$src failed: $e")
            }
        }
        val code = (last as? cc.animeon.tv.data.ApiException)?.code
        // nothing to try for a guest: the episode is only in the site's own player
        val guestOnly = last == null && !Session.loggedIn && ep in v.vodEpisodes
        if (code == 401 || guestOnly) needLogin = true
        throw IllegalStateException(
            when {
                guestOnly -> "Эта серия есть только в плеере AnimeOn — войдите в аккаунт или выберите другую озвучку"
                code == 401 -> "Эта серия доступна только после входа в аккаунт"
                code == 403 -> "Доступ к серии ограничен: ${last?.message}"
                last != null -> NetErrors.friendly(last)
                else -> "Поток недоступен"
            }
        )
    }

    /** "Плеер" panel: remembers the player and reopens this episode in it from the same place. */
    fun switchSource(pref: String) {
        if (isBlack) return
        Prefs.player = pref
        val v = voice ?: return
        val want = PlayerSource.first(v, episode) ?: return
        if (want == stream?.source && error == null) return
        load(episode, v.name, player.currentPosition.coerceAtLeast(0) / 1000)
    }

    /** Selects the audio track matching the chosen voice in multi-audio streams. */
    private fun applyDefaultTracks() {
        val s = stream ?: return
        val v = voice ?: return
        val key = s.url + v.name
        if (appliedAudioFor == key) return
        val audio = audioOptions()
        if (audio.isEmpty()) return
        appliedAudioFor = key
        val match = audio.firstOrNull { it.group.getTrackFormat(it.index).label == v.name }
            ?: audio.firstOrNull { it.label.equals(voiceLabel(v.name), true) }
        if (match != null && !match.selected) selectTrack(match)
    }

    fun audioOptions(): List<TrackOpt> = options(MC.TRACK_TYPE_AUDIO) { f ->
        voiceLabel(f.label ?: f.language ?: "Дорожка")
    }

    fun textOptions(): List<TrackOpt> = options(MC.TRACK_TYPE_TEXT) { f ->
        val name = f.label ?: f.language ?: "Субтитры"
        if (f.isRussianSigns()) "$name · только надписи" else name
    }

    fun videoOptions(): List<TrackOpt> = options(MC.TRACK_TYPE_VIDEO) { f -> if (f.height > 0) "${f.height}p" else "Видео" }
        .sortedByDescending { it.height }

    private fun options(type: Int, label: (androidx.media3.common.Format) -> String): List<TrackOpt> {
        val out = mutableListOf<TrackOpt>()
        for (g in player.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                out.add(TrackOpt(g, i, label(f), g.isTrackSelected(i), f.height))
            }
        }
        return out
    }

    val textEnabled: Boolean get() = !player.trackSelectionParameters.disabledTrackTypes.contains(MC.TRACK_TYPE_TEXT)

    fun selectTrack(t: TrackOpt) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(t.group.type, false)
            .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, t.index))
            .build()
        tracksVersion++
    }

    fun disableText() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(MC.TRACK_TYPE_TEXT, true).build()
        tracksVersion++
    }

    fun autoVideo() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(MC.TRACK_TYPE_VIDEO).setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE).build()
        tracksVersion++
    }

    fun changeClassicQuality(h: Int) {
        val s = stream ?: return
        val url = s.qualities[h] ?: return
        classicQuality = h
        val pos = player.currentPosition
        stream = s.copy(url = url)
        player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build(), pos)
        player.prepare()
        player.playWhenReady = true
    }

    /**
     * Changes the voice: switches the audio track if the current stream already contains it, otherwise reloads.
     * Returns a message when the voice cannot be opened (a guest and a voice of the site's own player).
     */
    fun switchVoice(v: Voice): String? {
        if (!Session.loggedIn && (PlayerSource.episodes(v).isEmpty() || (episode in v.episodes && !PlayerSource.playable(v, episode)))) {
            return "«${v.label}» есть только в плеере AnimeOn — нужен вход в аккаунт"
        }
        val opt = audioOptions().firstOrNull { it.group.getTrackFormat(it.index).label == v.name }
        if (opt != null && stream?.source == "vod" && episode in v.vodEpisodes) {
            voice = v
            stats.setEpisode(details?.anime?.id ?: animeId, episode, v.name)
            appliedAudioFor = (stream?.url ?: "") + v.name
            selectTrack(opt)
            if (!isBlack) {
                Prefs.setVoiceFor(animeId, v.name)
                Prefs.lastVoice = v.name
            }
            return null
        }
        val eps = PlayerSource.episodes(v)
        val ep = if (episode in eps) episode else eps.minOrNull() ?: return null
        val pos = if (ep == episode) player.currentPosition / 1000 else 0
        load(ep, v.name, pos)
        return null
    }

    fun togglePlay() {
        if (presenceAsk) {
            presenceContinue()
            return
        }
        if (ended) {
            player.seekTo(0); ended = false
        }
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekBy(ms: Long) {
        val d = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = (player.currentPosition + ms).coerceIn(0, d - 1000)
        player.seekTo(target)
        position = target
        ended = false
    }

    fun seekTo(ms: Long) {
        player.seekTo(ms.coerceAtLeast(0))
        position = ms
        ended = false
    }

    fun changeSpeed(s: Float) {
        speed = s
        player.setPlaybackSpeed(s)
    }

    fun activeSkip(): SkipSeg? {
        val s = stream ?: return null
        val p = position / 1000.0
        return s.skips.firstOrNull { p >= it.start && p < it.end - 1.5 }
    }

    /** [auto]: skipped by the "auto skip" setting, not by the user (an ending at the very end then counts as auto-next). */
    fun skip(seg: SkipSeg, auto: Boolean = false) {
        val durS = duration / 1000.0
        val next = nextEpisode
        if (seg.type == "ed" && durS > 0 && seg.end >= durS - 15 && next != null) {
            if (auto) autoNext() else playNext()
            return
        }
        seekTo((seg.end * 1000).toLong())
    }

    /** Automatic next episode (end countdown, auto-skipped ending): after a long chain "Вы ещё смотрите?" comes first. */
    fun autoNext() {
        if (nextEpisode == null) return
        if (stats.allowAutoAdvance()) playNext() else advanceAfterPresence = true
    }

    /** A remote key press: resets the idle / auto-next presence checks and is reported to the site as activity. */
    fun interaction() = stats.interaction()

    private fun askPresence(reason: String) {
        presenceAsk = true
        player.pause()
        Log.i("AnimeOnE2E", "presence ask $reason")
    }

    /** "Продолжить просмотр" */
    fun presenceContinue() {
        presenceAsk = false
        stats.resolvePresence(true)
        val advance = advanceAfterPresence && nextEpisode != null
        advanceAfterPresence = false
        if (advance) playNext() else player.play()
    }

    /** "Хватит на сегодня" */
    fun presenceStop() {
        presenceAsk = false
        advanceAfterPresence = false
        stats.resolvePresence(false)
    }

    fun playNext() {
        val n = nextEpisode ?: return
        saveProgress(force = true, completed = true)
        load(n, voice?.name ?: "", 0)
    }

    fun playPrev() {
        val p = prevEpisode ?: return
        load(p, voice?.name ?: "", 0)
    }

    private var logN = 0

    /** Current selected audio track label (for status logging / tests). */
    private fun audioLabel(): String {
        for (g in player.currentTracks.groups) {
            if (g.type != MC.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) if (g.isTrackSelected(i)) return g.getTrackFormat(i).label ?: g.getTrackFormat(i).language ?: "?"
        }
        return "-"
    }

    private fun tick() {
        position = player.currentPosition.coerceAtLeast(0)
        duration = player.duration.takeIf { it > 0 } ?: ((stream?.duration ?: 0.0) * 1000).toLong()
        buffered = player.bufferedPosition
        stallTicks = if (loading || buffering) stallTicks + 1 else 0
        if (!isBlack && ++logN % 6 == 0) {
            // machine-readable status line, used by tools/e2e.py
            Log.i(
                "AnimeOnE2E",
                "state ep=$episode voice=${voice?.name} src=${stream?.source} pos=$position dur=$duration " +
                    "playing=${player.isPlaying} buffering=$buffering audio=${audioLabel()} speed=$speed " +
                    "skip=${activeSkip()?.type ?: "-"} err=${error ?: "-"}",
            )
        }
        // while the next episode / voice resolves the old stream may still be running: it must not count for the new one
        // (it did: at the very end of an episode the next one could be marked watched with the old position)
        if (player.isPlaying && !loading) {
            var played = 0L
            if (lastTickPos >= 0) {
                val delta = position - lastTickPos
                if (delta in 1..2500) {
                    watchedMs += delta
                    played = delta
                }
            }
            lastTickPos = position
            stats.tick(played, true)
            // auto skip
            if (Prefs.autoSkip) {
                activeSkip()?.let { seg ->
                    val k = "$episode:${seg.type}:${seg.start}"
                    if (autoSkipped.add(k)) skip(seg, auto = true)
                }
            }
            // the site's rule: 80 % reached with 10 % really watched, or 95 %
            val completed = stats.completionReached(position, duration)
            if (completed && !completedSent) saveProgress(force = true, completed = true)
            else if (System.currentTimeMillis() - lastSaveAt > 30_000) saveProgress()
        } else {
            lastTickPos = -1
            stats.tick(0, false)
        }
    }

    /** Home-screen "Continue watching" card: this episode, the next one after the credits, none after the finale. */
    private fun publishWatchNext(d: Details, v: Voice, ep: Int, pos: Long, dur: Long, done: Boolean) {
        val a = d.anime
        val next = if (done) v.episodes.sorted().firstOrNull { it > ep } else null
        if (done && next == null) {
            BgScope.launch { cc.animeon.tv.WatchNext.remove(a.id) }
            return
        }
        if (!done && pos < 10) return
        val e = next ?: ep
        val shots = d.episodeShots[e].orEmpty()
        val img = shots.getOrNull(minOf(1, shots.size - 1)) ?: d.screenshots.firstOrNull()?.url ?: a.backdrop
        val entry = cc.animeon.tv.WatchNext.Entry(
            a.id, a.slug, a.title, img.ifEmpty { a.poster }, img.isNotEmpty(), e, v.name,
            if (next != null) 0 else pos, dur, next != null, System.currentTimeMillis(),
        )
        BgScope.launch { cc.animeon.tv.WatchNext.publish(entry) }
    }

    /** The player closes or goes to the background: last progress + a final position event for the statistics. */
    fun leaving() {
        saveProgress(force = true)
        stats.exit()
    }

    /**
     * Sends watch progress to the site (history + list progress) and keeps a local copy.
     * The profile statistics (watch time / titles / episodes) are separate: [WatchStats].
     */
    fun saveProgress(force: Boolean = false, completed: Boolean = false) {
        if (isBlack) return // No cross-catalogue history, watch list, local position, or TV recommendations.
        val d = details ?: return
        val v = voice ?: return
        val ep = episode
        if (ep <= 0) return
        val pos = player.currentPosition / 1000
        val dur = (player.duration.takeIf { it > 0 } ?: 0L) / 1000
        if (!force && pos < 5) return
        lastSaveAt = System.currentTimeMillis()
        Prefs.setLocalPos(d.anime.id, ep, if (completed) 0 else pos, dur)
        if (force || completed) publishWatchNext(d, v, ep, pos, dur, completed || completedSent)
        if (!Session.loggedIn) return
        val watched = watchedMs / 1000
        watchedMs = 0
        val markDone = completed && !completedSent
        if (markDone) completedSent = true
        val id = d.anime.id
        val name = v.name
        BgScope.launch {
            try {
                Repo.saveHistory(id, ep, name, watched, pos, markDone)
                if (markDone) Repo.saveProgress(id, ep, name)
                Log.i("AnimeOnE2E", "saved ep=$ep pos=$pos watched=$watched done=$markDone")
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                Log.w(tag, "save progress failed: $e")
            }
        }
    }
}
