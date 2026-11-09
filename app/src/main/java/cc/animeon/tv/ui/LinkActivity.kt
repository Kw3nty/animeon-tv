package cc.animeon.tv.ui

import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * Entry point for the system: Watch Next cards, voice / global search and search result clicks.
 * Lives in its own task and forwards to the single MainActivity (clearing a running player above it).
 */
class LinkActivity : Activity() {
    companion object {
        const val ACTION_PLAY = "cc.animeon.tv.PLAY"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val src = intent
        val out = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            when (src?.action) {
                ACTION_PLAY -> out.setAction(MainActivity.ACTION_PLAY)
                    .putExtra("id", src.getStringExtra("id") ?: "")
                    .putExtra("slug", src.getStringExtra("slug") ?: "")
                    .putExtra("ep", src.getIntExtra("ep", 1))
                    .putExtra("voice", src.getStringExtra("voice") ?: "")
                    .putExtra("start", src.getLongExtra("start", 0L))
                Intent.ACTION_SEARCH, "com.google.android.gms.actions.SEARCH_ACTION" ->
                    out.setAction(MainActivity.ACTION_SEARCH).putExtra("query", src.getStringExtra(SearchManager.QUERY) ?: "")
                // animeon://anime/<slug> from the system search results
                Intent.ACTION_VIEW -> out.setAction(MainActivity.ACTION_OPEN).putExtra("key", src.data?.lastPathSegment ?: "")
            }
            Log.i("AnimeOnLink", "${src?.action} -> ${out.action}")
            startActivity(out)
        } catch (e: Exception) {
            Log.w("AnimeOnLink", "forward failed: $e")
        }
        finish()
    }
}
