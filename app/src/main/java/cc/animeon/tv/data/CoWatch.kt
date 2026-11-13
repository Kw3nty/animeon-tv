package cc.animeon.tv.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

// ---------------------------------------------------------------- models (watch together = "cowatch" on the site)
data class CwSettings(
    val controlPolicy: String = "host", // host | mods | everyone
    val votePolicy: String = "mods",
    val autoNext: Boolean = true,
    val allowReactions: Boolean = true,
    val chatSlowSeconds: Int = 0,
    val spoilerGuard: Boolean = true,
)

data class CwRoom(
    val id: String,
    val code: String,
    val title: String,
    val type: String, // public | private | premium
    val status: String, // live | paused | scheduled | ended
    val animeId: String,
    val animeTitle: String,
    val animeUrl: String,
    val poster: String,
    val screenshot: String,
    val episode: Int,
    val episodesTotal: Int,
    val episodesAvailable: List<Int>,
    val translation: String,
    val translationsAvailable: List<String>,
    val capacity: Int,
    val membersCount: Int,
    val viewersCount: Int,
    val hasPassword: Boolean,
    val hostId: String,
    val hostName: String,
    val hostAvatar: String,
    val hostPremium: Boolean,
    val isPlaying: Boolean,
    val scheduledStartAt: Long,
    val settings: CwSettings,
    val sampleAvatars: List<String>,
)

data class CwState(
    val epoch: Int,
    val seq: Int,
    val playing: Boolean,
    val positionMs: Long,
    val anchorAtMs: Long,
    val durationMs: Long,
    val animeId: String,
    val episode: Int,
    val translation: String,
    val updatedBy: String,
) {
    /** Where the room's video is at server time [now]. */
    fun target(now: Long): Long {
        val p = if (playing) positionMs + (now - anchorAtMs) else positionMs
        val c = p.coerceAtLeast(0)
        return if (durationMs > 0) minOf(c, durationMs) else c
    }
}

data class CwMe(val userId: String, val role: String, val canPlay: Boolean, val blockReason: String, val mutedUntil: Long)

data class CwMember(
    val userId: String,
    val name: String,
    val avatar: String,
    val role: String,
    val online: Boolean,
    val buffering: Boolean,
    val premium: Boolean,
    val level: Int,
    val joinedAt: Long,
)

data class CwMsg(
    val id: String,
    val authorId: String,
    val author: String,
    val avatar: String,
    val role: String,
    val body: String,
    val sticker: String,
    val spoiler: Boolean,
    val system: Boolean,
    val premium: Boolean,
    val createdAt: Long,
    /** emoji -> user ids who reacted */
    val reactions: Map<String, List<String>> = emptyMap(),
)

data class CwMedia(
    val epoch: Int,
    val url: String,
    val qualities: Map<Int, String>,
    val skips: List<SkipSeg>,
    val durationSec: Double,
    val linkDeadline: Long,
    /** playback session token for the watch statistics (when the room's /resolve gives one), its expiry (unix s) */
    val pst: String = "",
    val pstExp: Long = 0,
    /** the site asks "Вы ещё смотрите?" before it credits more watch time */
    val presenceRequired: Boolean = false,
)

data class LiveSlot(
    val slotId: String,
    val animeId: String,
    val animeTitle: String,
    val animeUrl: String,
    val poster: String,
    val screenshot: String,
    val episode: Int,
    val episodesTotal: Int,
    val translation: String,
    val durationSec: Int,
    val startedAt: Long, // ms
    val endsAt: Long, // ms
    val positionMs: Long,
    val serverTimeMs: Long,
)

data class LiveInfo(val slot: LiveSlot?, val next: LiveSlot?, val viewers: Int, val serverTimeMs: Long)

data class RoomsPage(val rooms: List<CwRoom>, val cursor: String, val totalLive: Int, val totalViewers: Int)

/** Room snapshot (GET room / SSE "connected" / join / create). */
class CwSnapshot(
    val room: CwRoom?,
    val state: CwState?,
    val me: CwMe?,
    val members: List<CwMember>?,
    val messages: List<CwMsg>?,
    val pinned: CwMsg?,
    val joinRequired: Boolean,
    val inviteUrl: String,
    val serverTimeMs: Long,
)

