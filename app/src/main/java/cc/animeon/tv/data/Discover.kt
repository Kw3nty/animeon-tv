package cc.animeon.tv.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.random.Random

/** "Random anime" (respecting catalog filters) and "picked for you" from the user's lists / history. Read-only. */
object Discover {
    /** A random title among everything that matches [q]: random page, then a random item on it. */
    suspend fun random(q: CatalogQuery): Anime? {
        val first = Repo.catalog(q, 1, 30)
        if (first.items.isEmpty()) return null
        val pages = first.totalPages.coerceAtLeast(1)
        val p = if (pages <= 1) 1 else Random.nextInt(1, pages + 1)
        val items = if (p == 1) first.items
        else cc.animeon.tv.data.attempt { Repo.catalog(q, p, 30).items }.getOrNull().orEmpty().ifEmpty { first.items }
        return items.random()
    }

    class Picks(val items: List<Anime>, val genres: List<String>, val fromLists: Boolean)

    /**
     * Taste = genres of what the user rated high / completed / watches / watched recently (lists and history carry
     * no genres, so they come from the cached title details of the top seeds). Then the catalog is queried by the
     * favourite genres (the site ANDs several genres) and everything already in lists or history is dropped.
     */
    suspend fun forYou(): Picks = coroutineScope {
        val statuses = listOf("completed", "watching", "on_hold", "planned", "dropped")
        val lists = statuses.map { s -> async { cc.animeon.tv.data.attempt { Repo.watchlist(s) }.getOrDefault(emptyList()) } }.awaitAll()
        val hist = cc.animeon.tv.data.attempt { Repo.history(1) }.getOrDefault(emptyList())
        val known = HashSet<String>()
        fun mark(a: Anime) { if (a.id.isNotEmpty()) known += a.id; if (a.slug.isNotEmpty()) known += a.slug }
        lists.flatten().forEach { mark(it.anime) }
        hist.forEach { mark(it.anime) }
        fun isNew(a: Anime) = a.id !in known && a.slug !in known

        val seeds = LinkedHashMap<String, Pair<Anime, Double>>()
        fun seed(a: Anime, w: Double) {
            val k = a.key
            if (k.isEmpty()) return
            seeds[k] = a to ((seeds[k]?.second ?: 0.0) + w)
        }
        lists[0].forEach { seed(it.anime, when { it.score >= 8 -> 3.0; it.score in 1..5 -> 0.3; else -> 2.0 }) }
        lists[1].forEach { seed(it.anime, if (it.score in 1..5) 0.5 else 2.0) }
        hist.forEach { seed(it.anime, 1.0) }
        lists[2].forEach { seed(it.anime, 0.7) }
        lists[3].forEach { seed(it.anime, 0.5) }
        val top = seeds.values.sortedByDescending { it.second }.take(10)
        val weights = HashMap<String, Double>()
        top.map { (a, w) -> async { (cc.animeon.tv.data.attempt { Repo.details(a.key).anime.genres }.getOrNull() ?: a.genres) to w } }
            .awaitAll()
            .forEach { (gs, w) -> gs.forEach { g -> weights[g] = (weights[g] ?: 0.0) + w } }
        val ranked = weights.entries.sortedByDescending { it.value }.map { it.key }

        if (ranked.isEmpty()) {
            val pop = Repo.catalog(CatalogQuery(sort = "votes"), 1, 48).items.filter { isNew(it) }
            return@coroutineScope Picks(pop.take(30), emptyList(), false)
        }
        val tries = buildList {
            if (ranked.size >= 2) add(ranked.take(2))
            add(ranked.take(1))
            if (ranked.size >= 2) add(listOf(ranked[1]))
            if (ranked.size >= 3) add(listOf(ranked[2]))
        }
        val out = LinkedHashMap<String, Anime>()
        for (g in tries) {
            val r = cc.animeon.tv.data.attempt { Repo.catalog(CatalogQuery(sort = "votes", genres = g), 1, 48).items }.getOrDefault(emptyList())
            r.filter { isNew(it) }.forEach { out.putIfAbsent(it.key, it) }
            if (out.size >= 30) break
        }
        Picks(out.values.take(40), ranked.take(3), true)
    }
}
