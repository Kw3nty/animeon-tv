package cc.animeon.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object BlackAccess {
    const val SITE = "https://animeon.black/"
    val root = SITE.toHttpUrl()

    fun isClub(host: String): Boolean {
        val name = host.trimEnd('.').lowercase()
        return name == root.host || name.endsWith(".${root.host}")
    }

    // The club sends the sign-in request to animeon.cc. Never substitute a mirror in an SSO redirect.
    fun trustedOrigin(origin: String) = origin == Mirrors.PRIMARY
    fun premium(user: JSONObject) = user.opt("is_premium") == true

    fun allowed(url: HttpUrl, host: String, path: String) =
        url.isHttps && url.port == 443 && url.host == host && url.encodedPath == path &&
            url.username.isEmpty() && url.password.isEmpty() && url.fragment == null

    fun media(path: String): String {
        if (path.isBlank()) return ""
        return root.resolve(path)?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?.toString().orEmpty()
    }
}

/** One visit. Black cookies are never persisted or copied into the app's normal OkHttp client. */
internal class ClubCookies : CookieJar {
    private val values = mutableListOf<Cookie>()
    private var closed = false

    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (closed || url.host != BlackAccess.root.host || !url.isHttps || url.port != 443) return
        for (cookie in cookies) {
            if (cookie.domain != url.host) continue
            values.removeAll { it.name == cookie.name && it.path == cookie.path }
            if (cookie.expiresAt > System.currentTimeMillis()) values.add(cookie)
        }
    }

    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (closed || url.host != BlackAccess.root.host || !url.isHttps || url.port != 443) return emptyList()
        return values.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
    }

    @Synchronized fun close() {
        closed = true
        values.clear()
    }
}

/** Only local, non-sensitive messages reach the TV. URLs in SSO responses are never logged. */
internal class BlackError(message: String) : IOException(message)

