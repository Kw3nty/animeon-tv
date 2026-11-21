package cc.animeon.tv.data

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * The two players of a title: the site's own HLS ("vod", shown as AnimeOn) and the Kodik embed ("classic").
 * The site's own player answers only to accounts, so a guest watches through Kodik.
 */
object PlayerSource {
    const val ANIMEON = "animeon"
    const val KODIK = "kodik"
    const val VOD = "vod"
    const val CLASSIC = "classic"

    /** Title of a [Stream.source]. */
    fun title(source: String?): String = when (source) {
        VOD -> "AnimeOn"
        CLASSIC -> "Kodik"
        else -> ""
    }

    /** Title of the [Prefs.player] setting. */
    fun prefTitle(pref: String): String = if (pref == KODIK) "Kodik" else "AnimeOn"

    val vodAllowed: Boolean get() = Session.loggedIn

    /** Episodes of the voice that can be opened right now (a guest only gets the ones Kodik has). */
    fun episodes(v: Voice): Set<Int> = if (vodAllowed) v.episodes else v.classicLinks.keys

    fun playable(v: Voice, ep: Int): Boolean = ep in episodes(v)

    /** Sources to try for the episode, the preferred player first. */
    fun order(v: Voice, ep: Int): List<String> {
        val vod = vodAllowed && ep in v.vodEpisodes
        val classic = ep in v.classicLinks
        val all = if (Prefs.player == KODIK) listOf(CLASSIC to classic, VOD to vod) else listOf(VOD to vod, CLASSIC to classic)
        return all.filter { it.second }.map { it.first }
    }

    fun first(v: Voice, ep: Int): String? = order(v, ep).firstOrNull()

    /** Voices that have something to play right now; all of them when none has (the player then asks to log in). */
    fun voices(all: List<Voice>): List<Voice> = all.filter { episodes(it).isNotEmpty() }.ifEmpty { all }
}

/** Height to start with: the "Качество по умолчанию" setting or the best one. */
fun pickQuality(heights: Collection<Int>): Int {
    val pref = Prefs.quality
    return if (pref > 0) heights.filter { it <= pref }.maxOrNull() ?: heights.min() else heights.max()
}

/**
 * Kodik without the site. The title page already carries the public links of the Kodik embed player
 * (//kodikplayer.com/seria/<id>/<hash>/720p), but the site turns them into video only for accounts
 * (/api/stream/resolve answers 401 to a guest). So the app does what the embed page does in a browser:
 * opens the page, asks the player's own endpoint for the links and decodes them.
 *
 * This is also the first choice for accounts: Kodik names a video server for the network that asks, and the
 * site asks from its own server - the links it passes on may point to a server this TV cannot reach.
 */
object Kodik {
    private const val TAG = "AnimeOnKodik"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 12; AndroidTV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"
    private const val DEFAULT_ENDPOINT = "/ftor"

    /** [ApiException.code] of every Kodik failure (never 401 / 403: those mean "log in" for the site's own answers). */
    const val ERROR_CODE = 424

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    /** Path of the links endpoint; named in the player script, so it is read from there again when it stops answering. */
    @Volatile
    private var endpoint = DEFAULT_ENDPOINT

    /** Letter shift of the link encoding that worked last time (tried first). */
    @Volatile
    private var lastShift = 18

    private fun fail(msg: String): Nothing = throw ApiException(ERROR_CODE, msg)

    private class Page(
        val url: HttpUrl,
        val params: JSONObject,
        val type: String,
        val hash: String,
        val id: String,
        val script: String,
        val skips: List<SkipSeg>,
    )

