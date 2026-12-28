package cc.animeon.tv.data

import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object Repo {
    private const val TAG = "AnimeOnRepo"
    private val detailsCache by lazy { LruCache<String, Details>(40) }
    private var homeCache: HomeData? = null
    fun clearMirrorCaches() {
        homeCache = null
        genresCache = null
        detailsCache.evictAll()
    }
    private var homeTime = 0L
    private var genresCache: List<String>? = null

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---------------- home ----------------
    suspend fun home(force: Boolean = false): HomeData {
        val cached = homeCache
        if (!force && cached != null && System.currentTimeMillis() - homeTime < 10 * 60_000) return cached
        var data: HomeData? = null
        try {
            val html = Net.html("/")
            data = withContext(Dispatchers.Default) { parseHomeHtml(html) }
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            Log.w(TAG, "home html failed: $e")
        }
        if (data == null || data.sections.isEmpty()) {
            data = HomeData(data?.hero ?: emptyList(), fallbackSections())
        }
        if (data.hero.isEmpty() && data.sections.isEmpty()) {
            throw IllegalStateException("Нет ответа от каталога. Проверьте подключение или выберите зеркало в профиле.")
        }
        homeCache = data
        homeTime = System.currentTimeMillis()
        return data
    }

    private suspend fun fallbackSections(): List<HomeSection> = coroutineScope {
        val defs = listOf(
            "Онгоинги" to CatalogQuery(sort = "votes", status = "ongoing"),
            "Новые серии" to CatalogQuery(sort = "updated", status = "ongoing"),
            "Популярное за все время" to CatalogQuery(sort = "votes"),
            "Топ-100 AnimeOn" to CatalogQuery(sort = "rating"),
        )
        defs.map { (t, q) -> async { cc.animeon.tv.data.attempt { HomeSection(t, catalog(q, 1, 20).items, q) }.getOrNull() } }
            .mapNotNull { it.await() }.filter { it.items.isNotEmpty() }
    }

    private val pushRe = Regex("""self\.__next_f\.push\((\[1,".*?"])\)</script>""", RegexOption.DOT_MATCHES_ALL)

    fun parseHomeHtml(html: String): HomeData {
        val sb = StringBuilder()
        for (m in pushRe.findAll(html)) {
            try {
                sb.append(JSONArray(m.groupValues[1]).getString(1))
            } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
            }
        }
        val t = sb.toString()
        val hero = mutableListOf<HeroSlide>()
        val hi = t.indexOf("\"initialSlides\":[")
        if (hi >= 0) {
            val start = hi + "\"initialSlides\":".length
            jsonEnd(t, start)?.let { end ->
                try {
                    JSONArray(t.substring(start, end)).objects().forEach { s ->
                        val ad = s.optJSONObject("anime_data") ?: return@forEach
                        val a0 = parseAnime(ad)
                        val a = a0.copy(
                            id = a0.id.ifEmpty { s.str("anime_id") },
                            slug = a0.slug.ifEmpty { s.str("anime_url") },
                            title = a0.title.ifEmpty { s.str("anime_title") },
                        )
                        if (a.key.isEmpty()) return@forEach
                        hero.add(
                            HeroSlide(
                                anime = a,
                                title = s.str("title").ifEmpty { a.title },
                                description = s.str("description").ifEmpty { a.description },
                                image = Net.abs(s.str("bg_image_url")).ifEmpty { a.backdrop }.ifEmpty { a.poster },
                                video = Net.abs(s.str("bg_video_url")),
                                button = s.str("button_text").ifEmpty { "Смотреть" },
                            )
                        )
                    }
                } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                    Log.w(TAG, "hero parse: $e")
                }
            }
        }
        val sections = mutableListOf<HomeSection>()
        val seen = HashSet<String>()
        var idx = t.indexOf("{\"title\":\"")
        while (idx >= 0) {
            val end = jsonEnd(t, idx)
            if (end != null) {
                try {
                    val o = JSONObject(t.substring(idx, end))
                    val items = o.optJSONArray("items")
                    val title = o.str("title")
                    if (items != null && items.length() > 0 && title.isNotEmpty() && seen.add(title)) {
                        val list = items.objects().map { parseAnime(it) }.filter { it.key.isNotEmpty() }
                        if (list.isNotEmpty()) {
                            val link = o.str("viewAllLink")
                            sections.add(HomeSection(title, list, if (link.contains("catalog")) CatalogQuery.fromLink(link) else null))
                        }
                    }
                } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
                }
            }
            idx = t.indexOf("{\"title\":\"", idx + 10)
        }
        return HomeData(hero, sections)
    }

    /** Returns the end index (exclusive) of the JSON value starting at [start]. */
    private fun jsonEnd(t: String, start: Int): Int? {
        var depth = 0
        var inStr = false
        var esc = false
        var i = start
        while (i < t.length) {
            val c = t[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{', '[' -> depth++
                    '}', ']' -> {
                        depth--
                        if (depth == 0) return i + 1
                    }
                }
            }
            i++
        }
        return null
    }

    // ---------------- catalog ----------------
    suspend fun catalog(q: CatalogQuery, page: Int, limit: Int = 30): Page<Anime> {
        val qs = (q.params() + listOf("page" to page.toString(), "limit" to limit.toString()))
            .joinToString("&") { "${it.first}=${enc(it.second)}" }
        val o = Net.getObj("/api/anime?$qs")
        val items = o.optJSONArray("items").objects().map { parseAnime(it) }.filter { it.key.isNotEmpty() }
        return Page(items, o.int("page").coerceAtLeast(page), o.int("total_pages"), o.int("total_count"))
    }

    suspend fun genres(): List<String> {
        genresCache?.let { return it }
        val o = Net.getObj("/api/anime/filters")
        val g = strList(o.opt("genres"))
        genresCache = g
        return g
    }

    // ---------------- details ----------------
    fun cachedDetails(key: String): Details? = detailsCache.get(key)

    suspend fun details(key: String, force: Boolean = false): Details {
        if (!force) detailsCache.get(key)?.let { return it }
        val o = Net.getObj("/api/anime/${enc(key)}")
        val d = withContext(Dispatchers.Default) { parseDetails(o) }
        detailsCache.put(key, d)
        if (d.anime.slug.isNotEmpty()) detailsCache.put(d.anime.slug, d)
        if (d.anime.id.isNotEmpty()) detailsCache.put(d.anime.id, d)
        return d
    }

    suspend fun comments(animeId: String, page: Int = 1): Pair<List<Comment>, Int> {
        val o = Net.getObj("/api/comments?anime_id=${enc(animeId)}&page=$page&limit=20&sort=newest")
        return o.optJSONArray("comments").objects().map { parseComment(it) }.filter { it.body.isNotBlank() } to o.int("total")
    }

    // ---------------- schedule ----------------
    suspend fun schedule(): List<ScheduleItem> {
        val a = Net.get("/api/anime/schedule") as? JSONArray ?: JSONArray()
        // finished / stale entries come with an empty or past next_episode_at: keep only upcoming (and just aired)
        val since = System.currentTimeMillis() - 6 * 3600_000L
        return a.objects().map { o ->
            ScheduleItem(parseAnime(o), o.int("next_episode"), parseIso(o.str("next_episode_at")))
        }.filter { it.nextEpisode > 0 && it.nextAt > since }.sortedBy { it.nextAt }
    }

    fun parseIso(s: String): Long {
        if (s.isEmpty()) return 0
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            f.timeZone = TimeZone.getTimeZone("UTC")
            f.parse(s.take(19))?.time ?: 0
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            0
        }
    }

    // ---------------- user lists ----------------
    suspend fun watchlist(status: String): List<ListEntry> {
        val o = Net.getObj("/api/user/watchlist?status=${enc(status)}&page=1&limit=200")
        return o.optJSONArray("entries").objects().map { parseEntry(it) }
    }

    suspend fun counts(): Map<String, Int> {
        val o = Net.getObj("/api/user/watchlist/counts")
        return o.keys().asSequence().associateWith { o.int(it) }
    }

    suspend fun entry(animeId: String): ListEntry? {
        val o = Net.getObj("/api/user/watchlist/entry?anime_id=${enc(animeId)}")
        if (!o.bool("found")) return null
        return o.optJSONObject("entry")?.let { parseEntry(it) }
    }

    suspend fun setStatus(a: Anime, status: String) {
        Net.send(
            "/api/user/watchlist",
            JSONObject().put("anime_id", a.id).put("anime_url", a.slug).put("status", status)
                .put("anime_title", a.title).put("anime_poster", a.poster)
        )
        WatchMarks.set(a, status)
    }

    /** Removes the title from all lists: the site sends status "none" and answers {"deleted": true}. */
    suspend fun removeFromList(a: Anime) {
        Net.send(
            "/api/user/watchlist",
            JSONObject().put("anime_id", a.id).put("anime_url", a.slug).put("status", "none")
        )
        WatchMarks.set(a, null)
    }

    /**
     * Own score 1..10 (0 removes it). Like the site, a title that is not in the lists yet goes to "Просмотрено" first.
     * Returns the new AnimeOn average and number of votes (null when the site does not send them).
     */
    suspend fun rate(a: Anime, score: Int): Pair<Double, Int>? {
        val body = JSONObject().put("anime_id", a.id).put("score", score)
        val o = try {
            Net.send("/api/user/watchlist/score", body, "PATCH")
        } catch (e: ApiException) {
            if (e.code != 404 || score <= 0) throw e
            setStatus(a, "completed")
            Net.send("/api/user/watchlist/score", body, "PATCH")
        }
        val ar = o.optJSONObject("animeon_rating") ?: return null
        return ar.num("average") to ar.int("count")
    }

    suspend fun history(page: Int = 1): List<HistoryItem> {
        val o = Net.getObj("/api/user/history?page=$page")
        return o.optJSONArray("items").objects().map { parseHistory(it) }
    }

    suspend fun historyFor(animeId: String): HistoryItem? {
        val o = Net.getObj("/api/user/history/anime?anime_id=${enc(animeId)}")
        if (!o.bool("found")) return null
        return o.optJSONObject("item")?.let { parseHistory(it) }
    }

    suspend fun saveHistory(animeId: String, ep: Int, translation: String, watchSec: Long, posSec: Long, completed: Boolean) {
        Net.send(
            "/api/user/history",
            JSONObject().put("anime_id", animeId).put("episode_num", ep).put("translation", translation)
                .put("watch_seconds", watchSec).put("position_seconds", posSec).put("mark_episode_completed", completed)
        )
    }

    suspend fun saveProgress(animeId: String, ep: Int, translation: String) {
        Net.send(
            "/api/user/watchlist/progress",
            JSONObject().put("anime_id", animeId).put("episode_num", ep).put("translation", translation), "PUT"
        )
    }

    // ---------------- playback ----------------
    internal fun vodBody(animeId: String, ep: Int, voice: String, multi: Boolean) =
        JSONObject().put("anime_id", animeId).put("episode", ep).put("translation", voice)
            .put("fresh", false).put("multiaudio", multi)

    /**
     * /api/playback/resolve. The answer carries the playback session token (pst) bound to the device fingerprint
     * (X-Watch-FP): on 403 the site registers the fingerprint again and retries once - so does the app.
     */
    private suspend fun playbackResolve(animeId: String, ep: Int, voice: String, multi: Boolean): JSONObject =
        try {
            Net.send("/api/playback/resolve", vodBody(animeId, ep, voice, multi))
        } catch (e: ApiException) {
            if (e.code != 403 || !Session.loggedIn) throw e
            try {
                registerFp()
            } catch (e2: Exception) { cc.animeon.tv.data.rethrowCancel(e2)
                throw e
            }
            Net.send("/api/playback/resolve", vodBody(animeId, ep, voice, multi))
        }

    suspend fun resolveVod(animeId: String, ep: Int, voice: String, multi: Boolean = true): Stream =
        parseVod(playbackResolve(animeId, ep, voice, multi), Net::abs)

    internal fun parseVod(o: JSONObject, absolute: (String) -> String): Stream {
        val url = absolute(o.str("hls_url"))
        if (url.isEmpty()) throw ApiException(404, "Поток недоступен")
        return Stream(
            url = url,
            source = "vod",
            audio = o.optJSONArray("audio_tracks").objects().map {
                AudioTrack(it.int("index"), it.str("lang"), it.str("name").ifEmpty { it.str("translation") })
            },
            defaultAudio = if (o.has("default_audio_index")) o.int("default_audio_index") else -1,
            skips = parseSkips(o),
            duration = o.num("episode_duration"),
            pst = o.str("pst"),
            pstExp = o.num("exp").toLong(),
            presenceRequired = o.bool("presence_required"),
        )
    }

    /** Registers this device fingerprint (Prefs.fp, sent as X-Watch-FP with every API call) for playback tokens. */
    suspend fun registerFp() {
        Net.send("/api/playback/register-fp", JSONObject().put("fp_hash", Prefs.fp))
    }

    /**
     * A fresh playback session token for the watch statistics: /api/playback/refresh prolongs [old] by its token id,
     * otherwise a new /api/playback/resolve (the stream that is playing is kept). Returns pst to exp (unix seconds).
     */
    suspend fun freshPst(animeId: String, ep: Int, voice: String, old: String?): Pair<String, Long>? {
        val jti = old?.let { jwtClaim(it, "jti") }.orEmpty()
        if (jti.isNotEmpty()) {
            try {
                val o = Net.send("/api/playback/refresh", JSONObject().put("jti", jti))
                val p = o.str("pst")
                if (p.isNotEmpty()) return p to o.num("exp").toLong()
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e)
                Log.w(TAG, "pst refresh: $e")
            }
        }
        val o = playbackResolve(animeId, ep, voice, true)
        val p = o.str("pst")
        return if (p.isEmpty()) null else p to o.num("exp").toLong()
    }

    /** A claim of a JWT payload (no signature check: only used to address the token). */
    private fun jwtClaim(token: String, claim: String): String = try {
        val part = token.split('.').getOrNull(1) ?: ""
        val json = String(
            android.util.Base64.decode(part, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP),
            Charsets.UTF_8,
        )
        JSONObject(json).str(claim)
    } catch (e: Exception) {
        ""
    }

    /**
     * Watch statistics of the profile (time, titles, episodes), XP and quests: POST /api/analytics/watch-event.
     * /api/user/history only fills "История". Body and cadence: see player/WatchStats.
     */
    suspend fun watchEvent(body: JSONObject): JSONObject = Net.send("/api/analytics/watch-event", body)

    suspend fun resolveClassic(animeId: String, ep: Int, voice: String, link: String, fresh: Boolean = false): Stream {
        val o = Net.send(
            "/api/stream/resolve",
            JSONObject().put("link", link).put("fresh", fresh).put("anime_id", animeId).put("episode", ep).put("translation", voice)
        )
        val links = o.optJSONObject("links") ?: JSONObject()
        val q = sortedMapOf<Int, String>()
        for (k in links.keys()) {
            val h = k.toIntOrNull() ?: continue
            val src = links.optJSONObject(k)?.str("Src") ?: ""
            if (src.isNotEmpty()) q[h] = Net.abs(src)
        }
        if (q.isEmpty()) throw ApiException(404, "Поток недоступен")
        // the site passes Kodik's skip marks on without saying which is the opening and which the ending
        return Stream(url = q.getValue(pickQuality(q.keys)), source = "classic", qualities = q, skips = Kodik.named(parseSkips(o)))
    }

    private fun parseSkips(o: JSONObject): List<SkipSeg> =
        o.optJSONObject("segments")?.optJSONArray("skip").objects().mapNotNull {
            val s = it.num("start")
            val e = it.num("end")
            if (e > s) SkipSeg(s, e, it.str("type")) else null
        }

    // ---------------- auth ----------------
    suspend fun login(email: String, password: String) {
        Net.jar.clearForHost(Net.hostFor(Prefs.origin))
        Prefs.token = ""
        val o = Net.send("/api/auth/login", JSONObject().put("email", email).put("password", password))
        val tok = o.str("access_token")
        if (tok.isEmpty()) throw ApiException(401, "Не удалось войти")
        Prefs.token = tok
        Prefs.authMode = "password"
        afterLogin(o.optJSONObject("user"))
    }

    suspend fun pairCreate(): Pair<String, Long> {
        val o = Net.send("/api/tv/pair/create", JSONObject())
        return o.str("code") to o.num("exp").toLong()
    }

    /** Returns pairing status: pending / confirmed / expired / used. */
    suspend fun pairPoll(code: String): String {
        val o = Net.getObj("/api/tv/pair/poll?code=${enc(code)}")
        val st = o.str("status").ifEmpty { "pending" }
        if (st == "confirmed") {
            val tok = o.str("access_token")
            Prefs.token = tok
            Prefs.authMode = "tv"
            afterLogin(o.optJSONObject("user"))
        }
        return st
    }

    private suspend fun afterLogin(user: JSONObject?) {
        try {
            registerFp()
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            Log.w(TAG, "register-fp: $e")
        }
        val me = try { Net.getObj("/api/auth/me") } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e); user }
        Session.setUser(me ?: user ?: JSONObject())
        homeCache = null
    }

    /** Saves the favourite voices (site profile setting; the order is the priority) and reloads the profile. */
    suspend fun setFavVoices(names: List<String>) {
        val o = Net.send("/api/user/profile", JSONObject().put("preferred_translations", org.json.JSONArray(names)), "PATCH")
        val me = try { Net.getObj("/api/auth/me") } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e); null }
        if (me != null && me.length() > 0) Session.setUser(me)
        else {
            val u = try { JSONObject(Prefs.userJson) } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e); JSONObject() }
            u.put("preferred_translations", o.optJSONArray("preferred_translations") ?: org.json.JSONArray(names))
            u.remove("preferred_translations_effective")
            Session.setUser(u)
        }
    }

    suspend fun refreshMe() {
        if (!Session.loggedIn) return
        val origin = Prefs.origin
        try {
            val me = Net.getObj("/api/auth/me")
            if (Prefs.origin == origin && me.length() > 0) Session.setUser(me)
        } catch (e: ApiException) {
            // a 401 here means the refresh was already tried: a rejected refresh logs out by itself (Net.refreshBlocking),
            // a failed one (no network) keeps the session for the next attempt
            if (e.code == 401) Log.w("AnimeOnNet", "/me 401 after refresh")
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
        }
    }

    suspend fun logout() {
        val path = if (Prefs.authMode == "tv") "/api/tv/logout" else "/api/auth/logout"
        try {
            Net.send(path, JSONObject())
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
        }
        Session.expire()
        homeCache = null
        withContext(Dispatchers.IO) { cc.animeon.tv.WatchNext.clear() }
    }
}
