package cc.animeon.tv

import android.app.ActivityManager
import android.content.Context
import java.io.File

/**
 * Lite mode for weak TV SoCs (Cortex-A35/A53/A7 class, e.g. Amlogic S905Y4):
 * no focus glow (blurred shadow), no image crossfade, RGB_565 bitmaps, no rail width animation.
 */
object Perf {
    @Volatile var lite = false
        private set

    private val weakParts = setOf("0xd04", "0xd03", "0xc07", "0xc05", "0xc09")

    fun init(ctx: Context) {
        lite = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            if (am.isLowRamDevice) return@runCatching true
            val parts = File("/proc/cpuinfo").readLines()
                .filter { it.startsWith("CPU part") }
                .map { it.substringAfter(':').trim().lowercase() }
                .toSet()
            parts.isNotEmpty() && parts.all { it in weakParts }
        }.getOrDefault(false)
        android.util.Log.i("AnimeOnPerf", "lite=$lite")
    }
}
