package cc.animeon.tv

import android.app.Application
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves the stack trace of an uncaught exception so the next launch can show it (text + QR code):
 * testers on other TVs usually cannot send logcat.
 */
object CrashLog {
    private var file: File? = null

    /** Where the user was (screen / route), updated by the UI. */
    @Volatile var where: String = ""

    fun install(app: Application) {
        file = File(app.filesDir, "last_crash.txt")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                file?.writeText(buildString {
                    appendLine("AnimeOn TV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) | ${Build.SUPPORTED_ABIS.joinToString(",")}")
                    appendLine(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + " | thread " + t.name + " | " + where)
                    append(sw.toString().take(30000))
                })
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun pending(): String? = runCatching { file?.takeIf { it.exists() }?.readText() }.getOrNull()?.ifBlank { null }

    fun clear() {
        runCatching { file?.delete() }
    }

    /** Short form for a QR code: header, exception lines and the most useful frames. */
    fun compact(full: String, max: Int = 900): String {
        val lines = full.lines()
        val out = StringBuilder()
        var framesAfterHeader = 0
        for ((i, raw) in lines.withIndex()) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            if (i >= 3 && s.first().isDigit()) continue // Compose "possible fixes" hints
            val frame = s.startsWith("at ")
            val keep = when {
                i < 3 -> true
                !frame -> !s.startsWith("...")
                s.contains("cc.animeon") -> true
                else -> framesAfterHeader < 6
            }
            framesAfterHeader = if (frame) framesAfterHeader + 1 else 0
            if (!keep) continue
            val line = s.removePrefix("at ").replace("androidx.compose.", "a.c.").replace("java.lang.", "j.l.").take(160)
            if (out.length + line.length + 1 > max) break
            out.append(line).append('\n')
        }
        return out.toString().trimEnd()
    }
}