// ---------------------------------------------------------------- server clock
/** Offset between the device clock and the site's clock (TV clocks are often off by seconds). */
object ServerClock {
    @Volatile
    var offset = 0L
        private set
    private var bestRtt = Long.MAX_VALUE
    private var synced = false

    fun now(): Long = System.currentTimeMillis() + offset

    suspend fun sync(force: Boolean = false) {
        if (synced && !force) return
        if (force) bestRtt = Long.MAX_VALUE
        repeat(3) {
            try {
                val t0 = System.currentTimeMillis()
                val o = Net.getObj("/api/cowatch/time")
                val t1 = System.currentTimeMillis()
                val srv = o.optLong("server_time_ms")
                val rtt = t1 - t0
                if (srv > 0 && rtt < bestRtt) {
                    bestRtt = rtt
                    offset = srv - (t0 + t1) / 2
                    synced = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                Log.w("AnimeOnCw", "time: $e")
            }
        }
        Log.i("AnimeOnCw", "clock offset=$offset rtt=$bestRtt")
    }

    /** An event stamped [serverMs] cannot arrive before it was sent: raises a too small offset. */
    fun ingest(serverMs: Long) {
        if (serverMs <= 0) return
        val lower = serverMs - System.currentTimeMillis()
        if (!synced) {
            offset = lower; synced = true
        } else if (lower > offset + 30) offset = lower
    }
}

// ---------------------------------------------------------------- API
object CoWatch {
    private const val TAG = "AnimeOnCw"
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun room(code: String, tail: String = "") = "/api/cowatch/rooms/${enc(code)}$tail"

    /** Site error code of a failed request ("room_full", "stale_seq", ...). */
    fun errCode(e: Throwable): String = (e as? ApiException)?.let { a ->
        try {
            JSONObject(a.body).optString("error")
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
            ""
        }.ifEmpty { a.message ?: "" }
    } ?: ""

    fun errState(e: Throwable): CwState? = (e as? ApiException)?.let {
        try {
            JSONObject(it.body).optJSONObject("state")?.let { s -> parseState(s) }
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
            null
        }
    }

    fun retryAfterMs(e: Throwable): Long = (e as? ApiException)?.let {
        try {
            val o = JSONObject(it.body)
            o.optLong("retry_after_ms").takeIf { v -> v > 0 } ?: (o.optDouble("retry_after", 0.0) * 1000).toLong()
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
            0L
        }
    } ?: 0L

    /** User-facing text for a failed request (texts of the site). */
    fun message(e: Throwable): String {
        val code = errCode(e)
        MESSAGES[code]?.let { return it }
        val http = (e as? ApiException)?.code ?: 0
        return when {
            http == 401 -> "Нужно войти в аккаунт."
            http == 403 -> "Для этого действия не хватает прав."
            http == 404 -> "Комната не найдена. Возможно, её уже закрыли."
            http == 429 -> "Слишком много запросов. Подождите немного и повторите."
            http >= 500 -> "Сервер сейчас не отвечает. Попробуйте через минуту."
            e is java.io.IOException -> "Похоже, пропала связь. Проверьте интернет."
            code.isNotEmpty() && code.any { it in 'а'..'я' || it in 'А'..'Я' } -> code
            else -> "Не удалось выполнить действие. Попробуйте ещё раз."
        }
    }

    suspend fun rooms(filter: String = "all", cursor: String = "", limit: Int = 24): RoomsPage {
        val qs = "filter=${enc(filter)}&limit=$limit" + if (cursor.isNotEmpty()) "&cursor=${enc(cursor)}" else ""
        val o = Net.getObj("/api/cowatch/rooms?$qs")
        return RoomsPage(o.optJSONArray("rooms").objects().map { parseRoom(it) }, o.str("next_cursor"), o.int("total_live"), o.int("total_viewers"))
    }

    suspend fun snapshot(code: String): CwSnapshot = parseSnapshot(Net.getObj(room(code)))

