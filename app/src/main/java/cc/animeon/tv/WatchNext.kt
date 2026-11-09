package cc.animeon.tv

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import cc.animeon.tv.data.HistoryItem
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Repo
import cc.animeon.tv.ui.LinkActivity

/**
 * Home-screen "continue watching" cards (TvProvider, raw column names keep us free of the tvprovider library):
 *  - the system Watch Next row ("Продолжить просмотр"/"Play next" on Android TV; Google TV shows it only for verified partners),
 *  - our own preview channel row "AnimeOn TV" with the same cards - this one is shown by Google TV too.
 * One card per title (internal_provider_id = anime id).
 */
object WatchNext {
    private const val TAG = "AnimeOnWatchNext"
    private val URI: Uri = Uri.parse("content://android.media.tv/watch_next_program")
    private val CHANNELS: Uri = Uri.parse("content://android.media.tv/channel")
    private val PREVIEW: Uri = Uri.parse("content://android.media.tv/preview_program")
    private const val CHANNEL_KEY = "continue2"
    private const val TYPE_TV_EPISODE = 3
    private const val TYPE_MOVIE = 0
    private const val WATCH_NEXT_CONTINUE = 0
    private const val WATCH_NEXT_NEXT = 1
    private const val ASPECT_16_9 = 0
    private const val ASPECT_2_3 = 4

    private lateinit var ctx: Context
    private var channelId = -1L

    fun init(c: Context) {
        ctx = c.applicationContext
    }

    private val supported get() = Build.VERSION.SDK_INT >= 26 && ::ctx.isInitialized

    data class Entry(
        val animeId: String,
        val slug: String,
        val title: String,
        val image: String,
        val wide: Boolean,
        val ep: Int,
        val voice: String,
        val posSec: Long,
        val durSec: Long,
        val next: Boolean,
        val engagedAt: Long,
    )

    private class Row(val id: Long, val browsable: Boolean, val at: Long)

    /** After local playback: (re)shows the card, even if the user removed it from the row before. */
    @Synchronized
    fun publish(e: Entry) {
        if (!supported) return
        try {
            upsert(e, fromUser = true)
        } catch (t: Throwable) {
            Log.w(TAG, "publish ${e.animeId}: $t")
        }
    }

    @Synchronized
    fun remove(animeId: String) {
        if (!supported) return
        try {
            rows()[animeId]?.let { delete(URI, it.id) }
            channelRows()[animeId]?.let { delete(PREVIEW, it.id) }
            Log.i(TAG, "removed $animeId")
        } catch (t: Throwable) {
            Log.w(TAG, "remove: $t")
        }
    }

    /** Logout: the row must not keep the previous account's titles. */
    @Synchronized
    fun clear() {
        if (!supported) return
        try {
            rows().values.forEach { delete(URI, it.id) }
            channelRows().values.forEach { delete(PREVIEW, it.id) }
            Log.i(TAG, "cleared")
        } catch (t: Throwable) {
            Log.w(TAG, "clear: $t")
        }
    }

    /** Mirrors the site history (also watched on other devices) into the row. */
    @Synchronized
    fun sync(items: List<HistoryItem>) {
        if (!supported) return
        try {
            val now = System.currentTimeMillis()
            val keep = HashSet<String>()
            Log.i(TAG, "sync: " + items.take(12).joinToString { "${it.anime.id}/${it.anime.slug}/ep${it.episode}" })
            Log.i(TAG, "channel before: " + channelRows().entries.joinToString { "${it.key}#${it.value.id}" })
            items.take(12).forEachIndexed { i, h ->
                val a = h.anime
                keep += a.id
                val next = h.completed
                if (!next && h.position < 10) return@forEachIndexed
                val img = h.shot.ifEmpty { a.backdrop }
                val dur = Prefs.localDur(a.id, h.episode).takeIf { it > 0 } ?: detailsDur(a.key)
                val at = Repo.parseIso(h.updated).takeIf { it in 1..now } ?: (now - (i + 1) * 60_000L)
                upsert(
                    Entry(
                        a.id, a.slug, a.title, img.ifEmpty { a.poster }, img.isNotEmpty(),
                        if (next) h.episode + 1 else h.episode, h.translation,
                        if (next) 0 else h.position, dur, next, at,
                    ),
                    fromUser = false,
                )
            }
            // finished titles / no longer in the history (fresh local cards may not have reached the site yet)
            for ((id, r) in rows()) if (id !in keep && r.at < now - 15 * 60_000L) delete(URI, r.id)
            for ((id, r) in channelRows()) if (id !in keep && r.at < now - 15 * 60_000L) delete(PREVIEW, r.id)
        } catch (t: Throwable) {
            Log.w(TAG, "sync: $t")
        }
    }

