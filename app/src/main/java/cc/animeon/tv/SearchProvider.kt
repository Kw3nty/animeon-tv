package cc.animeon.tv

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.util.Log
import cc.animeon.tv.data.CatalogQuery
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.kindLabel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Results for the system (voice) search of Android TV: titles from the site catalog. */
class SearchProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val cols = arrayOf(
            BaseColumns._ID,
            SearchManager.SUGGEST_COLUMN_TEXT_1,
            SearchManager.SUGGEST_COLUMN_TEXT_2,
            SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE,
            SearchManager.SUGGEST_COLUMN_CONTENT_TYPE,
            SearchManager.SUGGEST_COLUMN_PRODUCTION_YEAR,
            SearchManager.SUGGEST_COLUMN_INTENT_DATA_ID,
        )
        val out = MatrixCursor(cols)
        val q = (selectionArgs?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.takeIf { it != SearchManager.SUGGEST_URI_PATH_QUERY } ?: "").trim()
        if (q.length < 2) return out
        val limit = uri.getQueryParameter(SearchManager.SUGGEST_PARAMETER_LIMIT)?.toIntOrNull()?.coerceIn(1, 30) ?: 12
        App.ready.await(5, java.util.concurrent.TimeUnit.SECONDS)
        val items = try {
            runBlocking { withTimeout(8_000) { Repo.catalog(CatalogQuery(sort = "", search = q), 1, limit).items } }
        } catch (e: Exception) {
            Log.w("AnimeOnSearch", "search '$q': $e")
            emptyList()
        }
        items.forEachIndexed { i, a ->
            val sub = listOfNotNull(a.year.takeIf { it > 0 }?.toString(), kindLabel(a.kind).ifEmpty { null }).joinToString(" · ")
            out.addRow(arrayOf<Any?>(i, a.title, sub, a.poster, "video/mp4", a.year.takeIf { it > 0 }, a.key))
        }
        Log.i("AnimeOnSearch", "search '$q': ${items.size}")
        return out
    }

    override fun getType(uri: Uri): String = SearchManager.SUGGEST_MIME_TYPE
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