    suspend fun join(code: String, invite: String?, password: String?): CwSnapshot {
        val b = JSONObject()
        if (!invite.isNullOrBlank()) b.put("invite_code", invite.trim())
        if (!password.isNullOrBlank()) b.put("password", password)
        return parseSnapshot(Net.send(room(code, "/join"), b))
    }

    suspend fun leave(code: String) {
        Net.send(room(code, "/leave"))
    }

    suspend fun close(code: String) {
        Net.send(room(code), null, "DELETE")
    }

    suspend fun state(code: String): CwState? = Net.getObj(room(code, "/state")).optJSONObject("state")?.let { parseState(it) }

    suspend fun create(
        title: String, type: String, animeId: String, episode: Int, translation: String, capacity: Int,
        controlPolicy: String, autoNext: Boolean, password: String? = null,
    ): CwSnapshot {
        val b = JSONObject()
            .put("title", title).put("type", type).put("anime_id", animeId).put("episode", episode)
            .put("capacity", capacity).put("control_policy", controlPolicy).put("vote_policy", "mods")
            .put("host_only_control", controlPolicy != "everyone").put("chat_slow_seconds", 0)
            .put("auto_next", autoNext).put("spoiler_guard", true).put("allow_reactions", true)
            .put("scheduled_start_at", JSONObject.NULL)
        if (translation.isNotEmpty()) b.put("translation", translation)
        if (!password.isNullOrBlank()) b.put("password", password)
        return parseSnapshot(Net.send("/api/cowatch/rooms", b))
    }

    /** PLAY / PAUSE / SEEK / NEXT_EP / PREV_EP / LOAD. Returns the authoritative state. */
    suspend fun control(code: String, body: JSONObject): CwState? {
        val o = Net.send(room(code, "/control"), body)
        ServerClock.ingest(o.optLong("server_time_ms"))
        return o.optJSONObject("state")?.let { parseState(it) }
    }

    suspend fun presence(code: String, driftMs: Long, buffering: Boolean, positionMs: Long) {
        Net.send(room(code, "/presence"), JSONObject().put("drift_ms", driftMs).put("buffering", buffering).put("position_ms", positionMs))
    }

    suspend fun resolve(code: String, epoch: Int, fresh: Boolean = false): CwMedia {
        val b = JSONObject().put("epoch", epoch).put("fp_hash", Prefs.fp)
        if (fresh) b.put("fresh", true)
        val o = try {
            Net.send(room(code, "/resolve"), b)
        } catch (e: ApiException) {
            if (errCode(e) != "fingerprint_unknown") throw e
            registerFp()
            Net.send(room(code, "/resolve"), b)
        }
        return parseMedia(o, epoch)
    }

    suspend fun registerFp() {
        try {
            Net.send("/api/playback/register-fp", JSONObject().put("fp_hash", Prefs.fp))
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            Log.w(TAG, "register-fp: $e")
        }
    }

    suspend fun invite(code: String): String = Net.getObj(room(code, "/invite")).optJSONObject("invite")?.str("url") ?: ""

    suspend fun sendMessage(code: String, body: String, timecodeMs: Long, sticker: String = ""): CwMsg? =
        Net.send(
            room(code, "/messages"),
            JSONObject().put("body", body).put("timecode_ms", timecodeMs).apply { if (sticker.isNotEmpty()) put("sticker_id", sticker) },
        ).optJSONObject("message")?.let { parseMsg(it) }

    /** toggles [emoji] on a room chat message; returns the new reaction map when the server sends it */
    suspend fun toggleReaction(code: String, msgId: String, emoji: String): Map<String, List<String>>? {
        val o = Net.send(room(code, "/messages/${enc(msgId)}/reactions"), JSONObject().put("emoji", emoji))
        val r = o.optJSONObject("message")?.optJSONObject("reactions") ?: o.optJSONObject("reactions")
        return r?.let { parseReactions(it) } ?: if (o.optJSONObject("message") != null) emptyMap() else null
    }

