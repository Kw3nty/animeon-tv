package cc.animeon.tv.player

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import cc.animeon.tv.data.CoWatch
import cc.animeon.tv.data.CwMe
import cc.animeon.tv.data.CwMedia
import cc.animeon.tv.data.CwMember
import cc.animeon.tv.data.CwMsg
import cc.animeon.tv.data.CwRoom
import cc.animeon.tv.data.CwSnapshot
import cc.animeon.tv.data.CwState
import cc.animeon.tv.data.Details
import cc.animeon.tv.data.LiveSlot
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.ServerClock
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.SkipSeg
import cc.animeon.tv.data.SseConnection
import cc.animeon.tv.data.StickerPack
import cc.animeon.tv.data.Stickers
import cc.animeon.tv.data.str
import cc.animeon.tv.data.voiceLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs
import androidx.media3.common.C as MC

/**
 * Synchronised playback for a watch-together room (or the site's main live channel when [live]).
 *
 * The server keeps the authoritative state (episode, voice, playing, position at an anchor time); every client
 * computes where the video must be "now" on the server clock and follows it: small drift is corrected by a slightly
 * faster/slower playback, big drift by a seek (same policy as the site's player).
 */
class CoController(
    val player: ExoPlayer,
    private val scope: CoroutineScope,
    val code: String,
    private var invite: String?,
    private var password: String?,
    val live: Boolean,
    private val created: Boolean,
) {
    private val tag = "AnimeOnCw"

    enum class Phase { Joining, NeedPassword, NeedLogin, Ready, Ended, Failed }

    var phase by mutableStateOf(Phase.Joining)
    var failText by mutableStateOf("")
    var room by mutableStateOf<CwRoom?>(null)
    var state by mutableStateOf<CwState?>(null)
    var me by mutableStateOf<CwMe?>(null)
    var members by mutableStateOf<List<CwMember>>(emptyList())
    val messages = mutableStateListOf<CwMsg>()
    var pinned by mutableStateOf<CwMsg?>(null)
    var viewers by mutableIntStateOf(0)
    var connected by mutableStateOf(false)
    var reconnecting by mutableIntStateOf(0)
    var inviteUrl by mutableStateOf("")
    var slot by mutableStateOf<LiveSlot?>(null)
    var nextSlot by mutableStateOf<LiveSlot?>(null)
    var details by mutableStateOf<Details?>(null)

    var media by mutableStateOf<CwMedia?>(null)
    var mediaError by mutableStateOf<String?>(null)
    var resolving by mutableStateOf(false)
    var quality by mutableIntStateOf(0)
    var isPlaying by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var buffered by mutableLongStateOf(0L)
    var drift by mutableLongStateOf(0L)
    var rate by mutableStateOf(1f)
    var ended by mutableStateOf(false)
    /** one-shot user notices (toast) */
    var notice by mutableStateOf<String?>(null)
    var noticeId by mutableIntStateOf(0)
    /** the newest chat message, for the bubble shown while the chat is hidden */
    var lastIncoming by mutableStateOf<CwMsg?>(null)
    var sending by mutableStateOf(false)

    val canControl: Boolean get() = !live && CoWatch.canControl(me?.role, room?.settings?.controlPolicy ?: "host")
    val isHost: Boolean get() = me?.role == "host"
    val title: String get() = if (live) slot?.animeTitle ?: "" else room?.animeTitle ?: ""
    val episode: Int get() = if (live) slot?.episode ?: 0 else state?.episode ?: room?.episode ?: 0
    val translation: String get() = if (live) slot?.translation ?: "" else state?.translation ?: room?.translation ?: ""

    /** episodes of the current voice (room info, else the title page) */
    val episodes: List<Int>
        get() {
            val r = room
            val fromRoom = r?.episodesAvailable?.filter { it > 0 }?.sorted().orEmpty()
            if (fromRoom.isNotEmpty()) return fromRoom
            val v = details?.voices?.firstOrNull { it.name == translation }
            return v?.episodes?.sorted().orEmpty()
        }

    val voices: List<String>
        get() {
            val fromRoom = room?.translationsAvailable.orEmpty()
            if (fromRoom.isNotEmpty()) return fromRoom
            return details?.voices?.filter { episode in it.episodes }?.map { it.name }.orEmpty()
        }

    private var sse: SseConnection? = null
    private var presenceJob: Job? = null
    private var resolveJob: Job? = null
    private var loadedEpoch = -1
    private var loadedSlot = ""
    private var lastSeekAt = 0L
    private var seekPending = false
    private var seekLatency = 600L
    private var rateSince = 0L
    private var autoNextFor = -1
    private var appliedAudio: String? = null
    private var retriedMedia = false
    private var stopped = false
    private val seenMsg = HashSet<String>()

    /** "Вы ещё смотрите?" is shown: the site credits no more watch time until it is answered */
    var presenceAsk by mutableStateOf(false)

    /**
     * History + profile statistics of the account for what is watched in the room (not for the main live channel:
     * the site's live player reports neither).
     */
    private val watch: RoomWatch? = if (live) null else RoomWatch(
        api = object : RoomWatch.Api {
            override val loggedIn: Boolean get() = Session.loggedIn
            override suspend fun watchEvent(body: JSONObject): JSONObject = Repo.watchEvent(body)
            override suspend fun freshPst(animeId: String, episode: Int, translation: String, old: String?): Pair<String, Long>? =
                Repo.freshPst(animeId, episode, translation, old)
            override suspend fun registerFp() = Repo.registerFp()
            override suspend fun ensureInList(animeId: String) {
                val a = details?.anime ?: return
                if (a.id == animeId && Repo.entry(a.id) == null) Repo.setStatus(a, "watching")
            }
            override suspend fun saveHistory(animeId: String, ep: Int, translation: String, watchSec: Long, posSec: Long, completed: Boolean) =
                Repo.saveHistory(animeId, ep, translation, watchSec, posSec, completed)
            override suspend fun saveProgress(animeId: String, ep: Int, translation: String) = Repo.saveProgress(animeId, ep, translation)
        },
        scope = StatsScope,
        positionMs = { player.currentPosition },
        durationMs = { player.duration.takeIf { it > 0 } ?: ((media?.durationSec ?: 0.0) * 1000).toLong() },
        log = { Log.i("AnimeOnE2E", "cwstats $it") },
    ).also { w ->
        w.stats.onPresence = { reason ->
            presenceAsk = true
            Log.i("AnimeOnE2E", "cw presence ask $reason")
        }
    }

    // seek presses are coalesced (holding → +10 s steps) and sent once
    private var seekDraft = -1L
    private var seekDraftJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(p: Boolean) {
            isPlaying = p
            // the room (or this screen) paused, not buffering / the end: position-only watch event, like the site
            if (!p && !player.playWhenReady && player.playbackState == Player.STATE_READY) watch?.paused()
        }

        override fun onPlaybackStateChanged(s: Int) {
            val b = s == Player.STATE_BUFFERING
            if (b != buffering) {
                buffering = b
                sendPresence()
            }
            if (s == Player.STATE_READY) {
                if (seekPending) {
                    val l = System.currentTimeMillis() - lastSeekAt
                    if (l in 50..8000) seekLatency = (seekLatency * 2 + l) / 3
                    seekPending = false
                }
                retriedMedia = false
            }
            ended = s == Player.STATE_ENDED
            if (ended) onEnded()
        }

        override fun onTracksChanged(tracks: Tracks) {
            selectAudio()
        }

        override fun onPlayerError(e: PlaybackException) {
            Log.w(tag, "player error ${e.errorCodeName}: ${e.message}")
            if (!retriedMedia) {
                retriedMedia = true
                reloadMedia(fresh = true)
            } else {
                mediaError = "Видео не загружается (${e.errorCodeName}). Нажмите «Повторить»."
            }
        }
    }

    init {
        player.addListener(listener)
    }

    fun release() {
        stopLink()
        player.removeListener(listener)
        watch?.let { w ->
            w.leaving()
            w.close()
            // credited minutes give XP: reload the profile so the level / XP shown in the app is current
            if (w.stats.creditedAny) StatsScope.launch { Repo.refreshMe() }
        }
    }

    fun say(s: String) {
        notice = s
        noticeId++
    }

    // ------------------------------------------------------------ lifecycle
    fun start() {
        stopped = false
        scope.launch {
            ServerClock.sync()
            if (live) startLive() else joinRoom()
        }
        scope.launch {
            while (isActive) {
                tick()
                delay(200)
            }
        }
    }

    /** activity stopped: drop the live connection (the server marks us offline) */
    fun pause() {
        stopped = true
        stopLink()
        player.pause()
        watch?.leaving()
    }

    /** activity started again: reconnect, take the fresh state and catch up */
    fun resume() {
        if (!stopped) return
        stopped = false
        if (phase != Phase.Ready) return
        scope.launch {
            ServerClock.sync(force = true)
            if (live) refreshLive() else refreshState()
            connectSse()
        }
    }

    private fun stopLink() {
        sse?.stop()
        sse = null
        presenceJob?.cancel()
        presenceJob = null
        connected = false
    }

    fun retryJoin(newPassword: String? = null, newInvite: String? = null) {
        if (newPassword != null) password = newPassword
        if (newInvite != null) invite = newInvite
        phase = Phase.Joining
        scope.launch { if (live) startLive() else joinRoom() }
    }

    // ------------------------------------------------------------ room
    private suspend fun joinRoom() {
        if (!Session.loggedIn) {
            phase = Phase.NeedLogin
            return
        }
        try {
            var snap = CoWatch.snapshot(code)
            if (snap.room?.status == "ended") {
                applySnapshot(snap); phase = Phase.Ended; return
            }
            if (snap.joinRequired || snap.me == null) {
                val j = CoWatch.join(code, invite, password)
                snap = try {
                    CoWatch.snapshot(code)
                } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                    j
                }
                if (snap.me == null) snap = j
            }
            applySnapshot(snap)
            phase = Phase.Ready
            if (inviteUrl.isEmpty() && (isHost || room?.type != "private")) loadInvite()
            loadDetails()
            connectSse()
            onStateChanged()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            val c = CoWatch.errCode(e)
            Log.w(tag, "join $code: $e ($c)")
            failText = CoWatch.message(e)
            phase = when {
                c == "password_required" || c == "password_invalid" -> Phase.NeedPassword
                c == "room_ended" -> Phase.Ended
                (e as? cc.animeon.tv.data.ApiException)?.code == 401 -> Phase.NeedLogin
                else -> Phase.Failed
            }
        }
    }

    private fun loadInvite() {
        scope.launch {
            inviteUrl = try {
                CoWatch.invite(code)
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                ""
            }.ifEmpty { "${Prefs.origin}/together/$code" }
        }
    }

    private fun loadDetails() {
        val key = (if (live) slot?.animeUrl else room?.animeUrl)?.ifEmpty { null } ?: (if (live) slot?.animeId else room?.animeId) ?: return
        if (details?.anime?.slug == key || details?.anime?.id == key) return
        scope.launch {
            details = try {
                Repo.details(key)
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                null
            }
        }
    }

    private fun applySnapshot(s: CwSnapshot) {
        s.room?.let { room = CoWatch.mergeRoom(room, it); viewers = it.viewersCount }
        s.me?.let { me = it }
        s.members?.let { members = sortMembers(it) }
        s.state?.let { applyState(it, force = true) }
        s.messages?.let { list ->
            val pending = messages.filter { it.id.startsWith("tmp-") }
            messages.clear()
            seenMsg.clear()
            for (m in list.sortedBy { it.createdAt }.takeLast(100)) {
                messages.add(m); seenMsg.add(m.id)
            }
            messages.addAll(pending)
        }
        if (s.messages != null) pinned = s.pinned
        if (s.inviteUrl.isNotEmpty()) inviteUrl = s.inviteUrl
    }

    private fun sortMembers(l: List<CwMember>): List<CwMember> {
        fun rank(r: String) = when (r) {
            "host" -> 0
            "mod" -> 1
            else -> 2
        }
        return l.sortedWith(compareBy<CwMember>({ !it.online }, { rank(it.role) }, { it.joinedAt }))
    }

    /** Applies a newer server state (ignores late/duplicate ones). */
    private fun applyState(s: CwState, force: Boolean = false) {
        val cur = state
        if (!force && cur != null && s.epoch == cur.epoch && s.seq <= cur.seq) return
        if (!force && cur != null && s.epoch < cur.epoch) return
        val animeChanged = cur != null && s.animeId.isNotEmpty() && s.animeId != cur.animeId
        state = s
        room = room?.let { r ->
            r.copy(
                episode = s.episode.takeIf { it > 0 } ?: r.episode, translation = s.translation.ifEmpty { r.translation },
                animeId = s.animeId.ifEmpty { r.animeId }, isPlaying = s.playing,
                episodesAvailable = if (animeChanged) emptyList() else r.episodesAvailable,
                translationsAvailable = if (animeChanged || (cur != null && cur.episode != s.episode)) emptyList() else r.translationsAvailable,
            )
        }
        if (animeChanged || (cur != null && (cur.episode != s.episode || cur.translation != s.translation))) {
            // the room lists come with the snapshot: fetch it for the new title/episode
            scope.launch {
                try {
                    CoWatch.snapshot(code).room?.let { room = CoWatch.mergeRoom(room, it) }
                } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
                }
                loadDetails()
            }
        }
        onStateChanged()
    }

    private fun onStateChanged() {
        val s = state ?: return
        if (s.epoch != loadedEpoch && phase == Phase.Ready) {
            loadEpoch(s.epoch)
        }
    }

    private fun loadEpoch(epoch: Int, fresh: Boolean = false) {
        resolveJob?.cancel()
        loadedEpoch = epoch
        ended = false
        autoNextFor = -1
        resolving = true
        mediaError = null
        resolveJob = scope.launch {
            var ep = epoch
            try {
                if (me?.canPlay == false) {
                    mediaError = me?.blockReason?.ifEmpty { null }?.let { CoWatch.message(cc.animeon.tv.data.ApiException(403, it, "{\"error\":\"$it\"}")) }
                        ?: "Смотреть в этой комнате вам недоступно, но чат работает."
                    return@launch
                }
                val m = try {
                    CoWatch.resolve(code, ep, fresh)
                } catch (e: cc.animeon.tv.data.ApiException) {
                    if (CoWatch.errCode(e) != "stale_seq") throw e
                    val st = CoWatch.errState(e) ?: CoWatch.state(code) ?: throw e
                    applyState(st, force = true)
                    ep = st.epoch
                    loadedEpoch = ep
                    CoWatch.resolve(code, ep, fresh)
                }
                if (loadedEpoch != ep) return@launch
                playMedia(m)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                Log.w(tag, "resolve $ep: $e")
                mediaError = CoWatch.message(e)
            } finally {
                resolving = false
            }
        }
    }

    private fun playMedia(m: CwMedia) {
        media = m
        appliedAudio = null
        val pref = Prefs.quality
        val q = m.qualities
        val url = if (q.isNotEmpty()) {
            val h = if (quality > 0 && q.containsKey(quality)) quality
            else if (pref > 0) q.keys.filter { it <= pref }.maxOrNull() ?: q.keys.first() else q.keys.last()
            quality = h
            q[h] ?: m.url
        } else m.url
        val now = ServerClock.now()
        val target = targetAt(now)
        Log.i("AnimeOnE2E", "cw load epoch=${m.epoch} ep=$episode voice=$translation target=$target url=${url.take(60)}")
        player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build(), target)
        player.prepare()
        player.playWhenReady = isRoomPlaying()
        lastSeekAt = System.currentTimeMillis()
        seekPending = true
        rateSince = 0
        applyRate(1f)
        watch?.let { w ->
            val aid = state?.animeId?.ifEmpty { null } ?: room?.animeId ?: ""
            w.seeked()
            w.media(aid, episode, translation, m.pst, m.pstExp, m.presenceRequired)
        }
    }

    fun reloadMedia(fresh: Boolean = true) {
        if (live) {
            loadedSlot = ""
            scope.launch { refreshLive() }
        } else {
            val s = state ?: return
            loadEpoch(s.epoch, fresh)
        }
    }

    fun changeQuality(h: Int) {
        val m = media ?: return
        val url = m.qualities[h] ?: return
        quality = h
        watch?.seeked()
        player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build(), targetAt(ServerClock.now()))
        player.prepare()
        player.playWhenReady = isRoomPlaying()
        lastSeekAt = System.currentTimeMillis()
        seekPending = true
    }

    /** multi-audio streams: the track named like the room's voice */
    private fun selectAudio() {
        val t = translation
        if (t.isEmpty() || appliedAudio == t) return
        for (g in player.currentTracks.groups) {
            if (g.type != MC.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                if (f.label == t || f.label.equals(voiceLabel(t), true)) {
                    appliedAudio = t
                    if (!g.isTrackSelected(i)) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                    }
                    return
                }
            }
        }
    }

    private suspend fun refreshState() {
        try {
            val snap = CoWatch.snapshot(code)
            applySnapshot(snap)
            if (snap.room?.status == "ended") phase = Phase.Ended
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            Log.w(tag, "refresh: $e")
        }
    }

    private fun connectSse() {
        if (stopped) return
        sse?.stop()
        val path = if (live) "/api/cowatch/live/stream" else "/api/cowatch/rooms/${java.net.URLEncoder.encode(code, "UTF-8")}/stream"
        val c = SseConnection(path, ::onEvent, { up, attempt ->
            connected = up
            reconnecting = if (up) 0 else attempt
            if (up && !live) scope.launch { refreshState() }
        }, { e ->
            Log.w(tag, "sse fatal: $e")
            if (!live) scope.launch {
                refreshState()
                if (phase == Phase.Ready && me == null) {
                    failText = "Вы больше не участник этой комнаты."
                    phase = Phase.Failed
                }
            }
        })
        sse = c
        c.start(scope)
        presenceJob?.cancel()
        if (!live) presenceJob = scope.launch {
            while (isActive) {
                delay(10_000)
                sendPresence()
            }
        }
    }

    private var lastPresence = 0L

    private fun sendPresence() {
        if (live || phase != Phase.Ready || stopped) return
        val now = System.currentTimeMillis()
        if (now - lastPresence < 1500) return
        lastPresence = now
        val d = drift
        val b = buffering
        val p = player.currentPosition
        BgScope.launch {
            try {
                CoWatch.presence(code, d, b, p)
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                Log.w(tag, "presence: $e")
            }
        }
    }

    private fun onEvent(name: String, o: JSONObject) {
        if (live) return onLiveEvent(name, o)
        when (name) {
            "connected" -> {
                applySnapshot(CoWatch.parseSnapshot(o))
                if (room?.status == "ended") phase = Phase.Ended
            }
            "state" -> applyState(CoWatch.parseState(o))
            "ping" -> {
                if (o.has("viewers_count")) viewers = o.optInt("viewers_count")
                val st = state
                val ep = o.optInt("epoch", -1)
                val sq = o.optInt("seq", -1)
                if (st != null && ep >= 0 && (ep != st.epoch || sq > st.seq)) scope.launch {
                    try {
                        CoWatch.state(code)?.let { applyState(it) }
                    } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
                    }
                }
                if (o.str("room_status") == "ended") phase = Phase.Ended
            }
            "chat" -> o.optJSONObject("message")?.let { addMessage(CoWatch.parseMsg(it)) }
            "reaction" -> applyReaction(o)
            "chat_delete" -> {
                val id = o.str("id").ifEmpty { o.optJSONObject("message")?.str("id") ?: "" }
                messages.removeAll { it.id == id }
                if (pinned?.id == id) pinned = null
            }
            "pin" -> pinned = o.optJSONObject("pinned")?.let { CoWatch.parseMsg(it) }
            "presence" -> {
                viewers = o.optInt("viewers_count", viewers)
                val online = o.optJSONArray("online")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
                val buf = o.optJSONArray("buffering")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
                if (online != null || buf != null) members = sortMembers(members.map { m ->
                    m.copy(online = online?.contains(m.userId) ?: m.online, buffering = buf?.contains(m.userId) ?: m.buffering)
                })
            }
            "member" -> {
                val kind = o.str("kind")
                val m = o.optJSONObject("member")?.let { CoWatch.parseMember(it) }
                viewers = o.optInt("viewers_count", viewers)
                if (m != null) {
                    when (kind) {
                        "joined" -> {
                            members = sortMembers(members.filter { it.userId != m.userId } + m.copy(online = true))
                            if (m.userId != me?.userId && m.name.isNotEmpty()) say("${m.name} в комнате")
                        }
                        "left", "kicked", "banned" -> {
                            members = members.filter { it.userId != m.userId }
                            if (m.userId == me?.userId && kind != "left") {
                                failText = if (kind == "banned") "Вас заблокировали в этой комнате." else "Хост удалил вас из комнаты."
                                phase = Phase.Failed
                                stopLink()
                                player.pause()
                            }
                        }
                        "role_changed" -> {
                            members = sortMembers(members.map { if (it.userId == m.userId) it.copy(role = m.role) else it })
                            if (m.userId == me?.userId) {
                                me = me?.copy(role = m.role)
                                say(
                                    when (m.role) {
                                        "mod" -> "Вас сделали модератором" + if (canControl) " — пульт у вас" else ""
                                        "host" -> "Теперь вы хост комнаты"
                                        else -> "Роль модератора снята"
                                    }
                                )
                            }
                        }
                        else -> {}
                    }
                }
            }
            "room" -> o.optJSONObject("room_patch")?.let { p ->
                val r = room ?: return@let
                val merged = JSONObject()
                // rebuild through the parser so field names stay in one place
                val base = JSONObject()
                    .put("id", r.id).put("code", r.code).put("title", r.title).put("type", r.type).put("status", r.status)
                    .put("anime_id", r.animeId).put("anime_title", r.animeTitle).put("anime_url", r.animeUrl)
                    .put("episode", r.episode).put("translation", r.translation).put("capacity", r.capacity)
                    .put("members_count", r.membersCount).put("viewers_count", r.viewersCount).put("has_password", r.hasPassword)
                    .put("host_id", r.hostId).put("host_username", r.hostName).put("is_playing", r.isPlaying)
                val s = r.settings
                val settings = JSONObject().put("control_policy", s.controlPolicy).put("vote_policy", s.votePolicy)
                    .put("auto_next", s.autoNext).put("allow_reactions", s.allowReactions).put("chat_slow_seconds", s.chatSlowSeconds)
                    .put("spoiler_guard", s.spoilerGuard)
                p.optJSONObject("settings")?.let { ps -> for (k in ps.keys()) settings.put(k, ps.get(k)) }
                for (k in p.keys()) if (k != "settings") base.put(k, p.get(k))
                base.put("settings", settings)
                merged.put("x", 1)
                val n = CoWatch.parseRoom(base)
                room = n.copy(
                    poster = n.poster.ifEmpty { r.poster }, screenshot = n.screenshot.ifEmpty { r.screenshot },
                    episodesAvailable = r.episodesAvailable, translationsAvailable = r.translationsAvailable,
                    episodesTotal = r.episodesTotal, hostAvatar = r.hostAvatar, sampleAvatars = r.sampleAvatars,
                )
            }
            "system" -> when (o.str("kind")) {
                "room_ended" -> {
                    phase = Phase.Ended
                    stopLink()
                    player.pause()
                }
                "room_paused" -> room = room?.copy(status = "paused")
                "room_started" -> room = room?.copy(status = "live")
                "kicked", "banned" -> {
                    failText = if (o.str("kind") == "banned") "Вас заблокировали в этой комнате." else "Хост удалил вас из комнаты."
                    phase = Phase.Failed
                    stopLink()
                    player.pause()
                }
                "host_transferred" -> {
                    val nh = o.str("new_host_id").ifEmpty { o.str("host_id") }
                    if (nh.isNotEmpty()) {
                        members = sortMembers(members.map {
                            when {
                                it.userId == nh -> it.copy(role = "host")
                                it.role == "host" -> it.copy(role = "mod")
                                else -> it
                            }
                        })
                        room = room?.copy(hostId = nh, hostName = o.str("new_host_username").ifEmpty { room?.hostName ?: "" })
                        val m = me
                        if (m != null) {
                            if (m.userId == nh) {
                                me = m.copy(role = "host"); say("Теперь вы хост комнаты")
                            } else if (m.role == "host") me = m.copy(role = "mod")
                        }
                    }
                }
                "role_changed" -> {
                    val r = o.str("role")
                    if (r.isNotEmpty()) me = me?.copy(role = r)
                }
                else -> {}
            }
            else -> {}
        }
    }

    private fun addMessage(m: CwMsg) {
        if (m.id.isEmpty()) return
        val i = messages.indexOfFirst { it.id == m.id }
        if (i >= 0) {
            // the second copy of a message carries the full author info
            messages[i] = m
            return
        }
        // our optimistic copy
        val tmp = messages.indexOfFirst { it.id.startsWith("tmp-") && it.authorId == m.authorId && it.body == m.body && it.sticker == m.sticker }
        if (tmp >= 0) messages.removeAt(tmp)
        if (!seenMsg.add(m.id)) return
        messages.add(m)
        while (messages.size > 100) messages.removeAt(0)
        if (m.authorId != me?.userId && m.authorId != Session.user?.id) lastIncoming = m
    }

    // ------------------------------------------------------------ live channel
    private suspend fun startLive() {
        try {
            refreshLive()
            phase = Phase.Ready
            connectSse()
            scope.launch {
                try {
                    val list = CoWatch.liveMessages(40)
                    for (m in list.sortedBy { it.createdAt }) addMessage(m)
                    lastIncoming = null
                } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                    Log.w(tag, "live chat: $e")
                }
            }
            // a slot ends without an event: poll the program near its end
            scope.launch {
                while (isActive) {
                    delay(5000)
                    val s = slot ?: continue
                    if (!stopped && s.endsAt > 0 && ServerClock.now() > s.endsAt + 1500) refreshLive()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            failText = CoWatch.message(e)
            phase = Phase.Failed
        }
    }

    private suspend fun refreshLive() {
        val info = CoWatch.live()
        viewers = info.viewers
        nextSlot = info.next
        val s = info.slot
        if (s == null) {
            slot = null
            mediaError = "Сейчас в эфире пауза. Загляните чуть позже."
            player.stop()
            return
        }
        slot = s
        if (s.slotId == loadedSlot) return
        loadedSlot = s.slotId
        resolving = true
        mediaError = null
        try {
            val (m, at) = CoWatch.liveResolve(s.slotId)
            if (at != null) slot = at.copy(animeTitle = at.animeTitle.ifEmpty { s.animeTitle }, poster = at.poster.ifEmpty { s.poster }, screenshot = at.screenshot.ifEmpty { s.screenshot })
            loadDetails()
            playMedia(m)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            Log.w(tag, "live resolve: $e")
            loadedSlot = ""
            mediaError = CoWatch.message(e)
        } finally {
            resolving = false
        }
    }

    private fun onLiveEvent(name: String, o: JSONObject) {
        when (name) {
            "connected" -> o.optInt("viewers", -1).takeIf { it >= 0 }?.let { viewers = it }
            "program" -> scope.launch { refreshLive() }
            "chat" -> o.optJSONObject("message")?.let { addMessage(CoWatch.parseMsg(it)) }
            "chat_batch" -> o.optJSONArray("messages")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { addMessage(CoWatch.parseMsg(it)) } }
            "chat_delete" -> {
                val id = o.str("id")
                messages.removeAll { it.id == id }
            }
            "pin" -> pinned = o.optJSONObject("pinned")?.let { CoWatch.parseMsg(it) }
            "presence" -> {
                val v = o.optInt("viewers", o.optInt("viewers_count", -1))
                if (v >= 0) viewers = v
            }
            else -> {}
        }
    }

    // ------------------------------------------------------------ sync
    private fun isRoomPlaying(): Boolean = if (live) slot != null else state?.playing == true

    private fun targetAt(now: Long): Long {
        if (live) {
            val s = slot ?: return 0
            return (s.positionMs + (now - s.serverTimeMs)).coerceAtLeast(0)
        }
        val s = state ?: return 0
        val t = s.target(now)
        val d = player.duration
        return if (d > 0) minOf(t, d) else t
    }

    private fun applyRate(r: Float) {
        if (abs(rate - r) < 0.004f) return
        rate = r
        player.playbackParameters = PlaybackParameters(r)
    }

    private fun tick() {
        position = player.currentPosition.coerceAtLeast(0)
        duration = player.duration.takeIf { it > 0 } ?: ((media?.durationSec ?: 0.0) * 1000).toLong()
        buffered = player.bufferedPosition
        // really played video of this device (not while loading / buffering / a seek settles / the user picks a position)
        watch?.tick(
            player.isPlaying && player.playbackState == Player.STATE_READY && !seekPending && seekDraft < 0 &&
                phase == Phase.Ready && media != null && !resolving && !stopped,
        )
        if (phase != Phase.Ready || media == null || resolving || stopped) return
        if (seekDraft >= 0) return // the user is choosing a position
        val st = player.playbackState
        if (st == Player.STATE_IDLE) return
        val now = ServerClock.now()
        val target = targetAt(now)
        val d = position - target
        drift = d
        val playing = isRoomPlaying()
        if (!playing) {
            applyRate(1f)
            if (player.playWhenReady) player.pause()
            if (st == Player.STATE_READY && !seekPending && abs(d) > 400) seek(target)
            return
        }
        if (!player.playWhenReady && !ended) player.play()
        if (st != Player.STATE_READY || seekPending) return
        val dur = player.duration
        if (dur > 0 && target >= dur - 500) return // the episode is over for the room
        val seekThreshold = 2000L
        val deadZone = if (live) 500L else 250L
        when {
            abs(d) > seekThreshold -> {
                applyRate(1f)
                rateSince = 0
                // while playing a seek lands late by the buffering time: aim ahead of the room
                seek(target + seekLatency.coerceIn(0, 2500))
            }
            live -> applyRate(1f)
            abs(d) > deadZone || (rateSince > 0 && abs(d) > 80) -> {
                if (rateSince == 0L) rateSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - rateSince > 15_000) {
                    rateSince = 0
                    applyRate(1f)
                    seek(target + seekLatency.coerceIn(0, 2500))
                } else {
                    val k = (d / 4000f).coerceIn(-0.08f, 0.08f)
                    applyRate(1f - k)
                }
            }
            else -> {
                rateSince = 0
                applyRate(1f)
            }
        }
        val log = (now / 200) % 25 == 0L
        if (log) Log.i("AnimeOnE2E", "cw sync pos=$position target=$target drift=$d rate=$rate playing=$playing buf=$buffering")
    }

    private fun seek(ms: Long) {
        val d = player.duration
        val t = if (d > 0) ms.coerceIn(0, d - 300) else ms.coerceAtLeast(0)
        player.seekTo(t)
        lastSeekAt = System.currentTimeMillis()
        seekPending = true
        watch?.seeked()
    }

    private fun onEnded() {
        if (live) return
        val s = state ?: return
        val next = episodes.firstOrNull { it > s.episode }
        if (canControl && room?.settings?.autoNext == true && next != null && autoNextFor != s.epoch) {
            autoNextFor = s.epoch
            autoNextCountdown = 5
            scope.launch {
                while (autoNextCountdown > 0) {
                    delay(1000)
                    if (autoNextCountdown <= 0) return@launch
                    autoNextCountdown--
                }
                if (autoNextCountdown == 0 && state?.epoch == s.epoch) {
                    autoNextCountdown = -1
                    control(JSONObject().put("type", "NEXT_EP"))
                }
            }
        }
    }

    var autoNextCountdown by mutableIntStateOf(-1)

    fun cancelAutoNext() {
        autoNextCountdown = -1
    }

    // ------------------------------------------------------------ remote (host / moderators)
    private fun denied(): Boolean {
        if (canControl) return false
        say(
            if (live) "Эфир идёт для всех одновременно — управлять им нельзя"
            else when (room?.settings?.controlPolicy) {
                "mods" -> "Плеером управляют хост и модераторы"
                "everyone" -> "Сначала войдите в комнату"
                else -> "Плеером управляет хост комнаты" + (room?.hostName?.ifEmpty { null }?.let { " ($it)" } ?: "")
            }
        )
        return true
    }

    private fun control(body: JSONObject, retry: Boolean = true) {
        scope.launch {
            body.put("client_seq", state?.seq ?: 0)
            try {
                CoWatch.control(code, body)?.let { applyState(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                val c = CoWatch.errCode(e)
                Log.w(tag, "control ${body.optString("type")}: $e ($c)")
                when {
                    c == "stale_seq" -> {
                        val st = CoWatch.errState(e)
                        if (st != null) applyState(st, force = true)
                        if (retry && body.optString("type") != "NEXT_EP" && body.optString("type") != "PREV_EP") control(body, false)
                    }
                    c == "control_busy" && retry -> {
                        delay(CoWatch.retryAfterMs(e).coerceIn(300, 1500))
                        control(body, false)
                    }
                    else -> {
                        say(CoWatch.message(e))
                        // undo the optimistic local change
                        try {
                            CoWatch.state(code)?.let { applyState(it, force = true) }
                        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
                        }
                    }
                }
            }
        }
    }

    /** local prediction so the press feels instant; the server answer replaces it */
    private fun predict(playing: Boolean = state?.playing ?: false, posMs: Long? = null) {
        val s = state ?: return
        val now = ServerClock.now()
        state = s.copy(playing = playing, positionMs = posMs ?: s.target(now), anchorAtMs = now)
    }

    fun togglePlay() {
        if (denied()) return
        val s = state ?: return
        if (ended && !s.playing) {
            predict(true, 0)
            control(JSONObject().put("type", "SEEK").put("position_ms", 0))
            control(JSONObject().put("type", "PLAY"))
            return
        }
        predict(!s.playing)
        if (s.playing) player.pause() else player.play()
        control(JSONObject().put("type", if (s.playing) "PAUSE" else "PLAY"))
    }

    fun play() {
        if (state?.playing == false) togglePlay()
    }

    fun pausePlayback() {
        if (state?.playing == true) togglePlay()
    }

    /** D-pad seeking: moves a local marker, sends one SEEK when the presses stop */
    fun seekBy(ms: Long) {
        if (denied()) return
        val base = if (seekDraft >= 0) seekDraft else player.currentPosition
        val d = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        seekDraft = (base + ms).coerceIn(0, d - 1000)
        watch?.seeked()
        player.seekTo(seekDraft)
        position = seekDraft
        seekDraftJob?.cancel()
        seekDraftJob = scope.launch {
            delay(650)
            commitSeek()
        }
    }

    fun seekTo(ms: Long) {
        if (denied()) return
        seekDraft = ms.coerceAtLeast(0)
        commitSeek()
    }

    private fun commitSeek() {
        val t = seekDraft
        if (t < 0) return
        seekDraft = -1
        seekDraftJob?.cancel()
        predict(posMs = t)
        lastSeekAt = System.currentTimeMillis()
        seekPending = true
        watch?.seeked()
        player.seekTo(t)
        control(JSONObject().put("type", "SEEK").put("position_ms", t))
    }

    fun skip(seg: SkipSeg) {
        val next = episodes.firstOrNull { it > episode }
        val durS = duration / 1000.0
        if (seg.type == "ed" && durS > 0 && seg.end >= durS - 15 && next != null) return nextEpisode()
        seekTo((seg.end * 1000).toLong())
    }

    fun activeSkip(): SkipSeg? {
        val m = media ?: return null
        val p = position / 1000.0
        return m.skips.firstOrNull { p >= it.start && p < it.end - 1.5 }
    }

    fun nextEpisode() {
        if (denied()) return
        autoNextCountdown = -1
        control(JSONObject().put("type", "NEXT_EP"))
    }

    fun prevEpisode() {
        if (denied()) return
        control(JSONObject().put("type", "PREV_EP"))
    }

    fun loadEpisode(ep: Int) {
        if (denied()) return
        control(JSONObject().put("type", "LOAD").put("episode", ep).put("translation", translation).put("position_ms", 0))
    }

    fun loadVoice(v: String) {
        if (denied()) return
        val pos = player.currentPosition.coerceAtLeast(0)
        control(JSONObject().put("type", "LOAD").put("episode", episode).put("translation", v).put("position_ms", pos))
    }

    // ------------------------------------------------------------ chat
    fun send(text: String, onDone: (Boolean) -> Unit = {}) {
        val body = text.trim()
        if (body.isEmpty() || sending) return
        sending = true
        val u = Session.user
        val tmp = CwMsg(
            "tmp-${System.nanoTime()}", me?.userId ?: u?.id ?: "", u?.name ?: "Вы", u?.avatar ?: "", me?.role ?: "",
            body, "", false, false, u?.premium == true, ServerClock.now(),
        )
        messages.add(tmp)
        scope.launch {
            try {
                val m = if (live) CoWatch.sendLiveMessage(body) else CoWatch.sendMessage(code, body, player.currentPosition)
                messages.remove(tmp)
                if (m != null) {
                    val i = messages.indexOfFirst { it.id == m.id }
                    if (i < 0 && seenMsg.add(m.id)) messages.add(m)
                }
                onDone(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                messages.remove(tmp)
                say(CoWatch.message(e))
                onDone(false)
            } finally {
                sending = false
            }
        }
    }

    // ------------------------------------------------------------ stickers & reactions
    val reactionsAllowed: Boolean get() = !live && room?.settings?.allowReactions != false
    var stickerPacks by mutableStateOf<List<StickerPack>>(emptyList())
    private var stickersLoading = false

    fun loadStickers() {
        if (stickerPacks.isNotEmpty() || stickersLoading) return
        stickersLoading = true
        val fb = if (Session.user?.premium == true) Stickers.fallback else emptyList()
        scope.launch {
            stickerPacks = try {
                CoWatch.stickerPacks().filter { it.hasAccess && it.count > 0 }.ifEmpty { fb }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                Log.w(tag, "stickers: $e")
                fb
            } finally {
                stickersLoading = false
            }
        }
    }

    fun sendSticker(id: String, onDone: (Boolean) -> Unit = {}) {
        if (id.isEmpty() || sending) return
        sending = true
        val u = Session.user
        val tmp = CwMsg(
            "tmp-${System.nanoTime()}", me?.userId ?: u?.id ?: "", u?.name ?: "Вы", u?.avatar ?: "", me?.role ?: "",
            "", id, false, false, u?.premium == true, ServerClock.now(),
        )
        messages.add(tmp)
        scope.launch {
            try {
                val m = if (live) CoWatch.sendLiveMessage("", id) else CoWatch.sendMessage(code, "", player.currentPosition, id)
                messages.remove(tmp)
                if (m != null && messages.none { it.id == m.id } && seenMsg.add(m.id)) messages.add(m)
                onDone(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                messages.remove(tmp)
                say(CoWatch.message(e))
                onDone(false)
            } finally {
                sending = false
            }
        }
    }

    fun react(msgId: String, emoji: String) {
        if (!reactionsAllowed || msgId.isEmpty() || msgId.startsWith("tmp-")) return
        val myId = me?.userId ?: Session.user?.id ?: ""
        val before = messages.firstOrNull { it.id == msgId }
        if (before != null && myId.isNotEmpty()) {
            val r = LinkedHashMap(before.reactions)
            val users = r[emoji].orEmpty()
            val next = if (myId in users) users - myId else users + myId
            if (next.isEmpty()) r.remove(emoji) else r[emoji] = next
            replaceReactions(msgId, r)
        }
        scope.launch {
            try {
                CoWatch.toggleReaction(code, msgId, emoji)?.let { replaceReactions(msgId, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                if (before != null) replaceReactions(msgId, before.reactions)
                say(CoWatch.message(e))
            }
        }
    }

    private fun replaceReactions(id: String, r: Map<String, List<String>>) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) messages[i] = messages[i].copy(reactions = r)
        val p = pinned
        if (p != null && p.id == id) pinned = p.copy(reactions = r)
    }

    private fun applyReaction(o: JSONObject) {
        val src = o.optJSONObject("message") ?: o
        val id = src.str("id")
        if (id.isNotEmpty()) replaceReactions(id, CoWatch.parseReactions(src.optJSONObject("reactions")))
    }

    // ------------------------------------------------------------ members (host)
    fun reloadMembers() {
        if (live) return
        scope.launch {
            try {
                members = sortMembers(CoWatch.members(code))
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                Log.w(tag, "members: $e")
            }
        }
    }

    fun memberAction(m: CwMember, action: String) {
        scope.launch {
            try {
                when (action) {
                    "mod" -> CoWatch.setRole(code, m.userId, "mod")
                    "viewer" -> CoWatch.setRole(code, m.userId, "viewer")
                    "host" -> CoWatch.transferHost(code, m.userId)
                    "kick" -> CoWatch.kick(code, m.userId)
                }
                say(
                    when (action) {
                        "mod" -> "${m.name} — модератор"
                        "viewer" -> "${m.name} больше не модератор"
                        "host" -> "Хост комнаты теперь ${m.name}"
                        else -> "${m.name} удалён из комнаты"
                    }
                )
                members = sortMembers(CoWatch.members(code))
                if (action == "host") refreshState()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                say(CoWatch.message(e))
            }
        }
    }

    /** A remote key press: reported to the site as activity ("ia" of the watch events) and resets the idle check. */
    fun interaction() {
        watch?.interaction()
    }

    /** "Я смотрю" in the "Вы ещё смотрите?" dialog: watch time is credited again. */
    fun presenceContinue() {
        presenceAsk = false
        watch?.resolvePresence(true)
    }

    /** Leaves the room (or closes it for everybody). Runs outside the activity scope. */
    fun leave(close: Boolean) {
        stopLink()
        if (live || phase == Phase.Failed || phase == Phase.Joining) return
        val c = code
        BgScope.launch {
            try {
                if (close) CoWatch.close(c) else CoWatch.leave(c)
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                Log.w(tag, "leave: $e")
            }
        }
    }
}
