package cc.animeon.tv.data

import org.json.JSONArray
import org.json.JSONObject

// ---------- JSON helpers ----------
fun JSONObject.str(k: String): String {
    val v = opt(k)
    if (v == null || v == JSONObject.NULL) return ""
    val s = v.toString()
    return if (s.startsWith("$") || s == "null") "" else s
}

fun JSONObject.num(k: String): Double = when (val v = opt(k)) {
    is Number -> v.toDouble()
    is String -> v.toDoubleOrNull() ?: 0.0
    else -> 0.0
}

fun JSONObject.int(k: String): Int = num(k).toInt()
fun JSONObject.bool(k: String): Boolean = when (val v = opt(k)) {
    is Boolean -> v
    is String -> v.equals("true", true)
    is Number -> v.toInt() != 0
    else -> false
}

fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optJSONObject(it) }
}

fun strList(v: Any?): List<String> = when (v) {
    is JSONArray -> (0 until v.length()).mapNotNull { v.opt(it)?.toString()?.takeIf { s -> s.isNotBlank() && s != "null" } }
    is String -> if (v.isBlank() || v.startsWith("$")) emptyList() else
        v.trim('[', ']').split(',').map { it.trim().trim('\'', '"').trim() }.filter { it.isNotEmpty() }
    else -> emptyList()
}

// ---------- models ----------
data class Anime(
    val id: String,
    val slug: String,
    val title: String,
    val titleOrig: String = "",
    val poster: String = "",
    val year: Int = 0,
    val kind: String = "",
    val status: String = "",
    val rating: Double = 0.0,
    val votes: Int = 0,
    val episodesAired: Int = 0,
    val episodesTotal: Int = 0,
    val description: String = "",
    val genres: List<String> = emptyList(),
    val backdrop: String = "",
) {
    val key: String get() = slug.ifEmpty { id }
}

fun parseAnime(o: JSONObject, absolute: (String) -> String = Net::abs): Anime {
    val md = o.optJSONObject("material_data") ?: JSONObject()
    val title = o.str("title").ifEmpty { md.str("anime_title") }.ifEmpty { o.str("anime_title") }.ifEmpty { o.str("name") }
    val poster = o.str("anime_poster").ifEmpty { o.str("poster") }.ifEmpty { o.str("poster_url") }
        .ifEmpty { md.str("anime_poster") }.ifEmpty { md.str("poster_url") }
    val rating = o.num("rating").takeIf { it > 0 } ?: md.num("shikimori_rating")
    val votes = o.int("votes_count").takeIf { it > 0 } ?: md.int("shikimori_votes")
    val shots = imagePaths(md.opt("screenshots")).ifEmpty { imagePaths(o.opt("screenshots")) }
    return Anime(
        id = o.str("id").ifEmpty { o.str("anime_id") },
        slug = o.str("anime_url").ifEmpty { o.str("slug") },
        title = title,
        titleOrig = o.str("title_orig").ifEmpty { md.str("title_en") },
        poster = absolute(poster),
        year = o.int("year").takeIf { it > 0 } ?: md.int("year"),
        kind = md.str("anime_kind").ifEmpty { o.str("kind_key") }.ifEmpty { o.str("kind") },
        status = o.str("status").ifEmpty { md.str("anime_status") }.ifEmpty { o.str("anime_status") },
        rating = rating,
        votes = votes,
        episodesAired = md.int("episodes_aired").takeIf { it > 0 } ?: o.int("episodes_aired"),
        episodesTotal = md.int("episodes_total").takeIf { it > 0 } ?: o.int("episodes_total"),
        description = o.str("description").ifEmpty { md.str("description") }.ifEmpty { md.str("anime_description") },
        genres = strList(o.opt("genres")).ifEmpty { strList(md.opt("anime_genres")) },
        backdrop = shots.firstOrNull()?.let(absolute) ?: "",
    )
}

data class HeroSlide(
    val anime: Anime,
    val title: String,
    val description: String,
    val image: String,
    val video: String,
    val button: String,
)