    /** sticker packs known to the app, with the server's access flags */
    suspend fun stickerPacks(): List<StickerPack> =
        Net.getObj("/api/stickers/packs").optJSONArray("packs").objects().mapNotNull { p ->
            val id = p.str("id")
            val k = Stickers.pack(id) ?: return@mapNotNull null
            val n = p.optInt("count", k.count).let { if (it <= 0) k.count else it.coerceAtMost(k.count) }
            StickerPack(id, p.str("name").ifEmpty { k.name }, n, p.optBoolean("has_access", false))
        }

    suspend fun members(code: String): List<CwMember> =
        Net.getObj(room(code, "/members") + "?limit=100").optJSONArray("members").objects().map { parseMember(it) }

    suspend fun setRole(code: String, userId: String, role: String) {
        Net.send(room(code, "/members/${enc(userId)}/role"), JSONObject().put("role", role))
    }

    suspend fun transferHost(code: String, userId: String) {
        Net.send(room(code, "/members/${enc(userId)}/host"))
    }

    suspend fun kick(code: String, userId: String) {
        Net.send(room(code, "/members/${enc(userId)}/kick"))
    }

    // ---------------- main live channel ("Эфир")
    suspend fun live(): LiveInfo {
        val o = Net.getObj("/api/cowatch/live")
        val srv = o.optLong("server_time_ms")
        ServerClock.ingest(srv)
        return LiveInfo(o.optJSONObject("slot")?.let { parseSlot(it, srv) }, o.optJSONObject("next_slot")?.let { parseSlot(it, srv) }, o.int("viewers"), srv)
    }

    /** Returns the stream of the current live slot and where it is right now. */
    suspend fun liveResolve(slotId: String): Pair<CwMedia, LiveSlot?> {
        val b = JSONObject().put("slot_id", slotId)
        val o = try {
            Net.send("/api/cowatch/live/resolve", b)
        } catch (e: ApiException) {
            if (errCode(e) != "fingerprint_unknown") throw e
            registerFp()
            Net.send("/api/cowatch/live/resolve", b)
        }
        val srv = o.optLong("server_time_ms")
        ServerClock.ingest(srv)
        return parseMedia(o, 0) to (if (o.has("slot_id")) parseSlot(o, srv) else null)
    }

    suspend fun liveMessages(limit: Int = 40): List<CwMsg> =
        Net.getObj("/api/cowatch/live/messages?limit=$limit").optJSONArray("messages").objects().map { parseMsg(it) }

    suspend fun sendLiveMessage(body: String, sticker: String = ""): CwMsg? =
        Net.send(
            "/api/cowatch/live/messages",
            JSONObject().put("body", body).put("is_spoiler", false).apply { if (sticker.isNotEmpty()) put("sticker_id", sticker) },
        )
            .optJSONObject("message")?.let { parseMsg(it) }

    // ---------------- parsing
    private fun ints(a: JSONArray?): List<Int> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.opt(it)?.toString()?.toDoubleOrNull()?.toInt() }

    fun parseRoom(o: JSONObject): CwRoom {
        val s = o.optJSONObject("settings") ?: JSONObject()
        val policy = s.str("control_policy").ifEmpty { if (s.optBoolean("host_only_control", true)) "mods" else "everyone" }
        return CwRoom(
            id = o.str("id"), code = o.str("code"), title = o.str("title"), type = o.str("type"), status = o.str("status"),
            animeId = o.str("anime_id"), animeTitle = o.str("anime_title"), animeUrl = o.str("anime_url"),
            poster = Net.abs(o.str("anime_poster")), screenshot = Net.abs(o.str("episode_screenshot")),
            episode = o.int("episode"), episodesTotal = o.int("episodes_total"), episodesAvailable = ints(o.optJSONArray("episodes_available")),
            translation = o.str("translation"), translationsAvailable = strList(o.optJSONArray("translations_available")),
            capacity = o.int("capacity"), membersCount = o.int("members_count"), viewersCount = o.int("viewers_count"),
            hasPassword = o.bool("has_password"), hostId = o.str("host_id"), hostName = o.str("host_username"),
            hostAvatar = Net.abs(o.str("host_avatar")), hostPremium = o.bool("host_is_premium"), isPlaying = o.bool("is_playing"),
            scheduledStartAt = o.optLong("scheduled_start_at", 0L),
            settings = CwSettings(
                controlPolicy = policy, votePolicy = s.str("vote_policy").ifEmpty { "mods" },
                autoNext = s.optBoolean("auto_next", true), allowReactions = s.optBoolean("allow_reactions", true),
                chatSlowSeconds = s.int("chat_slow_seconds"), spoilerGuard = s.optBoolean("spoiler_guard", true),
            ),
            sampleAvatars = o.optJSONArray("member_sample").objects().map { Net.abs(it.str("avatar")) },
        )
    }

