package cc.animeon.tv.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaAndMirrorsTest {
    private val ok = """{"items":[{"anime_url":"title-1","title":"Title"}]}"""
    private val next = "https://v17.animeon.co"
    private fun channel(url: String) = """<meta property="og:description" content="AnimeOn  Зеркало: $url/  Discord">"""

    @Test fun readsOnlyTheOfficialNumberedLink() {
        assertEquals(next, Mirrors.published(channel(next)))
        assertNull(Mirrors.published("<p>Зеркало: $next</p>"))
        for (bad in listOf("$next.example.org", "$next@other.com", "$next:443", "$next/path", "http://v8.animeon.co", "https://animeon.black")) {
            assertNull(Mirrors.published(channel(bad)))
        }
    }

    @Test fun migratesOnlyOldDefaults() {
        assertEquals(Mirrors.BUILT_IN, Mirrors.migrate("https://v2.animeon.co"))
        assertEquals(Mirrors.BUILT_IN, Mirrors.migrate("https://v3.animeon.co"))
        assertEquals(next, Mirrors.migrate(next))
        assertNull(Mirrors.migrate(null))
    }

    @Test fun startupKeepsWorkingMirrorWithoutContactingTelegram() = runBlocking {
        val calls = mutableListOf<String>()
        assertEquals(next, Mirrors.find(next, next) { calls += it; ok })
        assertEquals(1, calls.size)
        assertTrue(calls.single().startsWith("$next/api/anime?"))
    }

    @Test fun switchesOnlyAfterSuccessfulCatalogCheck() = runBlocking {
        assertEquals(next, Mirrors.find(Mirrors.PRIMARY, null) {
            when {
                it.startsWith("https://t.me/") -> channel(next)
                it.startsWith(next) -> ok
                else -> "<html>blocked</html>"
            }
        })
        assertEquals(Mirrors.BUILT_IN, Mirrors.find(Mirrors.PRIMARY, null, refresh = true) {
            when {
                it.startsWith("https://t.me/") -> channel(next)
                it.startsWith(Mirrors.BUILT_IN) -> ok
                else -> """{"items":[]}"""
            }
        })
        assertNull(Mirrors.find(Mirrors.PRIMARY, null) { "" })
    }

    @Test fun manualRefreshPrefersPublishedMirrorAndNeverProbesCustomHosts() = runBlocking {
        val calls = mutableListOf<String>()
        assertEquals(next, Mirrors.find("https://private.example", null, refresh = true) {
            calls += it
            if (it.startsWith("https://t.me/")) channel(next) else ok
        })
        assertFalse(calls.any { it.startsWith("https://private.example") })
    }

    @Test fun framesHaveStableOrderFallbacksAndLimit() {
        val frames = mapOf(2 to listOf("c"), 1 to listOf("a", "a", "b"))
        assertEquals(listOf(Still("a"), Still("b"), Still("c")), gallery(emptyList(), frames))
        assertEquals(listOf(Still("x", "a")), gallery(listOf("x", "x"), frames))
        assertEquals(12, gallery(emptyList(), mapOf(1 to (1..50).map(Int::toString))).size)
        assertEquals(listOf("x", "y"), imagePaths(JSONArray("""[null,"x",{"url":"y"},"x",""]""")))
        assertEquals(listOf("x"), imagePaths("""[{"original":"x"}]"""))
    }

    @Test fun trailerIdOrLink() {
        val id = "aB3_567-90z"
        for (link in listOf(id, "https://youtu.be/$id?t=4", "https://www.youtube.com/watch?v=$id", "//youtube.com/embed/$id")) {
            assertEquals(id, youtubeId(link))
        }
        assertNull(youtubeId("https://other.example/watch?v=$id"))
        assertNull(youtubeId("null"))
    }

    @Test fun premiumAndOriginFailClosed() {
        assertTrue(BlackAccess.premium(JSONObject("""{"is_premium":true}""")))
        for (raw in listOf("{}", """{"is_premium":false}""", """{"is_premium":"true"}""")) {
            assertFalse(BlackAccess.premium(JSONObject(raw)))
        }
        assertTrue(BlackAccess.trustedOrigin(Mirrors.PRIMARY))
        assertFalse(BlackAccess.trustedOrigin(Mirrors.BUILT_IN))
        assertFalse(BlackAccess.trustedOrigin("https://custom.example"))
        assertNull(Prefs.normalizeOrigin("animeon.black"))
        assertNull(Prefs.normalizeOrigin("https://www.animeon.black./catalog"))
        assertEquals("https://example.org", Prefs.normalizeOrigin("example.org/catalog"))
    }
}