    private val paramsRe = Regex("""urlParams\s*=\s*'([^']*)'""")
    private val infoRe = Regex("""vInfo\.(type|hash|id)\s*=\s*'([^']*)'""")
    private val scriptRe = Regex("""src="(/assets/js/app\.[^"]+\.js)"""")
    private val skipRe = Regex("""parseSkipButton\("([^"]*)"""")
    private val endpointRe = Regex("""type:"POST",url:atob\("([A-Za-z0-9+/=]+)"\)""")
    private val heightRe = Regex("""/(\d{3,4})\.mp4""")

    /** Makes "//kodikplayer.com/seria/1/abc/720p" an https URL. */
    fun pageUrl(link: String): HttpUrl? {
        val l = link.trim()
        val abs = when {
            l.startsWith("//") -> "https:$l"
            l.startsWith("http://") -> "https://" + l.removePrefix("http://")
            l.startsWith("https://") -> l
            else -> return null
        }
        return abs.toHttpUrlOrNull()
    }

    private fun get(url: HttpUrl, referer: String): Pair<HttpUrl, String> {
        val req = Request.Builder().url(url).header("User-Agent", BROWSER_UA).header("Referer", referer).get().build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                fail(
                    when (r.code) {
                        404, 410 -> "Этой серии больше нет в плеере Kodik. Выберите другую озвучку."
                        403, 451 -> "Kodik недоступен из вашей сети (код ${r.code}). Попробуйте VPN или другую озвучку."
                        else -> "Плеер Kodik не отвечает (код ${r.code}). Попробуйте позже или выберите другую озвучку."
                    }
                )
            }
            return r.request.url to (r.body?.string() ?: "")
        }
    }

    private fun fetchPage(url: HttpUrl): Page {
        // the same Referer a browser sends when the site embeds the player
        val (final, html) = get(url, Prefs.origin + "/")
        val params = try {
            JSONObject(paramsRe.find(html)?.groupValues?.get(1) ?: "")
        } catch (e: Exception) {
            null
        }
        val info = infoRe.findAll(html).associate { it.groupValues[1] to it.groupValues[2] }
        // /seria/<id>/<hash>/720p: the same values are in the address
        val seg = final.pathSegments
        val type = info["type"] ?: seg.getOrNull(0).orEmpty()
        val id = info["id"] ?: seg.getOrNull(1).orEmpty()
        val hash = info["hash"] ?: seg.getOrNull(2).orEmpty()
        if (params == null || type.isEmpty() || id.isEmpty() || hash.isEmpty()) {
            Log.w(TAG, "page not recognised: ${html.length} bytes, params=${params != null}, info=${info.keys}")
            // a removed or region-locked video and a changed page look the same from here
            fail("Kodik не отдал эту серию: она удалена, закрыта для вашей страны или плеер изменился. Выберите другую озвучку или войдите в аккаунт.")
        }
        return Page(
            final, params, type, hash, id,
            script = scriptRe.find(html)?.groupValues?.get(1).orEmpty(),
            skips = parseSkips(skipRe.find(html)?.groupValues?.get(1).orEmpty()),
        )
    }

