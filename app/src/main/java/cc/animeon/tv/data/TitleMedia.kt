package cc.animeon.tv.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

data class Still(val url: String, val backup: String? = null)

internal fun imagePaths(raw: Any?): List<String> {
    val values = when (raw) {
        is JSONArray -> List(raw.length()) { raw.opt(it) }
        is String -> if (raw.trimStart().startsWith('[')) {
            attempt { imagePaths(JSONArray(raw)) }.getOrElse { strList(raw) }
        } else listOf(raw)
        is JSONObject -> listOf(raw)
        else -> emptyList()
    }
    return values.mapNotNull { value ->
        val path = when (value) {
            is JSONObject -> value.str("original").ifBlank { value.str("url") }.ifBlank { value.str("src") }
            is String -> value
            else -> return@mapNotNull null
        }.trim()
        path.takeIf { it.isNotBlank() && it != "null" && !it.startsWith('$') }
    }.distinct()
}

/** Keep the same frame and replacement at every size, including in the full-screen viewer. */
internal fun gallery(stills: List<String>, episodes: Map<Int, List<String>>): List<Still> {
    val originals = stills.distinct().take(12)
    val frames = episodes.toSortedMap().values.asSequence().flatten()
        .filterNot { it in originals }.distinct().take(12).toList()
    if (originals.isEmpty()) return frames.map { Still(it) }
    return originals.mapIndexed { index, url -> Still(url, frames.getOrNull(index)) }
}

private val videoId = Regex("[a-zA-Z0-9_-]{11}")

internal fun youtubeId(raw: String): String? {
    val text = raw.trim()
    if (videoId.matches(text)) return text
    val url = (if (text.startsWith("//")) "https:$text" else text).toHttpUrlOrNull() ?: return null
    val parts = url.pathSegments
    val id = when (url.host.removePrefix("www.")) {
        "youtu.be" -> parts.firstOrNull()
        "youtube.com", "m.youtube.com", "youtube-nocookie.com" -> when (parts.firstOrNull()) {
            "watch" -> url.queryParameter("v")
            "embed", "shorts", "live" -> parts.getOrNull(1)
            else -> null
        }
        else -> null
    }
    return id?.takeIf(videoId::matches)
}
