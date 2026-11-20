package cc.animeon.tv.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * [body]: the raw error answer (the site puts machine-readable codes and fresh state there).
 * [retryAfter]: the Retry-After header of a 429 / 503, seconds (0 = none).
 */
class ApiException(val code: Int, msg: String, val body: String = "", val retryAfter: Long = 0) : Exception(msg)

object Net {
    const val UA = "AnimeOn-TV/1.0 AndroidTV"
    private const val TAG = "AnimeOnNet"
    private val JSON_MT = "application/json; charset=utf-8".toMediaType()

    lateinit var jar: PersistentCookieJar
        private set
    lateinit var client: OkHttpClient
        private set
    private lateinit var bare: OkHttpClient

    val origin: String get() = Prefs.origin

    fun init(ctx: Context) {
        jar = PersistentCookieJar(ctx)
        bare = OkHttpClient.Builder()
            .cookieJar(jar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(HeaderInterceptor)
            .build()
        client = bare.newBuilder().authenticator(RefreshAuthenticator).build()
    }

    fun hostFor(urlOrHost: String): String {
        val u = if (urlOrHost.contains("://")) urlOrHost else "https://$urlOrHost"
        return try {
            android.net.Uri.parse(u).host ?: urlOrHost
        } catch (_: Exception) {
            urlOrHost
        }
    }

    fun isOurHost(host: String): Boolean {
        val h = host.lowercase()
        if (h.endsWith("animeon.cc") || h.endsWith("animeon.co") || h.endsWith("animeon.cloud")) return true
        val curHost = hostFor(origin).lowercase()
        if (h == curHost || curHost.endsWith(".$h") || h.endsWith(".$curHost")) return true
        return Prefs.origins.any { o ->
            val oh = hostFor(o).lowercase()
            h == oh || oh.endsWith(".$h") || h.endsWith(".$oh")
        }
    }

    /** Makes a site-relative media path absolute. */
    fun abs(path: String?): String {
        if (path.isNullOrBlank()) return ""
        val p = path.trim()
        return when {
            p.startsWith("http://") || p.startsWith("https://") -> p
            p.startsWith("//") -> "https:$p"
            p.startsWith("/") -> origin + p
            else -> "$origin/$p"
        }
    }

    private fun url(path: String) = if (path.startsWith("http")) path else origin + path

    private object HeaderInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val r = chain.request()
            val b = r.newBuilder()
            if (r.header("User-Agent") == null) b.header("User-Agent", UA)
            if (isOurHost(r.url.host) && r.url.encodedPath.startsWith("/api/")) {
                if (r.header("Accept") == null) b.header("Accept", "application/json")
                b.header("Origin", origin)
                b.header("Referer", "$origin/")
                val t = Prefs.token
                if (t.isNotEmpty() && r.header("Authorization") == null && !r.url.encodedPath.endsWith("/refresh")) b.header("Authorization", "Bearer $t")
                b.header("X-Watch-FP", Prefs.fp)
            }
            return chain.proceed(b.build())
        }
    }

    private object RefreshAuthenticator : Authenticator {
        override fun authenticate(route: Route?, response: Response): Request? {
            if (!Session.loggedIn) return null
            val path = response.request.url.encodedPath
            // the auth endpoints themselves (a wrong password is a 401 too) and the TV link flow are never retried;
            // everything else — /api/auth/me included — refreshes the 6-hour access token first (otherwise the first
            // /me after the token expired logged the user out)
            if (path.endsWith("/refresh") || path.endsWith("/login") || path.endsWith("/logout") || path.endsWith("/register") ||
                path.startsWith("/api/tv/")) return null
            if (response.priorResponse != null) return null
            val used = response.request.header("Authorization")?.removePrefix("Bearer ") ?: ""
            if (!refreshBlocking(used)) return null
            val b = response.request.newBuilder()
            val t = Prefs.token
            if (t.isNotEmpty()) b.header("Authorization", "Bearer $t") else b.removeHeader("Authorization")
            return b.build()
        }
    }

    private val refreshLock = Any()
    private var lastRefresh = 0L

    /** Refreshes the session. Returns true when the request should be retried. */
    fun refreshBlocking(usedToken: String): Boolean = synchronized(refreshLock) {
        val mode = Prefs.authMode
        if (mode.isEmpty()) return false
        if (mode == "password" && usedToken.isNotEmpty() && usedToken != Prefs.token) return true
        if (System.currentTimeMillis() - lastRefresh < 3000) return true
        val path = if (mode == "tv") "/api/tv/refresh" else "/api/auth/refresh"
        try {
            val req = Request.Builder().url(url(path)).post("{}".toRequestBody(JSON_MT))
                .header("Content-Type", "application/json").build()
            bare.newCall(req).execute().use { r ->
                val s = r.body?.string() ?: ""
                if (r.code == 401 || r.code == 403) {
                    Log.w(TAG, "refresh rejected ${r.code}")
                    Session.expire()
                    return false
                }
                if (!r.isSuccessful) return false
                if (mode == "password") {
                    val tok = try { JSONObject(s).optString("access_token") } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e); "" }
                    if (tok.isNotEmpty()) Prefs.token = tok
                }
                lastRefresh = System.currentTimeMillis()
                return true
            }
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            Log.w(TAG, "refresh failed: $e")
            return false
        }
    }

    private fun parse(s: String): Any {
        val t = s.trim()
        return when {
            t.startsWith("{") -> JSONObject(t)
            t.startsWith("[") -> JSONArray(t)
            else -> JSONObject()
        }
    }

    private fun errorText(s: String, code: Int): String {
        try {
            val o = JSONObject(s)
            for (k in listOf("error", "message", "detail")) {
                val v = o.optString(k)
                if (v.isNotEmpty()) return v
            }
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
        }
        return "HTTP $code"
    }

    private fun exec(req: Request): Any {
        client.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) {
                val ra = r.header("Retry-After")?.trim()?.toLongOrNull()?.coerceAtLeast(0) ?: 0
                throw ApiException(r.code, errorText(s, r.code), s, ra)
            }
            return parse(s)
        }
    }

    suspend fun get(path: String): Any = withContext(Dispatchers.IO) {
        exec(Request.Builder().url(url(path)).get().build())
    }

    suspend fun getObj(path: String): JSONObject = get(path) as? JSONObject ?: JSONObject()

    suspend fun send(path: String, body: JSONObject? = null, method: String = "POST"): JSONObject =
        withContext(Dispatchers.IO) {
            val rb = (body ?: JSONObject()).toString().toRequestBody(JSON_MT)
            val req = Request.Builder().url(url(path)).method(method, if (method == "DELETE" && body == null) null else rb)
                .header("Content-Type", "application/json").build()
            exec(req) as? JSONObject ?: JSONObject()
        }

    private val sseClient: OkHttpClient by lazy {
        client.newBuilder().readTimeout(75, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    }

    /** Server-sent events request (the site pings every ~15-25 s, so a long read timeout detects dead links). */
    fun sseCall(path: String): okhttp3.Call =
        sseClient.newCall(
            Request.Builder().url(url(path)).get()
                .header("Accept", "text/event-stream").header("Cache-Control", "no-cache").build()
        )

    suspend fun html(path: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(path))
            .header("Accept", "text/html,application/xhtml+xml")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 12; AndroidTV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36")
            .get().build()
        bare.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "HTTP ${r.code}")
            r.body?.string() ?: ""
        }
    }
}

