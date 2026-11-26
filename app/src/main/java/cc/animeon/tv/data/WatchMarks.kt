package cc.animeon.tv.data

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The user's lists as "title -> list" for the coloured marks on posters (Смотрю / В планах / Просмотрено / ...).
 *
 * One request gives every list at once (/api/user/watchlist without a status). The map is Compose state: a card
 * that reads [status] is redrawn when the lists change. Changes made in the app are applied at once ([set]);
 * changes made elsewhere (the site, another TV) arrive with the next [refresh].
 */
object WatchMarks {
    private const val TAG = "AnimeOnMarks"
    private const val PAGE = 200
    private const val MAX_PAGES = 30

    /** a reload is skipped while the last one is this fresh (the screen is resumed after every dialog and player) */
    private const val FRESH_MS = 20_000L

    val statuses = setOf("watching", "planned", "completed", "on_hold", "dropped")

    /** title id and slug -> list */
    private var map by mutableStateOf<Map<String, String>>(emptyMap())

    /** whose lists [map] holds: mirror + user; empty = nobody's */
    private var owner = ""
    private var loadedAt = 0L
    private val loading = Mutex()

    /** changes made in the app while a reload was on its way: the reload must not undo them */
    private var edits: ArrayList<Pair<Anime, String?>>? = null

    /** The list the title is in, or null. */
    fun status(a: Anime): String? {
        val m = map
        if (m.isEmpty()) return null
        return m[a.id] ?: m[a.slug]
    }

    private fun who(): String = if (Session.loggedIn) Prefs.origin + "|" + (Session.user?.id ?: "") else ""

    private fun with(m: Map<String, String>, a: Anime, status: String?): Map<String, String> {
        val out = HashMap(m)
        for (k in arrayOf(a.id, a.slug)) {
            if (k.isEmpty()) continue
            if (status != null && status in statuses) out[k] = status else out.remove(k)
        }
        return out
    }

    /** The title was moved to [status] in the app (null = removed from the lists). */
    fun set(a: Anime, status: String?) {
        if (!Session.loggedIn) return
        synchronized(this) {
            edits?.add(a to status)
            map = with(map, a, status)
        }
    }

    fun clear() {
        synchronized(this) {
            owner = ""
            loadedAt = 0L
            if (map.isNotEmpty()) map = emptyMap()
        }
    }

    /** Loads the lists of the current account; a guest has none. */
    suspend fun refresh(force: Boolean = false) {
        val me = who()
        if (me.isEmpty()) {
            clear()
            return
        }
        loading.withLock {
            synchronized(this) {
                // another account or mirror: its marks must not stay on screen
                if (owner != me) {
                    owner = me
                    loadedAt = 0L
                    if (map.isNotEmpty()) map = emptyMap()
                }
                edits = ArrayList()
            }
            try {
                if (!force && loadedAt > 0 && SystemClock.elapsedRealtime() - loadedAt < FRESH_MS) return
                val loaded = HashMap<String, String>()
                var got = 0
                for (page in 1..MAX_PAGES) {
                    val o = Net.getObj("/api/user/watchlist?page=$page&limit=$PAGE")
                    val es = o.optJSONArray("entries").objects()
                    for (e in es) {
                        val st = e.str("status")
                        if (st !in statuses) continue
                        e.str("anime_id").takeIf { it.isNotEmpty() }?.let { loaded[it] = st }
                        e.str("anime_url").takeIf { it.isNotEmpty() }?.let { loaded[it] = st }
                    }
                    got += es.size
                    if (es.isEmpty() || got >= o.int("total")) break
                }
                synchronized(this) {
                    if (owner != me || who() != me) return
                    var out: Map<String, String> = loaded
                    edits?.forEach { (a, st) -> out = with(out, a, st) }
                    map = out
                    loadedAt = SystemClock.elapsedRealtime()
                }
                Log.i("AnimeOnE2E", "marks loaded titles=$got")
            } catch (e: Exception) {
                rethrowCancel(e)
                Log.w(TAG, "lists: $e")
            } finally {
                synchronized(this) { edits = null }
            }
        }
    }
}