    /** Merges a partial room object (list entries and patches miss some fields) into the known one. */
    fun mergeRoom(old: CwRoom?, n: CwRoom): CwRoom {
        if (old == null) return n
        val sameAnime = n.animeId.isEmpty() || n.animeId == old.animeId
        return n.copy(
            episodesAvailable = if (n.episodesAvailable.isEmpty() && sameAnime) old.episodesAvailable else n.episodesAvailable,
            translationsAvailable = if (n.translationsAvailable.isEmpty() && sameAnime) old.translationsAvailable else n.translationsAvailable,
            episodesTotal = if (n.episodesTotal == 0 && sameAnime) old.episodesTotal else n.episodesTotal,
        )
    }

    fun parseState(o: JSONObject) = CwState(
        epoch = o.int("epoch"), seq = o.int("seq"), playing = o.bool("playing"), positionMs = o.optLong("position_ms"),
        anchorAtMs = o.optLong("anchor_at_ms"), durationMs = o.optLong("duration_ms"), animeId = o.str("anime_id"),
        episode = o.int("episode"), translation = o.str("translation"), updatedBy = o.str("updated_by"),
    )

    fun parseMe(o: JSONObject) = CwMe(
        o.str("user_id"), o.str("role").ifEmpty { "viewer" }, o.optBoolean("can_play", true), o.str("block_reason"),
        o.optLong("muted_until", 0L),
    )

    fun parseMember(o: JSONObject) = CwMember(
        userId = o.str("user_id"), name = o.str("username"), avatar = Net.abs(o.str("avatar")), role = o.str("role").ifEmpty { "viewer" },
        online = o.bool("online"), buffering = o.bool("buffering"), premium = o.bool("is_premium"), level = o.int("level"),
        joinedAt = o.optLong("joined_at"),
    )

    fun parseMsg(o: JSONObject) = CwMsg(
        id = o.str("id"), authorId = o.str("author_id"), author = o.str("author_username"), avatar = Net.abs(o.str("author_avatar")),
        role = o.str("author_role"), body = o.str("body"), sticker = o.str("sticker_id"), spoiler = o.bool("is_spoiler"),
        system = o.bool("system"), premium = o.bool("author_is_premium"), createdAt = o.optLong("created_at"),
        reactions = parseReactions(o.optJSONObject("reactions")),
    )

    fun parseReactions(o: JSONObject?): Map<String, List<String>> {
        if (o == null) return emptyMap()
        val r = LinkedHashMap<String, List<String>>()
        for (k in o.keys()) {
            val a = o.optJSONArray(k)
            val users = if (a != null) (0 until a.length()).map { a.optString(it) } else List(o.optInt(k).coerceIn(0, 999)) { "" }
            if (users.isNotEmpty()) r[k] = users
        }
        return r
    }

    fun parseSnapshot(o: JSONObject): CwSnapshot {
        val srv = o.optLong("server_time_ms")
        ServerClock.ingest(srv)
        return CwSnapshot(
            room = o.optJSONObject("room")?.let { parseRoom(it) },
            state = o.optJSONObject("state")?.let { parseState(it) },
            me = o.optJSONObject("me")?.let { parseMe(it) },
            members = o.optJSONArray("members")?.objects()?.map { parseMember(it) },
            messages = o.optJSONArray("messages")?.objects()?.map { parseMsg(it) },
            pinned = o.optJSONObject("pinned")?.let { parseMsg(it) },
            joinRequired = o.bool("join_required"),
            inviteUrl = o.optJSONObject("invite")?.str("url") ?: "",
            serverTimeMs = srv,
        )
    }