data class CatalogQuery(
    val sort: String = "votes",
    val status: String = "",
    val kind: String = "",
    val genres: List<String> = emptyList(),
    val yearFrom: Int = 0,
    val yearTo: Int = 0,
    val search: String = "",
) {
    fun params(): List<Pair<String, String>> = buildList {
        if (sort.isNotEmpty()) add("sort" to sort)
        if (status.isNotEmpty()) add("status" to status)
        if (kind.isNotEmpty()) add("kind" to kind)
        genres.forEach { add("genre" to it) }
        if (yearFrom > 0) add("year_from" to yearFrom.toString())
        if (yearTo > 0) add("year_to" to yearTo.toString())
        if (search.isNotEmpty()) add("search" to search)
    }

    companion object {
        fun fromLink(link: String): CatalogQuery {
            val q = link.substringAfter('?', "")
            var c = CatalogQuery(sort = "")
            val genres = mutableListOf<String>()
            for (part in q.split('&')) {
                val k = part.substringBefore('=')
                val v = java.net.URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
                when (k) {
                    "sort" -> c = c.copy(sort = v)
                    "status" -> c = c.copy(status = v)
                    "kind" -> c = c.copy(kind = v)
                    "genre" -> genres.add(v)
                    "year_from" -> c = c.copy(yearFrom = v.toIntOrNull() ?: 0)
                    "year_to" -> c = c.copy(yearTo = v.toIntOrNull() ?: 0)
                }
            }
            if (c.sort.isEmpty()) c = c.copy(sort = "votes")
            return c.copy(genres = genres)
        }
    }
}

data class HomeSection(val title: String, val items: List<Anime>, val query: CatalogQuery?)

data class HomeData(val hero: List<HeroSlide>, val sections: List<HomeSection>)

data class Page<T>(val items: List<T>, val page: Int, val totalPages: Int, val total: Int)

data class FranchiseNode(val anime: Anime, val kindLabel: String, val current: Boolean, val date: Long = 0)

data class Voice(val name: String, val vodEpisodes: Set<Int>, val classicLinks: Map<Int, String>) {
    val episodes: Set<Int> get() = vodEpisodes + classicLinks.keys
    val label: String get() = voiceLabel(name)
}

data class Details(
    val anime: Anime,
    val otherTitles: List<String>,
    val studios: List<String>,
    val duration: Int,
    val mpaa: String,
    val animeonRating: Double,
    val animeonCount: Int,
    val imdb: Double,
    val kp: Double,
    val airedAt: String,
    val nextEpisodeAt: String,
    val screenshots: List<Still>,
    val alternatePoster: String?,
    val episodeShots: Map<Int, List<String>>,
    val fillers: Set<Int>,
    val mixed: Set<Int>,
    val recaps: Set<Int>,
    val voices: List<Voice>,
    val episodes: List<Int>,
    val franchise: List<FranchiseNode>,
    val trailerId: String,
)

private fun parseRanges(s: String): Set<Int> {
    val out = mutableSetOf<Int>()
    for (part in s.split(',')) {
        val p = part.trim()
        if (p.isEmpty()) continue
        val a = p.substringBefore('-').trim().toIntOrNull() ?: continue
        val b = if (p.contains('-')) p.substringAfter('-').trim().toIntOrNull() ?: a else a
        if (b - a in 0..5000) for (i in a..b) out.add(i)
    }
    return out
}

