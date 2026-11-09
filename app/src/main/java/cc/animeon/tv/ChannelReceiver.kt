package cc.animeon.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** android.media.tv.action.INITIALIZE_PROGRAMS: the launcher is ready to show our "continue watching" channel. */
class ChannelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("AnimeOnWatchNext", "launcher: ${intent.action}")
        val done = goAsync()
        Thread {
            try {
                WatchNext.init(context)
                val ch = WatchNext.initChannel()
                Log.i("AnimeOnWatchNext", "channel for launcher: $ch")
            } finally {
                done.finish()
            }
        }.start()
    }
}