    private fun parseMedia(o: JSONObject, epoch: Int): CwMedia {
        val q = sortedMapOf<Int, String>()
        o.optJSONObject("hls_qualities")?.let { m ->
            for (k in m.keys()) {
                val h = k.toIntOrNull() ?: continue
                val u = m.str(k)
                if (u.isNotEmpty()) q[h] = Net.abs(u)
            }
        }
        val url = Net.abs(o.str("hls_url"))
        if (url.isEmpty() && q.isEmpty()) throw ApiException(404, "stream_not_available", "{\"error\":\"stream_not_available\"}")
        val skips = o.optJSONObject("segments")?.optJSONArray("skip").objects().mapNotNull {
            val s = it.num("start")
            val e = it.num("end")
            if (e > s) SkipSeg(s, e, "") else null
        }.sortedBy { it.start }
        val dur = o.num("episode_duration").takeIf { it > 0 } ?: o.num("duration_sec")
        // the site sends op/ed segments without a type: the first one near the start is the opening
        val typed = skips.mapIndexed { i, s ->
            val t = when {
                dur > 0 && s.end >= dur - 30 -> "ed"
                i == 0 && s.start < dur * 0.4 -> "op"
                else -> "ed"
            }
            s.copy(type = t)
        }
        return CwMedia(
            o.int("epoch").takeIf { it > 0 } ?: epoch, url.ifEmpty { q.values.last() }, q, typed, dur, o.optLong("link_deadline_unix") * 1000,
            pst = o.str("pst"), pstExp = o.optLong("pst_exp", o.optLong("exp")), presenceRequired = o.bool("presence_required"),
        )
    }

    private fun parseSlot(o: JSONObject, srv: Long) = LiveSlot(
        slotId = o.str("slot_id"), animeId = o.str("anime_id"), animeTitle = o.str("anime_title"), animeUrl = o.str("anime_url"),
        poster = Net.abs(o.str("anime_poster")),
        screenshot = Net.abs(o.str("episode_screenshot").ifEmpty { o.optJSONArray("episode_screenshots")?.optString(0) ?: "" }),
        episode = o.int("episode"), episodesTotal = o.int("episodes_total"), translation = o.str("translation"),
        durationSec = o.int("duration_sec"), startedAt = o.optLong("started_at_unix") * 1000, endsAt = o.optLong("ends_at_unix") * 1000,
        positionMs = o.optLong("position_ms"), serverTimeMs = o.optLong("server_time_ms").takeIf { it > 0 } ?: srv,
    )

    fun roleLabel(r: String) = when (r) {
        "host" -> "Хост"
        "mod" -> "Модератор"
        else -> ""
    }

    /** Whether [role] may use the remote under [policy] (same rule as the site). */
    fun canControl(role: String?, policy: String): Boolean = when (role) {
        "host" -> true
        "mod" -> policy != "host"
        "viewer" -> policy == "everyone"
        else -> false
    }

    fun policyLabel(p: String) = when (p) {
        "host" -> "Только хост"
        "mods" -> "Хост и модераторы"
        else -> "Все участники"
    }

    fun typeLabel(t: String) = when (t) {
        "public" -> "Открытая"
        "premium" -> "Premium-зал"
        else -> "По приглашению"
    }