fun parseDetails(o: JSONObject, absolute: (String) -> String = Net::abs): Details {
    val anime = parseAnime(o, absolute)
    val md = o.optJSONObject("material_data") ?: JSONObject()
    val epShots = mutableMapOf<Int, List<String>>()
    o.optJSONObject("episode_screenshots")?.let { es ->
        for (k in es.keys()) {
            val n = k.toIntOrNull() ?: continue
            epShots[n] = imagePaths(es.opt(k)).map(absolute)
        }
    }
    val marks = o.optJSONObject("episode_marks") ?: JSONObject()

    // voices: self-hosted (vod) + classic (kodik) links
    val vod = linkedMapOf<String, MutableSet<Int>>()
    val sh = o.optJSONObject("self_hosted")
    if (sh != null && sh.bool("available")) {
        sh.optJSONObject("translations")?.let { tr ->
            for (k in tr.keys()) {
                val ep = k.toIntOrNull() ?: continue
                for (v in strList(tr.opt(k))) vod.getOrPut(v) { mutableSetOf() }.add(ep)
            }
        }
        if (vod.isEmpty()) {
            val eps = strList(sh.opt("episodes")).mapNotNull { it.toIntOrNull() }
            if (eps.isNotEmpty()) vod[""] = eps.toMutableSet()
        }
    }
    val classic = linkedMapOf<String, MutableMap<Int, String>>()
    o.optJSONObject("translations")?.let { tr ->
        for (name in tr.keys()) {
            val eps = tr.optJSONObject(name)?.optJSONObject("episodes") ?: continue
            for (k in eps.keys()) {
                val ep = k.toIntOrNull() ?: continue
                val link = eps.optJSONObject(k)?.str("link") ?: ""
                if (link.isNotEmpty()) classic.getOrPut(name) { mutableMapOf() }[ep] = link
            }
        }
    }
    val names = LinkedHashSet<String>()
    // dubbed voices first, original audio tracks last
    vod.keys.filter { !isOriginalTrack(it) }.forEach { names.add(it) }
    classic.keys.forEach { names.add(it) }
    vod.keys.filter { isOriginalTrack(it) }.forEach { names.add(it) }
    val voices = names.map { Voice(it, vod[it] ?: emptySet(), classic[it] ?: emptyMap()) }
    val episodes = voices.flatMap { it.episodes }.toSortedSet().toList()

    val fr = o.optJSONObject("franchise")?.optJSONArray("nodes").objects().mapNotNull { n ->
        val slug = n.str("slug")
        val link = n.str("anime_link")
        if (slug.isEmpty() && link.isEmpty()) return@mapNotNull null
        val a = Anime(
            id = link, slug = slug, title = n.str("name"),
            poster = absolute(n.str("poster_url").ifEmpty { n.str("image_url") }),
            year = n.int("year"), kind = n.str("kind_key"), status = n.str("status"), rating = n.num("score"),
            episodesAired = n.int("episodes_aired"), episodesTotal = n.int("episodes_total"),
        )
        FranchiseNode(a, n.str("kind"), link == anime.id || slug == anime.slug, n.optLong("date"))
    }.sortedWith(compareBy({ if (it.anime.year > 0) it.anime.year else 9999 }, { if (it.date > 0) it.date else Long.MAX_VALUE }))

    val ar = o.optJSONObject("animeon_rating")
    return Details(
        anime = anime,
        otherTitles = strList(o.opt("other_title")),
        studios = strList(md.opt("anime_studios")),
        duration = md.int("duration"),
        mpaa = md.str("rating_mpaa"),
        animeonRating = ar?.num("average") ?: 0.0,
        animeonCount = ar?.int("count") ?: 0,
        imdb = md.num("imdb_rating"),
        kp = md.num("kinopoisk_rating"),
        airedAt = md.str("aired_at"),
        nextEpisodeAt = md.str("next_episode_at"),
        screenshots = gallery(
            imagePaths(md.opt("screenshots")).ifEmpty { imagePaths(o.opt("screenshots")) }.map(absolute),
            epShots,
        ),
        alternatePoster = sequenceOf(o.str("poster"), o.str("poster_url"), md.str("anime_poster"), md.str("poster_url"))
            .map(absolute).firstOrNull { it.isNotEmpty() && it != anime.poster },
        episodeShots = epShots,
        fillers = parseRanges(marks.str("filler")),
        mixed = parseRanges(marks.str("mixed")),
        recaps = parseRanges(marks.str("recap")),
        voices = voices,
        episodes = episodes,
        franchise = if (fr.size > 1) fr else emptyList(),
        trailerId = sequenceOf(o, md).flatMap { obj ->
            sequenceOf("trailer_id", "trailer_url", "trailer").map { obj.str(it) }
        }.firstNotNullOfOrNull(::youtubeId).orEmpty(),
    )
}

data class Comment(val id: String, val author: String, val avatar: String, val body: String, val date: String, val likes: Int, val replies: Int)

fun parseComment(o: JSONObject) = Comment(
    id = o.str("id"),
    author = o.str("author_username").ifEmpty { "Гость" },
    avatar = Net.abs(o.str("author_avatar")),
    body = o.str("body"),
    date = o.str("created_at"),
    likes = o.int("likes_count"),
    replies = o.int("replies_count"),
)

data class ListEntry(val anime: Anime, val status: String, val episode: Int, val translation: String, val score: Int)

