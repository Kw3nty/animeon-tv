package cc.animeon.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import kotlin.random.Random

/** Persistent settings + session storage. */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("animeon", Context.MODE_PRIVATE)
        val old = sp.getString("origin", null)
        val migrated = Mirrors.migrate(old)
        val selected = migrated?.let(::normalizeOrigin)
        if (selected != old) sp.edit().putString("origin", selected).apply()
        if (selected != null && Mirrors.isNumbered(selected) && !sp.contains("autoMirror")) {
            selectOrigin(selected, automatic = true)
        }
    }

    val defaultOrigins = listOf(Mirrors.PRIMARY, Mirrors.BUILT_IN, Mirrors.API)
    val discoveredOrigin: String? get() = sp.getString("discoveredOrigin", null)?.takeIf(Mirrors::isNumbered)
    val autoMirror: Boolean get() = sp.getBoolean("autoMirror", true) && (origin in defaultOrigins || origin == discoveredOrigin)

    fun selectOrigin(value: String, automatic: Boolean) {
        val edit = sp.edit().putBoolean("autoMirror", automatic).putString("origin", value)
        if (automatic && Mirrors.isNumbered(value)) edit.putString("discoveredOrigin", value)
        edit.apply()
    }

    var customOrigins: List<String>
        get() = sp.getString("custom_origins", "")?.split(",")?.mapNotNull(::normalizeOrigin)
            ?.filter { it !in defaultOrigins && it != discoveredOrigin } ?: emptyList()
        set(list) = sp.edit().putString("custom_origins", list.distinct().joinToString(",")).apply()

    val origins: List<String>
        get() = (defaultOrigins + listOfNotNull(discoveredOrigin) + customOrigins).distinct()

    fun normalizeOrigin(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "https://$s"
        }
        val url = s.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || BlackAccess.isClub(url.host)) return null
        return url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')
    }

    fun addCustomOrigin(raw: String): String? {
        val norm = normalizeOrigin(raw) ?: return null
        if (norm in origins) return norm
        val list = (customOrigins + norm).distinct()
        customOrigins = list
        return norm
    }

    fun removeCustomOrigin(origin: String) {
        val norm = normalizeOrigin(origin) ?: origin
        customOrigins = customOrigins.filterNot { it.equals(norm, ignoreCase = true) }
        clearSession(norm)
        Net.hostFor(norm).let { Net.jar.clearForHost(it) }
        if (this.origin.equals(norm, ignoreCase = true)) {
            this.origin = defaultOrigins[0]
        }
    }

    fun clearCustomOrigins() {
        for (o in customOrigins) {
            clearSession(o)
            Net.hostFor(o).let { Net.jar.clearForHost(it) }
        }
        customOrigins = emptyList()
        if (origin !in defaultOrigins && origin != discoveredOrigin) {
            origin = defaultOrigins[0]
        }
    }

    var origin: String
        get() {
            val cur = sp.getString("origin", null)
            if (cur != null) {
                if (cur in defaultOrigins || cur == discoveredOrigin || cur in customOrigins) return cur
            }
            return defaultOrigins[0]
        }
        private set(v) = selectOrigin(v, automatic = false)

    var autoSkip: Boolean
        get() = sp.getBoolean("autoSkip", false)
        set(v) = sp.edit().putBoolean("autoSkip", v).apply()

    var audioDrc: Boolean
        get() = sp.getBoolean("audioDrc", false)
        set(v) = sp.edit().putBoolean("audioDrc", v).apply()

    var autoNext: Boolean
        get() = sp.getBoolean("autoNext", true)
        set(v) = sp.edit().putBoolean("autoNext", v).apply()

    /** 0 = auto, otherwise max video height. */
    var quality: Int
        get() = sp.getInt("quality", 0)
        set(v) = sp.edit().putInt("quality", v).apply()

    /** Preferred player: [PlayerSource.ANIMEON] (the site's own; needs an account) or [PlayerSource.KODIK]. */
    var player: String
        get() = if (sp.getString("player", "") == PlayerSource.KODIK) PlayerSource.KODIK else PlayerSource.ANIMEON
        set(v) = sp.edit().putString("player", v).apply()

    var heroVideo: Boolean
        get() = sp.getBoolean("heroVideo", true)
        set(v) = sp.edit().putBoolean("heroVideo", v).apply()

    const val RU_FORCED = "ru_forced"

    /** Preferred subtitle language, RU_FORCED or "" for off. */
    var subtitles: String
        get() = sp.getString("subs", "") ?: ""
        set(v) = sp.edit().putString("subs", v).apply()

    // ---- self-update (GitHub Releases) ----
    /** check GitHub for a new version on launch */
    var autoUpdate: Boolean
        get() = sp.getBoolean("autoUpdate", true)
        set(v) = sp.edit().putBoolean("autoUpdate", v).apply()

    var updateCheckedAt: Long
        get() = sp.getLong("updateCheckedAt", 0L)
        set(v) = sp.edit().putLong("updateCheckedAt", v).apply()

    /** version the user chose to skip in the update dialog */
    var skipVersion: String
        get() = sp.getString("skipVersion", "") ?: ""
        set(v) = sp.edit().putString("skipVersion", v).apply()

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

    // ---- session (persisted per-mirror) ----
    fun hostKey(origin: String): String = try {
        val u = if (origin.contains("://")) origin else "https://$origin"
        val h = android.net.Uri.parse(u).host
        h?.lowercase() ?: origin.lowercase().replace(Regex("[^a-z0-9.-]"), "_")
    } catch (_: Exception) {
        origin.lowercase().replace(Regex("[^a-z0-9.-]"), "_")
    }

    fun tokenFor(origin: String): String {
        val h = hostKey(origin)
        val t = sp.getString("token_$h", null)
        if (t != null) return t
        if (h == hostKey(defaultOrigins[0])) {
            val legacy = sp.getString("token", "") ?: ""
            if (legacy.isNotEmpty()) {
                setTokenFor(origin, legacy)
                return legacy
            }
        }
        return ""
    }

    fun setTokenFor(origin: String, v: String) {
        val h = hostKey(origin)
        val e = sp.edit().putString("token_$h", v)
        if (h == hostKey(defaultOrigins[0])) e.putString("token", v)
        e.apply()
    }

    fun authModeFor(origin: String): String {
        val h = hostKey(origin)
        val m = sp.getString("authMode_$h", null)
        if (m != null) return m
        if (h == hostKey(defaultOrigins[0])) {
            val legacy = sp.getString("authMode", "") ?: ""
            if (legacy.isNotEmpty()) {
                setAuthModeFor(origin, legacy)
                return legacy
            }
        }
        return ""
    }

    fun setAuthModeFor(origin: String, v: String) {
        val h = hostKey(origin)
        val e = sp.edit().putString("authMode_$h", v)
        if (h == hostKey(defaultOrigins[0])) e.putString("authMode", v)
        e.apply()
    }

    fun userJsonFor(origin: String): String {
        val h = hostKey(origin)
        val u = sp.getString("user_$h", null)
        if (u != null) return u
        if (h == hostKey(defaultOrigins[0])) {
            val legacy = sp.getString("user", "") ?: ""
            if (legacy.isNotEmpty()) {
                setUserJsonFor(origin, legacy)
                return legacy
            }
        }
        return ""
    }

    fun setUserJsonFor(origin: String, v: String) {
        val h = hostKey(origin)
        val e = sp.edit().putString("user_$h", v)
        if (h == hostKey(defaultOrigins[0])) e.putString("user", v)
        e.apply()
    }

    var token: String
        get() = tokenFor(origin)
        set(v) = setTokenFor(origin, v)

    /** "" (guest), "password" or "tv". */
    var authMode: String
        get() = authModeFor(origin)
        set(v) = setAuthModeFor(origin, v)

    var userJson: String
        get() = userJsonFor(origin)
        set(v) = setUserJsonFor(origin, v)

    val fp: String
        get() {
            val cur = sp.getString("fp", null)
            if (!cur.isNullOrEmpty()) return cur
            val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
            val v = (1..32).map { abc[Random.nextInt(abc.length)] }.joinToString("")
            sp.edit().putString("fp", v).apply()
            return v
        }

    fun clearSession(origin: String = Prefs.origin) {
        val h = hostKey(origin)
        val e = sp.edit().remove("token_$h").remove("authMode_$h").remove("user_$h")
        if (h == hostKey(defaultOrigins[0])) {
            e.remove("token").remove("authMode").remove("user")
        }
        e.apply()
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
        version++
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
        val cur = Prefs.origin
        Prefs.clearSession(cur)
        Net.hostFor(cur).let { Net.jar.clearForHost(it) }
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
