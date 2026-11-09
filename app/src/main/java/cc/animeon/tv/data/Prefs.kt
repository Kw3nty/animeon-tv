package cc.animeon.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import kotlin.random.Random

/** Persistent settings + session storage. */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("animeon", Context.MODE_PRIVATE)
    }

    val origins = listOf("https://animeon.cc", "https://v2.animeon.co", "https://api.animeon.cloud")

    var origin: String
        get() = sp.getString("origin", null)?.takeIf { it in origins } ?: origins[0]
        set(v) = sp.edit().putString("origin", v).apply()

    var autoSkip: Boolean
        get() = sp.getBoolean("autoSkip", false)
        set(v) = sp.edit().putBoolean("autoSkip", v).apply()

    var autoNext: Boolean
        get() = sp.getBoolean("autoNext", true)
        set(v) = sp.edit().putBoolean("autoNext", v).apply()

    /** 0 = auto, otherwise max video height. */
    var quality: Int
        get() = sp.getInt("quality", 0)
        set(v) = sp.edit().putInt("quality", v).apply()

    var heroVideo: Boolean
        get() = sp.getBoolean("heroVideo", true)
        set(v) = sp.edit().putBoolean("heroVideo", v).apply()

    /** Preferred subtitle language ("" = off). */
    var subtitles: String
        get() = sp.getString("subs", "") ?: ""
        set(v) = sp.edit().putString("subs", v).apply()

    fun voiceFor(animeId: String): String = sp.getString("voice_$animeId", "") ?: ""
    fun setVoiceFor(animeId: String, voice: String) = sp.edit().putString("voice_$animeId", voice).apply()

    var lastVoice: String
        get() = sp.getString("lastVoice", "") ?: ""
        set(v) = sp.edit().putString("lastVoice", v).apply()

    fun localPos(animeId: String, ep: Int): Long = sp.getLong("pos_${animeId}_$ep", 0L)
    fun localDur(animeId: String, ep: Int): Long = sp.getLong("dur_${animeId}_$ep", 0L)
    fun setLocalPos(animeId: String, ep: Int, posSec: Long, durSec: Long) {
        sp.edit().putLong("pos_${animeId}_$ep", posSec).putLong("dur_${animeId}_$ep", durSec)
            .putInt("lastEp_$animeId", ep).apply()
    }
    fun lastEp(animeId: String): Int = sp.getInt("lastEp_$animeId", 0)

    // ---- session ----
    var token: String
        get() = sp.getString("token", "") ?: ""
        set(v) = sp.edit().putString("token", v).apply()

    /** "" (guest), "password" or "tv". */
    var authMode: String
        get() = sp.getString("authMode", "") ?: ""
        set(v) = sp.edit().putString("authMode", v).apply()

    var userJson: String
        get() = sp.getString("user", "") ?: ""
        set(v) = sp.edit().putString("user", v).apply()

    val fp: String
        get() {
            val cur = sp.getString("fp", null)
            if (!cur.isNullOrEmpty()) return cur
            val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
            val v = (1..32).map { abc[Random.nextInt(abc.length)] }.joinToString("")
            sp.edit().putString("fp", v).apply()
            return v
        }

    fun clearSession() {
        sp.edit().remove("token").remove("authMode").remove("user").apply()
    }
}

data class User(
    val id: String, val name: String, val avatar: String, val level: Int, val xp: Int, val premium: Boolean,
    /** favourite voices in use (the site applies the plan limit) */
    val favVoices: List<String> = emptyList(),
    /** all saved favourites (may exceed the limit after Premium ends) */
    val favAll: List<String> = emptyList(),
    val favLimit: Int = 3,
)

/** Observable session state for Compose. */
object Session {
    var version by mutableIntStateOf(0)
        private set
    var user by mutableStateOf<User?>(null)
        private set

    val loggedIn: Boolean get() = Prefs.authMode.isNotEmpty()

    fun load() {
        user = parseUser(Prefs.userJson)
    }

    fun setUser(json: JSONObject?) {
        Prefs.userJson = json?.toString() ?: ""
        user = parseUser(Prefs.userJson)
        version++
    }

    fun changed() {
        version++
    }

    fun expire() {
        Prefs.clearSession()
        Net.jar.clear()
        user = null
        version++
    }

    private fun parseUser(s: String): User? {
        if (s.isEmpty()) return null
        return try {
            val o = JSONObject(s)
            fun names(k: String): List<String>? = o.optJSONArray(k)?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).trim().takeIf { n -> n.isNotEmpty() } }.distinct()
            }
            val lim = o.optInt("preferred_translations_limit", 0).takeIf { it > 0 } ?: if (o.optBoolean("is_premium", false)) 10 else 3
            val all = names("preferred_translations") ?: listOfNotNull(o.str("preferred_translation").takeIf { it.isNotEmpty() })
            User(
                id = o.str("id"),
                name = o.str("username").ifEmpty { o.str("display_name") }.ifEmpty { o.str("name") },
                avatar = Net.abs(o.str("avatar").ifEmpty { o.str("avatar_custom") }),
                level = o.int("level"),
                xp = o.int("xp"),
                premium = o.optBoolean("is_premium", false),
                favVoices = names("preferred_translations_effective") ?: all.take(lim),
                favAll = all,
                favLimit = lim,
            )
        } catch (e: Exception) {
            null
        }
    }
}