fun parseEntry(o: JSONObject): ListEntry {
    // a watchlist entry has its own "id": the title is "anime_id"
    val a = parseAnime(o).let { x -> o.str("anime_id").takeIf { it.isNotEmpty() }?.let { x.copy(id = it) } ?: x }
    return ListEntry(a, o.str("status"), o.int("episode_num"), o.str("translation"), o.int("user_score"))
}

data class HistoryItem(
    val anime: Anime,
    val episode: Int,
    val position: Long,
    val translation: String,
    val shot: String,
    val completed: Boolean,
    val updated: String,
)

fun parseHistory(o: JSONObject): HistoryItem {
    // a history item has its own "id": the title is "anime_id"
    val a = parseAnime(o).let { x -> o.str("anime_id").takeIf { it.isNotEmpty() }?.let { x.copy(id = it) } ?: x }
    val shots = strList(o.opt("episode_screenshots"))
    return HistoryItem(
        anime = a,
        episode = o.int("episode_num"),
        position = o.num("position_seconds").toLong(),
        translation = o.str("translation"),
        shot = shots.getOrNull(minOf(1, shots.size - 1))?.let { Net.abs(it) } ?: "",
        completed = o.bool("completed"),
        updated = o.str("updated_at"),
    )
}

data class ScheduleItem(val anime: Anime, val nextEpisode: Int, val nextAt: Long)

data class SkipSeg(val start: Double, val end: Double, val type: String)

data class AudioTrack(val index: Int, val lang: String, val name: String)

data class Stream(
    val url: String,
    val source: String,
    val qualities: Map<Int, String> = emptyMap(),
    val audio: List<AudioTrack> = emptyList(),
    val defaultAudio: Int = -1,
    val skips: List<SkipSeg> = emptyList(),
    val duration: Double = 0.0,
    /** playback session token of /api/playback/resolve: required by /api/analytics/watch-event for own streams */
    val pst: String = "",
    /** pst expiry, unix seconds (0 = unknown) */
    val pstExp: Long = 0,
    /** the site asks "Вы ещё смотрите?" before crediting more watch time */
    val presenceRequired: Boolean = false,
)

// ---------- labels ----------
fun kindLabel(k: String): String = when (k.lowercase()) {
    "tv", "anime-serial" -> "ТВ-сериал"
    "movie", "anime" -> "Фильм"
    "ova" -> "OVA"
    "ona" -> "ONA"
    "special" -> "Спешл"
    "tv_special" -> "ТВ-спешл"
    "music" -> "Клип"
    "pv" -> "Проморолик"
    "cm" -> "Реклама"
    else -> k.uppercase()
}

fun statusLabel(s: String): String = when (s.lowercase()) {
    "ongoing" -> "Онгоинг"
    "released" -> "Вышел"
    "anons" -> "Анонс"
    else -> s
}

val watchStatuses = listOf(
    "watching" to "Смотрю",
    "planned" to "Запланировано",
    "completed" to "Просмотрено",
    "on_hold" to "Отложено",
    "dropped" to "Брошено",
)

fun watchStatusLabel(s: String) = watchStatuses.firstOrNull { it.first == s }?.second ?: s

fun isOriginalTrack(name: String): Boolean {
    val n = name.lowercase()
    return n == "jap" || n == "eng" || n == "ger" || n == "spa" || n == "fre" || n == "ita" || n == "por" ||
        n == "chi" || n == "kor" || n.startsWith("orig")
}

fun voiceLabel(name: String): String = when (name.lowercase()) {
    "" -> "Озвучка AnimeOn"
    "jap" -> "Японская (оригинал)"
    "eng" -> "Английская"
    "ger" -> "Немецкая"
    "spa" -> "Испанская"
    "fre" -> "Французская"
    "ita" -> "Итальянская"
    "por" -> "Португальская"
    "chi" -> "Китайская"
    "kor" -> "Корейская"
    else -> if (name.lowercase().startsWith("orig")) "Оригинал ${name.drop(4)}".trim() else name
}

fun fmtTime(sec: Long): String {
    val s = if (sec < 0) 0 else sec
    val h = s / 3600
    val m = (s % 3600) / 60
    val ss = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
}

fun fmtVotes(v: Int): String = when {
    v >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", v / 1_000_000.0)
    v >= 1000 -> String.format(java.util.Locale.US, "%.1fk", v / 1000.0)
    else -> v.toString()
}

fun fmtRating(r: Double): String = "%.1f".format(r).replace(',', '.')