/** Cookie jar persisted in SharedPreferences (keeps the site session between launches). */
class PersistentCookieJar(ctx: Context) : CookieJar {
    private val sp = ctx.getSharedPreferences("cookies", Context.MODE_PRIVATE)
    private val cookies = mutableListOf<Cookie>()

    init {
        load()
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        for (c in cookies) {
            this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            if (c.expiresAt > now) this.cookies.add(c)
        }
        persist()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        if (cookies.removeAll { it.expiresAt <= now }) persist()
        return cookies.filter { it.matches(url) }
    }

    @Synchronized
    fun clearForHost(host: String) {
        val h = host.lowercase().removePrefix("www.")
        cookies.removeAll { c ->
            val cd = c.domain.lowercase().removePrefix("www.").removePrefix(".")
            cd == h || h.endsWith(".$cd") || cd.endsWith(".$h")
        }
        persist()
    }

    @Synchronized
    fun clear() {
        cookies.clear()
        persist()
    }

    private fun persist() {
        val a = JSONArray()
        for (c in cookies) {
            a.put(
                JSONObject().put("n", c.name).put("v", c.value).put("d", c.domain).put("p", c.path)
                    .put("e", c.expiresAt).put("s", c.secure).put("h", c.httpOnly).put("ho", c.hostOnly)
            )
        }
        sp.edit().putString("list", a.toString()).apply()
    }

    private fun load() {
        try {
            val a = JSONArray(sp.getString("list", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val b = Cookie.Builder().name(o.getString("n")).value(o.getString("v"))
                if (o.optBoolean("ho")) b.hostOnlyDomain(o.getString("d")) else b.domain(o.getString("d"))
                b.path(o.optString("p", "/")).expiresAt(o.optLong("e"))
                if (o.optBoolean("s")) b.secure()
                if (o.optBoolean("h")) b.httpOnly()
                cookies.add(b.build())
            }
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
        }
    }
}
