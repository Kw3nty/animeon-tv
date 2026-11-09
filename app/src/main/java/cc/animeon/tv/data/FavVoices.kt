package cc.animeon.tv.data

/**
 * The user's favourite voices (site profile "preferred_translations"). The order is the priority: by default the
 * player takes the first favourite that has the needed episode (like the site player).
 */
object FavVoices {
    val list: List<String> get() = Session.user?.favVoices ?: emptyList()
    val limit: Int get() = Session.user?.favLimit ?: 3

    fun index(name: String): Int = list.indexOfFirst { it.equals(name.trim(), ignoreCase = true) }

    /** Favourites first (in their order), the rest keep the site order. */
    fun ordered(voices: List<Voice>): List<Voice> =
        voices.withIndex()
            .sortedWith(compareBy({ index(it.value.name).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.index }))
            .map { it.value }

    /** First favourite that has [ep] (or any episode when [ep] is null). */
    fun best(voices: List<Voice>, ep: Int? = null): Voice? {
        for (f in list) {
            val v = voices.firstOrNull { it.name.equals(f, ignoreCase = true) } ?: continue
            if (if (ep != null) ep in v.episodes else v.episodes.isNotEmpty()) return v
        }
        return null
    }

    private fun all(): List<String> = Session.user?.favAll ?: emptyList()

    private fun fail(e: Exception): String =
        if ((e as? ApiException)?.code == 429) "Слишком часто — попробуйте через пару секунд" else "Не удалось сохранить любимые озвучки"

    /** Adds the voice to the end of the favourites or removes it. Returns the message for the user. */
    suspend fun toggle(name: String): String = try {
        val cur = all()
        val i = cur.indexOfFirst { it.equals(name, ignoreCase = true) }
        if (i < 0 && list.size >= limit) {
            "Любимых озвучек может быть не больше $limit"
        } else {
            Repo.setFavVoices(if (i >= 0) cur.filterIndexed { j, _ -> j != i } else cur + name)
            if (i >= 0) "«${voiceLabel(name)}» убрана из любимых"
            else "«${voiceLabel(name)}» в любимых · №${index(name).coerceAtLeast(0) + 1}"
        }
    } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
        fail(e)
    }

    suspend fun makeFirst(name: String): String = try {
        Repo.setFavVoices(listOf(name) + all().filterNot { it.equals(name, ignoreCase = true) })
        "«${voiceLabel(name)}» теперь первая"
    } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
        fail(e)
    }
}