    private fun postLinks(p: Page, path: String): JSONObject {
        val origin = "${p.url.scheme}://${p.url.host}"
        val ref = try {
            java.net.URLDecoder.decode(p.params.optString("ref"), "UTF-8")
        } catch (e: Exception) {
            ""
        }
        val form = FormBody.Builder()
            .add("d", p.params.optString("d")).add("d_sign", p.params.optString("d_sign"))
            .add("pd", p.params.optString("pd")).add("pd_sign", p.params.optString("pd_sign"))
            .add("ref", ref).add("ref_sign", p.params.optString("ref_sign"))
            .add("bad_user", "true").add("cdn_is_working", "true")
            .add("type", p.type).add("hash", p.hash).add("id", p.id).add("info", "{}")
            .build()
        val req = Request.Builder().url(origin + path).post(form)
            .header("User-Agent", BROWSER_UA).header("Referer", p.url.toString()).header("Origin", origin)
            .header("X-Requested-With", "XMLHttpRequest").header("Accept", "application/json, text/javascript, */*; q=0.01")
            .build()
        client.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) fail("Плеер Kodik не отдал видео (код ${r.code}). Попробуйте позже или выберите другую озвучку.")
            val o = try {
                JSONObject(s)
            } catch (e: Exception) {
                fail("Плеер Kodik ответил не так, как ожидалось. Попробуйте позже или выберите другую озвучку.")
            }
            if (o.optJSONObject("links") == null) fail("Kodik не отдал видео для этой серии. Выберите другую озвучку.")
            return o
        }
    }

    /** The links endpoint as the player script names it (base64 inside its $.ajax call). */
    private fun discoverEndpoint(p: Page): String? {
        if (p.script.isEmpty()) return null
        return try {
            val (_, js) = get(p.url.resolve(p.script) ?: return null, p.url.toString())
            val b64 = endpointRe.find(js)?.groupValues?.get(1) ?: return null
            String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8).takeIf { it.startsWith("/") && it.length < 64 }
        } catch (e: Exception) {
            rethrowCancel(e)
            Log.w(TAG, "endpoint discovery: $e")
            null
        }
    }

    private fun isUrl(s: String) = s.startsWith("//") || s.startsWith("https://") || s.startsWith("http://")

    private fun rot(s: String, n: Int): String {
        if (n == 0) return s
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(
                when (c) {
                    in 'a'..'z' -> 'a' + (c - 'a' + n) % 26
                    in 'A'..'Z' -> 'A' + (c - 'A' + n) % 26
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    /**
     * A link of the answer: plain, or base64 with its letters shifted along the alphabet. The shift has changed
     * over time, so every one is tried, the last working one first.
     */
    fun decodeSrc(src: String): String? {
        if (isUrl(src)) return src
        val shifts = listOf(lastShift) + (0..25).filter { it != lastShift }
        for (n in shifts) {
            val t = rot(src, n)
            val d = try {
                String(Base64.decode(t + "=".repeat((4 - t.length % 4) % 4), Base64.DEFAULT), Charsets.UTF_8)
            } catch (e: IllegalArgumentException) {
                continue
            }
            if (isUrl(d)) {
                lastShift = n
                return d
            }
        }
        return null
    }

    private fun seconds(t: String): Double? {
        val parts = t.trim().split(':').map { it.toIntOrNull() ?: return null }
        return when (parts.size) {
            1 -> parts[0].toDouble()
            2 -> parts[0] * 60.0 + parts[1]
            3 -> parts[0] * 3600.0 + parts[1] * 60.0 + parts[2]
            else -> null
        }
    }

    /**
     * The "skip" marks of the embed page: "1:05-2:35,22:10-23:40", each optionally prefixed with "[label]".
     * Kodik does not say what a mark is: the first one in the first minutes is taken as the opening, the last
     * one after it as the ending.
     */
    fun parseSkips(s: String): List<SkipSeg> = named(
        s.split(',').mapNotNull { part ->
            val p = part.trim().substringAfter(']').trim()
            val a = seconds(p.substringBefore('-')) ?: return@mapNotNull null
            val b = seconds(p.substringAfter('-', "")) ?: return@mapNotNull null
            if (b > a) SkipSeg(a, b, "") else null
        }
    )

    /** Names Kodik's skip marks that came without a type: opening / ending by their place in the episode. */
    fun named(skips: List<SkipSeg>): List<SkipSeg> {
        if (skips.any { it.type.isNotEmpty() }) return skips
        val sorted = skips.sortedBy { it.start }
        return sorted.mapIndexed { i, s ->
            s.copy(
                type = when {
                    i == 0 && s.start < 8 * 60 -> "op"
                    i == sorted.lastIndex -> "ed"
                    else -> ""
                }
            )
        }
    }

    /** Video of a Kodik embed link, without the site and without an account. */
    suspend fun resolve(link: String): Stream = withContext(Dispatchers.IO) {
        val url = pageUrl(link) ?: fail("Ссылка на плеер Kodik повреждена. Выберите другую озвучку.")
        val page = fetchPage(url)
        val answer = try {
            postLinks(page, endpoint)
        } catch (e: Exception) {
            rethrowCancel(e)
            val fresh = discoverEndpoint(page)
            if (fresh == null || fresh == endpoint) throw e
            Log.i(TAG, "links endpoint is now $fresh")
            postLinks(page, fresh).also { endpoint = fresh }
        }
        val links = answer.optJSONObject("links") ?: JSONObject()
        val q = sortedMapOf<Int, String>()
        for (k in links.keys()) {
            val h = k.toIntOrNull() ?: continue
            val src = links.optJSONArray(k)?.optJSONObject(0)?.optString("src").orEmpty()
            if (src.isEmpty()) continue
            val d = decodeSrc(src) ?: continue
            val abs = if (d.startsWith("//")) "https:$d" else d
            // "720" sometimes points to the 480p file: the real height is in the file name
            val real = heightRe.find(abs)?.groupValues?.get(1)?.toIntOrNull() ?: h
            if (real !in q || real == h) q[real] = abs
        }
        if (q.isEmpty()) {
            Log.w(TAG, "no usable links: keys=${links.keys().asSequence().toList()}")
            fail("Kodik не отдал видео для этой серии. Выберите другую озвучку.")
        }
        val pick = pickQuality(q.keys)
        Stream(url = q.getValue(pick), source = PlayerSource.CLASSIC, qualities = q, skips = page.skips)
    }
}
