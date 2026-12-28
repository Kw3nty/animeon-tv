package cc.animeon.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object Mirrors {
    const val PRIMARY = "https://animeon.cc"
    const val BUILT_IN = "https://v6.animeon.co"
    const val API = "https://api.animeon.cloud"
    private const val CHANNEL = "https://t.me/animeon"
    private const val CATALOG = "/api/anime?page=1&limit=1&sort=votes"
    private val numbered = Regex("""https://v[1-9][0-9]{0,4}\.animeon\.co""")
    private val description = Regex("""<meta\s+property="og:description"\s+content="([^"]*)"""", RegexOption.IGNORE_CASE)
    private val link = Regex("""Зеркало\s*:\s*(https://v[1-9][0-9]{0,4}\.animeon\.co)/?(?=\s|$)""", RegexOption.IGNORE_CASE)

    fun isNumbered(origin: String) = numbered.matches(origin)

    fun migrate(origin: String?) = when (origin) {
        "https://v2.animeon.co", "https://v3.animeon.co" -> BUILT_IN
        else -> origin
    }

    fun published(html: String): String? {
        val text = description.find(html)?.groupValues?.get(1) ?: return null
        return link.find(text)?.groupValues?.get(1)?.lowercase()?.takeIf(::isNumbered)
    }

    fun isCatalog(body: String): Boolean = attempt {
        val first = JSONObject(body).getJSONArray("items").getJSONObject(0)
        first.str("anime_url").isNotBlank() && first.str("title").isNotBlank()
    }.getOrDefault(false)

    // Never use the app's session, cookie jar or authenticator to contact Telegram or test a candidate.
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(3, TimeUnit.SECONDS).build()
    }

    private suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        attempt {
            val request = Request.Builder().url(url).header("User-Agent", Net.UA).build()
            client.newCall(request).execute().use { r -> if (r.isSuccessful) r.peekBody(65536).string() else "" }
        }.getOrDefault("")
    }

    suspend fun available(origin: String) = isCatalog(fetch(origin + CATALOG))

    /** Keep a working session on launch. Explicit auto selection also looks for a newer published address. */
    suspend fun find(
        current: String, saved: String?, refresh: Boolean = false,
        read: suspend (String) -> String = ::fetch,
    ): String? = coroutineScope {
        val known = listOfNotNull(saved?.takeIf(::isNumbered), BUILT_IN, PRIMARY, API).distinct()
        val checkCurrent = !refresh && current in known
        if (checkCurrent && isCatalog(read(current + CATALOG))) return@coroutineScope current

        val candidates = (listOf(current) + known).distinct().filter { it in known && (!checkCurrent || it != current) }
        val checks = candidates.associateWith { async { isCatalog(read(it + CATALOG)) } }
        val latest = published(read(CHANNEL))
        if (latest != null && latest !in known && isCatalog(read(latest + CATALOG))) return@coroutineScope latest
        if (latest != null && checks[latest]?.await() == true) return@coroutineScope latest
        candidates.firstOrNull { checks.getValue(it).await() }
    }
}
