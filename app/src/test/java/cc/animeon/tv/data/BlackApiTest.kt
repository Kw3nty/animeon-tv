package cc.animeon.tv.data

import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

/** Interceptors answer every call locally. No credentials, network access or premium titles. */
class BlackApiTest {
    private val user = """{"id":7,"is_premium":true}"""
    private var primary = user
    private var club = user
    private var active: String? = "7"
    private var status = 200
    private var destination = "https://animeon.cc/api/auth/sso/authorize"
    private val calls = mutableListOf<String>()

    private fun fake(host: String) = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        assertEquals(host, req.url.host)
        assertTrue(req.url.isHttps)
        val path = req.url.encodedPath
        calls.add(host + path)
        val result = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("test")
        fun redirect(location: String): String {
            result.code(302).header("Location", location)
            return ""
        }
        val body = when (path) {
            "/api/auth/me" -> if (host == "animeon.cc") primary else club
            "/api/auth/sso/start" -> redirect(destination)
            "/api/auth/sso/authorize" -> redirect("https://animeon.black/api/auth/sso/callback")
            "/api/auth/sso/callback" -> redirect("/")
            "/api/anime" -> {
                assertEquals("A & Б", req.url.queryParameter("search"))
                """{"items":[{"id":1,"anime_url":"demo","title":"Demo","poster":"/cover"}],"total_pages":2}"""
            }
            "/api/anime/demo" -> """{"id":1,"title":"Demo","self_hosted":{"available":true,"translations":{"1":["Test"]}},"translations":{"Other":{"episodes":{"2":"other"}}}}"""
            "/api/playback/register-fp" -> { result.code(204); "" }
            "/api/playback/resolve" -> {
                result.code(status)
                """{"hls_url":"/media/episode.m3u8","audio_tracks":[{"index":0,"name":"Test"}]}"""
            }
            else -> error("Unexpected path: $path")
        }
        result.body(body.toResponseBody()).build()
    }

    private fun api() = BlackApi(fake("animeon.cc").build(), fake("animeon.black"), "test") { active }

    private suspend fun denied(block: suspend () -> Unit) {
        try { block(); fail("Access should be denied") } catch (_: BlackError) { }
    }

    @Test fun mainAccountHasToBePremium() = runBlocking {
        primary = """{"id":7,"is_premium":false}"""
        api().use { a -> denied { a.enter() }; denied { a.catalog(CatalogQuery(), 1) } }
        assertEquals(listOf("animeon.cc/api/auth/me"), calls)
    }

    @Test fun rejectsAnUnrelatedRedirectBeforeSendingAnythingToIt() = runBlocking {
        destination = "https://example.org/api/auth/sso/authorize"
        api().use { a -> denied { a.enter() } }
        assertEquals(2, calls.size)
    }

    @Test fun requiresSamePremiumIdentityOnBothSites() = runBlocking {
        club = """{"id":8,"is_premium":true}"""
        api().use { a -> denied { a.enter() }; denied { a.details("demo") } }
        assertFalse(calls.any { it.contains("/anime/") })
    }

    @Test fun catalogEpisodeAndHlsUseOnlyClubAndStopOnExit() = runBlocking {
        val a = api()
        a.enter()
        calls.clear()
        val page = a.catalog(CatalogQuery(search = "A & Б"), 1)
        assertEquals(2, page.totalPages)
        assertEquals("https://animeon.black/cover", page.items.single().poster)
        val d = a.details(page.items.single().key)
        assertEquals(listOf(1), d.episodes)
        assertEquals("Test", d.voices.single().name)
        val s = a.resolve(d.anime.id, 1, "Test")
        assertEquals("https://animeon.black/media/episode.m3u8", s.url)
        assertEquals("vod", s.source)
        assertTrue(calls.all { it.startsWith("animeon.black/") })
        a.close()
        denied { a.details("demo") }
    }

    @Test fun rechecksPremiumBeforePlayback() = runBlocking {
        api().use { a ->
            a.enter()
            club = """{"id":7,"is_premium":false}"""
            denied { a.resolve("1", 1, "Test") }
            denied { a.details("demo") }
        }
        assertFalse(calls.any { it.contains("/playback/") })
    }

    @Test fun refusalDuringPlaybackLocksTheEntireCatalog() = runBlocking {
        for (code in listOf(401, 403)) {
            status = code
            api().use { a ->
                a.enter()
                assertNull(a.locked.value)
                denied { a.resolve("1", 1, "Test") }
                assertTrue(a.locked.value.orEmpty().contains(code.toString()))
                val before = calls.size
                denied { a.details("demo") }
                assertEquals(before, calls.size)
            }
        }
    }

    @Test fun accountChangeInvalidatesAccess() = runBlocking {
        api().use { a ->
            a.enter()
            active = "8"
            denied { a.details("demo") }
        }
    }

    @Test fun privateCookiesAreEphemeralAndHostScoped() {
        val jar = ClubCookies()
        val root = BlackAccess.root
        val values = listOf(Cookie.Builder().name("test").value("sample").hostOnlyDomain(root.host).secure().build())
        jar.saveFromResponse(root, values)
        assertEquals(values, jar.loadForRequest(root))
        assertTrue(jar.loadForRequest(Mirrors.PRIMARY.toHttpUrl()).isEmpty())
        jar.close()
        jar.saveFromResponse(root, values)
        assertTrue(jar.loadForRequest(root).isEmpty())
        assertEquals("", BlackAccess.media("file:///tmp/video"))
        assertEquals("", BlackAccess.media("http://example.org/movie"))
    }
}