    private fun detailsDur(key: String): Long {
        val m = Repo.cachedDetails(key)?.duration ?: 0
        return if (m in 1..300) m * 60L else 0L
    }

    private fun rows(): Map<String, Row> = query(URI, URI, "last_engagement_time_utc_millis")

    /** cards of our channel; "weight" holds the engagement time in seconds since 2023 */
    private fun channelRows(): Map<String, Row> {
        val ch = channel(create = false)
        if (ch <= 0) return emptyMap()
        return query(PREVIEW.buildUpon().appendQueryParameter("channel", ch.toString()).build(), PREVIEW, "weight")
    }

    private fun query(uri: Uri, base: Uri, timeCol: String): Map<String, Row> {
        val m = HashMap<String, Row>()
        ctx.contentResolver.query(uri, arrayOf("_id", "internal_provider_id", "browsable", timeCol), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val pid = c.getString(1) ?: continue
                if (m.containsKey(pid)) {
                    Log.i(TAG, "duplicate card $pid #${c.getLong(0)} in $base")
                    delete(base, c.getLong(0)) // duplicate card of the same title
                    continue
                }
                val at = c.getLong(3).let { if (base == PREVIEW) (it + EPOCH) * 1000 else it }
                m[pid] = Row(c.getLong(0), c.getInt(2) != 0, at)
            }
        }
        return m
    }

    private const val EPOCH = 1_672_531_200L // 2023-01-01, keeps "weight" within Int

    private fun delete(base: Uri, rowId: Long) {
        ctx.contentResolver.delete(ContentUris.withAppendedId(base, rowId), null, null)
    }

    /** Our preview channel (created on first use, the first channel of an app is made visible by the system). */
    private fun channel(create: Boolean = true): Long {
        if (channelId > 0) return channelId
        // only our own channels (TvProvider limits apps to their own rows anyway)
        ctx.contentResolver.query(
            CHANNELS, arrayOf("_id", "internal_provider_id", "package_name"), null, null, null, // a selection is not allowed for regular apps
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(2) != ctx.packageName) continue
                if (c.getString(1) == CHANNEL_KEY) channelId = c.getLong(0)
                else if (create) delete(CHANNELS, c.getLong(0)) // our channel from an older version
            }
        }
        if (channelId > 0 || !create) return channelId
        val app = Intent(ctx, cc.animeon.tv.ui.MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
        val cv = ContentValues().apply {
            put("type", "TYPE_PREVIEW")
            put("display_name", "Продолжить просмотр")
            put("app_link_intent_uri", app.toUri(Intent.URI_INTENT_SCHEME))
            put("internal_provider_id", CHANNEL_KEY)
        }
        val uri = ctx.contentResolver.insert(CHANNELS, cv) ?: return -1
        channelId = ContentUris.parseId(uri)
        try {
            val bmp = android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.brand_cat)
            ctx.contentResolver.openOutputStream(android.media.tv.TvContract.buildChannelLogoUri(channelId))?.use {
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "channel logo: $t")
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) android.media.tv.TvContract.requestChannelBrowsable(ctx, channelId)
        } catch (t: Throwable) {
            Log.w(TAG, "requestChannelBrowsable: $t")
        }
        Log.i(TAG, "channel created $channelId")
        return channelId
    }

    /** Creates our home-screen channel (the launcher shows the first channel it is told about after install). */
    @Synchronized
    fun initChannel(): Long = if (supported) try {
        channel().also { id ->
            // the launcher has just (re)started: ask again for an existing channel too
            if (id > 0 && Build.VERSION.SDK_INT >= 26) android.media.tv.TvContract.requestChannelBrowsable(ctx, id)
        }
    } catch (t: Throwable) {
        Log.w(TAG, "initChannel: $t")
        -1
    } else -1

    /** Our channel when it exists but is not on the home screen yet (Google TV asks the user with a system dialog). */
    @Synchronized
    fun hiddenChannel(): Long {
        if (!supported) return -1
        return try {
            val ch = channel(create = false)
            if (ch <= 0) -1
            else ctx.contentResolver.query(ContentUris.withAppendedId(CHANNELS, ch), arrayOf("browsable"), null, null, null)
                ?.use { c -> if (c.moveToFirst() && c.getInt(0) == 0) ch else -1 } ?: -1
        } catch (t: Throwable) {
            Log.w(TAG, "hiddenChannel: $t")
            -1
        }
    }

    private fun intentUri(e: Entry): String =
        Intent(ctx, LinkActivity::class.java).setAction(LinkActivity.ACTION_PLAY)
            .putExtra("id", e.animeId).putExtra("slug", e.slug).putExtra("ep", e.ep)
            .putExtra("voice", e.voice).putExtra("start", if (e.next) 0L else e.posSec)
            .toUri(Intent.URI_INTENT_SCHEME)

    private fun values(e: Entry): ContentValues = ContentValues().apply {
        put("type", TYPE_TV_EPISODE)
        put("title", e.title)
        put("episode_title", "Серия ${e.ep}")
        put("episode_display_number", e.ep.toString())
        put("short_description", if (e.next) "Следующая серия · ${e.ep}" else "Серия ${e.ep}")
        if (e.image.isNotEmpty()) {
            put("poster_art_uri", e.image)
            put("poster_art_aspect_ratio", if (e.wide) ASPECT_16_9 else ASPECT_2_3)
        }
        put("last_playback_position_millis", if (e.next) 0 else (e.posSec * 1000).toInt())
        if (e.durSec > 0) put("duration_millis", (e.durSec * 1000).toInt())
        put("intent_uri", intentUri(e))
        put("internal_provider_id", e.animeId)
    }

    private fun upsert(e: Entry, fromUser: Boolean) {
        if (e.title.isEmpty() || e.ep <= 0) return
        val cr = ctx.contentResolver
        // 1) system Watch Next row
        val cur = rows()[e.animeId]
        // the site copy never overrides a newer local card or brings back one the user removed
        if (!(cur != null && !fromUser && (!cur.browsable || cur.at > e.engagedAt))) {
            val cv = values(e).apply {
                put("watch_next_type", if (e.next) WATCH_NEXT_NEXT else WATCH_NEXT_CONTINUE)
                put("last_engagement_time_utc_millis", e.engagedAt)
            }
            if (cur != null && cur.browsable) cr.update(ContentUris.withAppendedId(URI, cur.id), cv, null, null)
            else {
                if (cur != null) delete(URI, cur.id)
                cr.insert(URI, cv)
            }
        }
        // 2) our channel row
        val ch = channel()
        if (ch > 0) {
            val pc = channelRows()[e.animeId]
            if (!(pc != null && !fromUser && pc.at > e.engagedAt)) {
                val cv = values(e).apply {
                    put("channel_id", ch)
                    put("type", TYPE_MOVIE) // Google TV skips channel cards of other types (as SmartTube/LAMPA do)
                    put("content_id", e.animeId)
                    put("weight", (e.engagedAt / 1000 - EPOCH).toInt())
                }
                if (pc != null && pc.browsable) cr.update(ContentUris.withAppendedId(PREVIEW, pc.id), cv, null, null)
                else {
                    if (pc != null) delete(PREVIEW, pc.id)
                    cr.insert(PREVIEW, cv)
                }
            }
        }
        Log.i(TAG, "${if (cur != null) "update" else "insert"} ${e.slug} ep=${e.ep} pos=${e.posSec} next=${e.next} user=$fromUser ch=$ch")
    }
}