    private val MESSAGES = mapOf(
        "room_not_found" to "Комната не найдена. Возможно, её уже закрыли.",
        "room_ended" to "Комната закрыта — просмотр в ней завершён.",
        "room_full" to "В комнате нет свободных мест.",
        "room_limit_reached" to "У вас открыто максимум комнат. Закройте одну из своих, чтобы создать новую.",
        "premium_required" to "Эта комната только для Premium-подписчиков.",
        "level_too_low" to "Ваш уровень пока слишком низкий для этого действия.",
        "banned" to "Вас заблокировали в этой комнате.",
        "banned_from_room" to "Вас заблокировали в этой комнате.",
        "geo_blocked" to "Это аниме недоступно в вашем регионе. Смотреть не получится, но чат остаётся с вами.",
        "invalid_code" to "Неверный код комнаты — проверьте его.",
        "bad_room_code" to "Неверный код комнаты — проверьте его.",
        "password_required" to "Комната закрыта паролем. Спросите его у того, кто вас позвал.",
        "password_invalid" to "Пароль не подошёл. Регистр и раскладка важны.",
        "bad_password" to "Пароль комнаты — от 4 до 64 символов.",
        "invite_required" to "Комната по приглашению: нужен код приглашения от хоста.",
        "invite_invalid" to "Код приглашения больше не действует — хост обновил его. Попросите новый.",
        "invite_expired" to "Срок действия приглашения истёк. Попросите у хоста новое.",
        "chat_muted" to "Вам временно запретили писать в этой комнате.",
        "reactions_limit" to "На это сообщение больше реакций не поместится.",
        "sticker_invalid" to "Этот стикер недоступен.",
        "sticker_locked" to "Этот набор стикеров доступен с Premium.",
        "chat_slow_mode" to "В комнате включён медленный режим — подождите перед следующим сообщением.",
        "chat_flood" to "Слишком много сообщений подряд — подождите немного.",
        "chat_duplicate" to "Такое сообщение уже отправлено.",
        "chat_unavailable" to "Чат сейчас недоступен.",
        "stale_seq" to "Состояние комнаты уже изменилось — подтягиваем актуальное.",
        "media_not_selected" to "Хост ещё не выбрал, что смотреть. Как только выберет — плеер запустится сам.",
        "control_busy" to "Кто-то управляет плеером прямо сейчас. Повторите через мгновение.",
        "host_only_control" to "Плеером управляет хост комнаты.",
        "epoch_debounce" to "Серию только что меняли. Подождите пару секунд.",
        "not_member" to "Сначала войдите в комнату.",
        "not_a_member" to "Сначала войдите в комнату.",
        "forbidden" to "Для этого действия не хватает прав.",
        "forbidden_role" to "Для этого действия нужна роль, которую выдаёт хост.",
        "mods_limit" to "Больше модераторов в эту комнату добавить нельзя.",
        "cannot_moderate_self" to "К себе это действие применить нельзя.",
        "cannot_moderate_host" to "Хоста комнаты модерировать нельзя.",
        "cannot_moderate_peer" to "Модератор не может применить это к другому модератору.",
        "slot_mismatch" to "В эфире уже другая серия — обновляем плеер.",
        "live_disabled" to "Главный эфир сейчас выключен. Заходите позже.",
        "rooms_disabled" to "Комнаты совместного просмотра сейчас отключены. Загляните позже.",
        "stream_not_available" to "Для этой серии нет доступной озвучки. Попробуйте другую серию или озвучку.",
        "kodik_api_error" to "Источник видео сейчас не отвечает. Попробуйте через пару минут.",
        "cowatch_unavailable" to "Совместный просмотр временно недоступен. Попробуйте через минуту.",
        "cowatch_error" to "Что-то пошло не так на стороне сайта. Попробуйте позже.",
        "too_many_requests" to "Слишком много запросов. Подождите немного и повторите.",
        "fingerprint_unknown" to "Не удалось подтвердить устройство. Попробуйте ещё раз.",
        "unauthorized" to "Нужно войти в аккаунт.",
        "not_authenticated" to "Нужно войти в аккаунт.",
        "auth_required" to "Нужно войти в аккаунт.",
        "anime_not_playable" to "Это аниме сейчас недоступно для совместного просмотра.",
        "no_such_episode" to "Такой серии у этого тайтла нет.",
        "translation_not_available" to "Эта озвучка для выбранной серии недоступна.",
        "empty_message" to "Сообщение пустое.",
        "message_too_long" to "Сообщение длиннее 500 символов — сократите.",
        "profanity_rejected" to "Сообщение не прошло фильтр — переформулируйте без грубостей.",
        "low_effort" to "Слишком однообразное сообщение. Напишите что-нибудь содержательнее.",
        "referral_blocked" to "Ссылки-приглашения и реферальные коды в чате запрещены.",
        "bad_title" to "Название комнаты — от 3 до 60 символов.",
        "bad_room_type" to "Такой тип комнаты недоступен.",
        "bad_capacity" to "Такая вместимость недоступна — выберите меньше мест.",
        "bad_command" to "Эта команда плееру недоступна.",
        "bad_anime_id" to "Не удалось определить аниме — выберите тайтл заново.",
    )
}