internal class BlackApi(
    mainClient: OkHttpClient = Net.client,
    clubBuilder: OkHttpClient.Builder = OkHttpClient.Builder(),
    private val fingerprint: String = Prefs.fp,
    private val currentAccount: () -> String? = {
        if (Session.loggedIn && BlackAccess.trustedOrigin(Prefs.origin)) Session.user?.id else null
    },
) : Closeable {
    private val cookies = ClubCookies()
    private val main = mainClient.newBuilder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()
    private val club = clubBuilder.cookieJar(cookies).followRedirects(false).callTimeout(20, TimeUnit.SECONDS).build()
    private val root = BlackAccess.root
    private val lockReason = MutableStateFlow<String?>(null)
    val locked = lockReason.asStateFlow()
    @Volatile private var closed = false
    @Volatile private var owner: String? = null
    private var registered = false

    override fun close() {
        closed = true
        owner = null
        cookies.close()
        club.dispatcher.cancelAll()
    }

    private fun lock(message: String): Nothing {
        lockReason.compareAndSet(null, message)
        close()
        throw BlackError(message)
    }

    private fun account(): String = currentAccount()?.takeIf { !closed && it.isNotBlank() }
        ?: lock("Войдите в аккаунт на animeon.cc и откройте Black заново.")

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("User-Agent", Net.UA)

    private fun redirect(client: OkHttpClient, url: HttpUrl, host: String, path: String): HttpUrl {
        if (closed) throw BlackError("Режим выключен.")
        client.newCall(request(url).build()).execute().use { r ->
            val next = r.header("Location")?.let(url::resolve)
            if (!r.isRedirect || next == null || !BlackAccess.allowed(next, host, path)) {
                throw BlackError("Вход через AnimeOn не завершён (HTTP ${r.code}). Повторите вход на animeon.cc.")
            }
            return next
        }
    }

    private fun json(client: OkHttpClient, req: Request, step: String, allowEmpty: Boolean = false): JSONObject {
        if (closed) throw BlackError("Режим выключен.")
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                when (r.code) {
                    401 -> lock("$step: войдите заново на animeon.cc (401).")
                    403 -> lock("$step: доступ закрыт. Проверьте Premium (403).")
                    else -> throw BlackError("$step: сервер ответил HTTP ${r.code}.")
                }
            }
            val body = r.body?.string().orEmpty()
            if (allowEmpty && body.isBlank()) return JSONObject()
            return attempt { JSONObject(body) }.getOrElse { throw BlackError("$step: сервер не вернул JSON.") }
        }
    }

    private fun clubJson(step: String, url: HttpUrl, body: JSONObject? = null, allowEmpty: Boolean = false): JSONObject {
        val builder = request(url).header("Accept", "application/json").header("Origin", BlackAccess.SITE.dropLast(1))
            .header("Referer", BlackAccess.SITE).header("X-Watch-FP", fingerprint)
        if (body != null) builder.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        return json(club, builder.build(), step, allowEmpty)
    }

    private fun verify(profile: JSONObject, id: String, step: String) {
        if (profile.str("id").isEmpty() || !profile.has("is_premium")) lock("$step: сервер не вернул данные подписки.")
        if (account() != id || profile.str("id") != id) lock("$step: аккаунты не совпадают. Войдите заново.")
        if (!BlackAccess.premium(profile)) lock("$step: нужна активная подписка Premium.")
    }

    /** Follows only the three redirects published by the sign-in page, with one client per origin. */
    suspend fun enter() = withContext(Dispatchers.IO) {
        val id = account()
        val primary = Mirrors.PRIMARY.toHttpUrl()
        val profile = json(main, request(primary.resolve("/api/auth/me")!!).build(), "Профиль AnimeOn")
        verify(profile, id, "AnimeOn")
        val authorize = redirect(club, root.resolve("/api/auth/sso/start?prompt=none&return=%2F")!!,
            primary.host, "/api/auth/sso/authorize")
        if (account() != id) lock("Аккаунт изменился.")
        val callback = redirect(main, authorize, root.host, "/api/auth/sso/callback")
        redirect(club, callback, root.host, "/")
        verify(clubJson("Профиль Black", root.resolve("/api/auth/me")!!), id, "Black")
        owner = id
    }

    private suspend fun <T> authorized(block: (String) -> T): T = withContext(Dispatchers.IO) {
        val id = account()
        if (owner != id) lock("Откройте Black заново для проверки Premium.")
        val result = block(id)
        if (owner != id || account() != id) lock("Сеанс Black завершён.")
        result
    }

    // Use the app's existing AnimeOn JSON contract. No HTML fallback, external player or regular mirror.
    suspend fun catalog(query: CatalogQuery, page: Int): Page<Anime> = authorized {
        val url = root.resolve("/api/anime")!!.newBuilder().addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "30")
        query.params().forEach { (key, value) -> url.addQueryParameter(key, value) }
        val o = clubJson("Каталог Black", url.build())
        val rows = o.optJSONArray("items") ?: throw BlackError("Каталог Black: неизвестный формат списка.")
        val items = rows.objects().map { parseAnime(it, BlackAccess::media) }.filter { it.key.isNotBlank() }
        if (rows.length() > 0 && items.isEmpty()) throw BlackError("Каталог Black: неизвестный формат карточек.")
        Page(items, page, o.int("total_pages").coerceAtLeast(page), o.int("total_count"))
    }

    suspend fun details(key: String): Details = authorized {
        val url = root.resolve("/api/anime/")!!.newBuilder().addPathSegment(key).build()
        val data = parseDetails(clubJson("Карточка Black", url), BlackAccess::media)
        if (data.anime.id.isEmpty()) throw BlackError("Карточка Black: отсутствует идентификатор.")
        val voices = data.voices.filter { it.vodEpisodes.isNotEmpty() }.map { it.copy(classicLinks = emptyMap()) }
        data.copy(voices = voices, episodes = voices.flatMap { it.vodEpisodes }.distinct().sorted())
    }

    suspend fun resolve(animeId: String, ep: Int, voice: String): Stream = authorized { id ->
        verify(clubJson("Профиль Black", root.resolve("/api/auth/me")!!), id, "Black")
        if (!registered) {
            clubJson("Регистрация плеера", root.resolve("/api/playback/register-fp")!!,
                JSONObject().put("fp_hash", fingerprint), allowEmpty = true)
            registered = true
        }
        val stream = clubJson("Серия Black", root.resolve("/api/playback/resolve")!!, Repo.vodBody(animeId, ep, voice, true))
        if (BlackAccess.media(stream.str("hls_url")).isEmpty()) throw BlackError("Серия Black: сервер не вернул адрес HLS.")
        Repo.parseVod(stream, BlackAccess::media)
    }
}