// ---------------------------------------------------------------- server-sent events
/**
 * Live connection to a room (or the main live channel): reads `event:` / `data:` frames and reconnects with a
 * backoff. [onEvent] runs on the main thread, in order.
 */
class SseConnection(
    private val path: String,
    private val onEvent: (String, JSONObject) -> Unit,
    private val onLink: (Boolean, Int) -> Unit,
    private val onFatal: (Exception) -> Unit,
) {
    private var job: Job? = null
    @Volatile
    private var call: okhttp3.Call? = null
    private val backoff = longArrayOf(1000, 2000, 4000, 8000, 15000, 30000)

    val running get() = job?.isActive == true

    fun start(scope: CoroutineScope) {
        if (running) return
        job = scope.launch(Dispatchers.IO) {
            var attempt = 0
            while (isActive) {
                try {
                    val c = Net.sseCall(path)
                    call = c
                    c.execute().use { r ->
                        if (!r.isSuccessful) throw ApiException(r.code, "HTTP ${r.code}", r.body?.string() ?: "")
                        val src = r.body?.source() ?: throw java.io.IOException("no body")
                        attempt = 0
                        withContext(Dispatchers.Main) { onLink(true, 0) }
                        var ev = "message"
                        val data = StringBuilder()
                        while (isActive) {
                            val line = src.readUtf8Line() ?: break
                            when {
                                line.isEmpty() -> {
                                    if (data.isNotEmpty()) {
                                        val o = try {
                                            JSONObject(data.toString())
                                        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
                                            null
                                        }
                                        val name = ev
                                        if (o != null) {
                                            ServerClock.ingest(o.optLong("server_time_ms"))
                                            withContext(Dispatchers.Main) { onEvent(name, o) }
                                        }
                                    }
                                    ev = "message"
                                    data.setLength(0)
                                }
                                line.startsWith("event:") -> ev = line.substring(6).trim()
                                line.startsWith("data:") -> {
                                    if (data.isNotEmpty()) data.append('\n')
                                    data.append(line.substring(5).trimStart())
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                    if (!isActive) break
                    val code = (e as? ApiException)?.code ?: 0
                    Log.w("AnimeOnCw", "sse $path: $e")
                    if (code == 401 || code == 403 || code == 404 || code == 410) {
                        withContext(Dispatchers.Main) { onFatal(e) }
                        break
                    }
                }
                if (!isActive) break
                attempt++
                withContext(Dispatchers.Main) { onLink(false, attempt) }
                delay(backoff[minOf(attempt - 1, backoff.size - 1)])
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        try {
            call?.cancel()
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
        }
        call = null
    }
}

data class StickerPack(val id: String, val name: String, val count: Int, val hasAccess: Boolean) {
    val ids: List<String> get() = (1..count).map { "$id:$it" }
}

/** Mirrors the site's sticker registry (pack id, count, file extension). Sticker id format: "pack:n". */
object Stickers {
    data class Known(val id: String, val name: String, val count: Int, val ext: String)

    private val KNOWN = listOf(
        Known("animeon_cat", "Кот AnimeOn", 12, "svg"),
        Known("halloween", "Хэллоуин", 12, "webp"),
    ).associateBy { it.id }

    fun pack(id: String): Known? = KNOWN[id]

    fun url(id: String): String? {
        if (id.isEmpty()) return null
        val pack = id.substringBefore(':')
        val n = id.substringAfter(':', "").toIntOrNull() ?: return null
        if (pack.isEmpty()) return null
        val k = KNOWN[pack]
        if (k != null && (n < 1 || n > k.count)) return null
        return Net.abs("/stickers/$pack/${pack}_$n.${k?.ext ?: "webp"}")
    }

    /** the site falls back to the base pack for Premium users when the pack list can't be loaded */
    val fallback = listOf(StickerPack("animeon_cat", "Кот AnimeOn", 12, true))

    val REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🔥", "👏", "🎉")
}

