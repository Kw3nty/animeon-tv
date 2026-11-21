package cc.animeon.tv.update

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import cc.animeon.tv.BuildConfig
import cc.animeon.tv.data.Net
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.rethrowCancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** A published GitHub release that carries an APK. */
data class Release(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val sha256Url: String?,
    val page: String,
)

sealed interface CheckResult {
    data class Available(val release: Release) : CheckResult
    object UpToDate : CheckResult
    /** The repository is private / missing or has no published release with an APK yet. */
    object NoReleases : CheckResult
    /** Automatic check not due yet (or switched off). */
    object Skipped : CheckResult
    data class Failed(val message: String) : CheckResult
}

/**
 * Self-update from GitHub Releases ([BuildConfig.UPDATE_REPO]).
 *
 * The latest release is read from the public GitHub API without a token. While the repository is private the API
 * answers 404: that is treated as "no releases yet", silently, so the updater starts working on its own as soon as
 * the repository becomes public and has a release with an `.apk` asset (an optional `<apk>.sha256` asset is verified).
 *
 * The API gives an address 60 anonymous requests an hour, and an address is often shared (a VPN, the provider's
 * NAT), so the limit can be used up by other people. When the API refuses or does not answer, the same question
 * is put to the site itself ([BuildConfig.UPDATE_WEB]): see [fromWeb].
 */
object Updater {
    private const val TAG = "AnimeOnUpdate"
    private const val AUTO_INTERVAL = 6 * 60 * 60 * 1000L
    private const val DOWNLOAD_ATTEMPTS = 3
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val GITHUB_API = "https://api.github.com"

    val enabled: Boolean get() = BuildConfig.UPDATE_REPO.isNotBlank()

    var available by mutableStateOf<Release?>(null)
        private set
    /** the update dialog is shown */
    var dialog by mutableStateOf(false)
    /** download progress: null = idle, -1 = unknown size, 0..1 */
    var progress by mutableStateOf<Float?>(null)
        private set
    /** downloaded and verified APK, ready to install */
    var ready by mutableStateOf<File?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var checking by mutableStateOf(false)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { c -> c.proceed(c.request().newBuilder().header("User-Agent", Net.UA).build()) }
            .build()
    }

    /** for the site's /releases/latest: the answer is the address it redirects to, the page itself is not needed */
    private val httpNoRedirect: OkHttpClient by lazy { http.newBuilder().followRedirects(false).followSslRedirects(false).build() }

    // ------------------------------------------------------------------ check

    /** [manual]: from the settings button (ignores the interval, the switch and a skipped version). */
    suspend fun check(ctx: Context, manual: Boolean = false): CheckResult = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext CheckResult.NoReleases
        // the APK of an update that is already installed (or abandoned) is not kept around
        if (progress == null && ready == null) cleanup(ctx.applicationContext)
        if (!manual) {
            if (!Prefs.autoUpdate) return@withContext CheckResult.Skipped
            // debug builds do not auto-check the real GitHub (only a test mock set with -PupdateApi)
            if (BuildConfig.DEBUG && BuildConfig.UPDATE_API == GITHUB_API) return@withContext CheckResult.Skipped
            if (System.currentTimeMillis() - Prefs.updateCheckedAt < AUTO_INTERVAL) return@withContext CheckResult.Skipped
        }
        checking = true
        try {
            checkBlocking(ctx.applicationContext, manual)
        } catch (e: Exception) {
            rethrowCancel(e)
            Log.w(TAG, "check failed: $e")
            CheckResult.Failed("Не удалось проверить обновления: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            checking = false
        }
    }

    private fun checkBlocking(ctx: Context, manual: Boolean): CheckResult {
        var rel: Release? = null
        // why the API gave no answer; null: its answer is final (a release, or nothing is published)
        var failure: String? = null
        try {
            val req = Request.Builder()
                .url("${BuildConfig.UPDATE_API}/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .get().build()
            http.newCall(req).execute().use { r ->
                when {
                    // private / renamed repository or no release yet
                    r.code == 404 -> Log.i(TAG, "no public release yet")
                    r.code == 403 || r.code == 429 -> failure = "GitHub временно ограничил запросы, попробуйте позже"
                    !r.isSuccessful -> failure = "GitHub ответил HTTP ${r.code}"
                    else -> rel = parse(JSONObject(r.body?.string() ?: "{}"))
                }
            }
        } catch (e: IOException) {
            failure = "Не удалось проверить обновления: ${e.message ?: e.javaClass.simpleName}"
        } catch (e: org.json.JSONException) {
            failure = "Не удалось проверить обновления: GitHub ответил непонятно"
        }
        if (failure != null) {
            Log.w(TAG, "API: $failure")
            try {
                rel = fromWeb()
                failure = null
                Log.i(TAG, "latest release from the site: ${rel?.version ?: "none"}")
            } catch (e: IOException) {
                Log.w(TAG, "the site did not answer either: $e")
            }
        }
        failure?.let { return CheckResult.Failed(it) }
        Prefs.updateCheckedAt = System.currentTimeMillis()
        val found = rel ?: return CheckResult.NoReleases
        if (compareVersions(found.version, BuildConfig.VERSION_NAME) <= 0) {
            Log.i(TAG, "up to date: ${BuildConfig.VERSION_NAME}, latest ${found.version}")
            if (ready == null && progress == null) available = null
            return CheckResult.UpToDate
        }
        Log.i(TAG, "update ${found.version} available")
        if (available?.version != found.version) {
            ready = null
            error = null
        }
        available = found
        if (manual || Prefs.skipVersion != found.version) dialog = true
        return CheckResult.Available(found)
    }

    /**
     * The latest release without the API. The site's /releases/latest redirects to the page of the latest release
     * (.../releases/tag/<tag>), the files of a release have fixed addresses (.../releases/download/<tag>/<file>) and
     * the description is in the releases feed. None of this counts against the API limit.
     * Returns null when nothing is published; throws when the site did not answer the question.
     */
    private fun fromWeb(): Release? {
        val base = "${BuildConfig.UPDATE_WEB}/${BuildConfig.UPDATE_REPO}"
        val page = httpNoRedirect.newCall(Request.Builder().url("$base/releases/latest").get().build()).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isRedirect && !r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.header("Location")?.let { r.request.url.resolve(it) } ?: r.request.url
        }
        val seg = page.pathSegments
        // a repository without releases is sent to .../releases
        val tag = seg.lastOrNull()?.takeIf { seg.size >= 2 && seg[seg.size - 2] == "tag" && it.isNotBlank() } ?: return null
        val version = tag.trimStart('v', 'V')
        if (version.isEmpty()) return null
        // not newer than the installed one: nothing else to ask
        if (compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return Release(version, "", "", 0L, null, page.toString())
        // the name the release workflow gives the APK
        val apkUrl = "$base/releases/download/$tag/AnimeOnTV-$version.apk"
        if (!apkUrl.startsWith("https://") && !(BuildConfig.DEBUG && apkUrl.startsWith("http://"))) return null
        // the first byte only: is the APK there and how big it is
        val size = http.newCall(Request.Builder().url(apkUrl).header("Range", "bytes=0-0").get().build()).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?: r.body?.contentLength()?.takeIf { it > 1 } ?: 0L
        }
        val shaUrl = "$apkUrl.sha256"
        // the checksum is optional, as with the API: dropped only when the release certainly has none
        val noSha = runCatching { http.newCall(Request.Builder().url(shaUrl).get().build()).execute().use { it.code == 404 } }.getOrDefault(false)
        val notes = runCatching { webNotes(base, tag) }.getOrElse { Log.w(TAG, "release notes: $it"); "" }
        return Release(version, notes, apkUrl, size, shaUrl.takeUnless { noSha }, page.toString())
    }

    /** The description of the release [tag] from the releases feed. */
    private fun webNotes(base: String, tag: String): String {
        val xml = http.newCall(Request.Builder().url("$base/releases.atom").get().build()).execute().use { r ->
            if (!r.isSuccessful) return ""
            r.body?.string().orEmpty()
        }
        val id = Regex("<id>[^<]*/" + Regex.escape(tag) + "</id>")
        val entry = Regex("<entry>.*?</entry>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.value }
            .firstOrNull { id.containsMatchIn(it) } ?: return ""
        val html = Regex("<content[^>]*>(.*?)</content>", RegexOption.DOT_MATCHES_ALL).find(entry)?.groupValues?.get(1) ?: return ""
        return cleanNotes(htmlToMarkdown(unescape(html)))
    }

    /** The feed carries the description rendered to HTML: back to the few markdown marks [cleanNotes] understands. */
    private fun htmlToMarkdown(html: String): String {
        fun String.tag(rx: String, to: String) = replace(Regex(rx, RegexOption.IGNORE_CASE), to)
        return html.replace(Regex("\\s+"), " ")
            .tag("<hr\\b[^>]*>", "\n---\n")
            .tag("<h[1-6]\\b[^>]*>", "\n\n### ")
            .tag("</h[1-6]>", "\n")
            .tag("<li\\b[^>]*>", "\n- ")
            .tag("<br\\s*/?>", "\n")
            .tag("</?(p|ul|ol|div|blockquote)\\b[^>]*>", "\n")
            .tag("<[^>]+>", "")
            .let { unescape(it) }
            .lines().joinToString("\n") { it.trim() }
    }

    private fun unescape(s: String): String = Regex("&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);").replace(s) { m ->
        val n = m.groupValues[1]
        val code = when {
            n.startsWith("#x") || n.startsWith("#X") -> n.drop(2).toIntOrNull(16)
            n.startsWith("#") -> n.drop(1).toIntOrNull()
            else -> null
        }
        when {
            code != null -> runCatching { String(Character.toChars(code)) }.getOrNull()
            else -> when (n) {
                "lt" -> "<"
                "gt" -> ">"
                "amp" -> "&"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                else -> null
            }
        } ?: m.value
    }

    private fun parse(o: JSONObject): Release? {
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val tag = o.optString("tag_name").trim()
        val version = tag.trimStart('v', 'V')
        if (version.isEmpty()) return null
        val assets = o.optJSONArray("assets") ?: return null
        val list = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
        val apks = list.filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
        val apk = apks.firstOrNull { it.optString("name").contains("AnimeOnTV", ignoreCase = true) } ?: apks.firstOrNull()
            ?: return null
        val apkName = apk.optString("name")
        val sha = list.firstOrNull { it.optString("name").equals("$apkName.sha256", ignoreCase = true) }
            ?: list.firstOrNull { it.optString("name").endsWith(".sha256", ignoreCase = true) }
        return Release(
            version = version,
            notes = o.optString("body").let { cleanNotes(it) },
            apkUrl = apk.optString("browser_download_url"),
            apkSize = apk.optLong("size", 0L),
            sha256Url = sha?.optString("browser_download_url")?.takeIf { it.isNotEmpty() },
            page = o.optString("html_url"),
        ).takeIf { it.apkUrl.startsWith("https://") || (BuildConfig.DEBUG && it.apkUrl.startsWith("http://")) }
    }

    /** Release notes for a TV screen: the Russian part (before "---"), without markdown noise. */
    private fun cleanNotes(body: String): String {
        val ru = body.replace("\r", "").substringBefore("\n---").lines()
        // "### Установка" and below is for a new install: whoever reads this in the app already has it
        val end = ru.indexOfFirst { Regex("^#{1,6}\\s*Установка\\s*$").matches(it.trim()) }.let { if (it < 0) ru.size else it }
        return ru.take(end)
            // "## AnimeON TV 1.3.0": the dialog title already says it
            .filterNot { Regex("^#{1,6}\\s*AnimeON TV\\b.*", RegexOption.IGNORE_CASE).matches(it.trim()) }
            .map { l ->
                l.trim()
                    .replace(Regex("^#{1,6}\\s*"), "")
                    .replace(Regex("^[-*]\\s+"), "• ")
                    .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
                    .replace("**", "").replace("`", "")
            }
            .filterNot { it.startsWith("Полный список изменений") }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    /** 1.2.10 > 1.2.9; "v" prefixes and "-suffixes" are ignored. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.trimStart('v', 'V').substringBefore('-').substringBefore('+')
            .split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun skipCurrent() {
        available?.let { Prefs.skipVersion = it.version }
        dismiss()
    }

    fun dismiss() {
        dialog = false
    }

    // ------------------------------------------------------------------ download

    private fun dir(ctx: Context): File =
        // Android 6 installer cannot open content:// URIs: there the APK goes to the app's external cache as a file://
        if (Build.VERSION.SDK_INT >= 24) File(ctx.cacheDir, "updates")
        else File(ctx.externalCacheDir ?: ctx.cacheDir, "updates")

    private fun cleanup(ctx: Context) {
        runCatching { dir(ctx).listFiles()?.forEach { it.delete() } }
    }

    fun startDownload(ctx: Context) {
        val rel = available ?: return
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        error = null
        ready = null
        progress = -1f
        job = scope.launch {
            try {
                val f = download(app, rel)
                ready = f
                progress = null
                install(app)
            } catch (e: Exception) {
                progress = null
                if (e is kotlinx.coroutines.CancellationException) return@launch
                Log.w(TAG, "download failed", e)
                error = e.message?.takeIf { it.isNotBlank() } ?: "Не удалось скачать обновление"
            }
        }
    }

    fun cancelDownload() {
        job?.cancel()
        job = null
        progress = null
    }

    private suspend fun download(ctx: Context, rel: Release): File {
        val d = dir(ctx).apply { mkdirs() }
        d.listFiles()?.forEach { it.delete() }
        val tmp = File(d, "AnimeOnTV-${rel.version}.apk.part")
        val out = File(d, "AnimeOnTV-${rel.version}.apk")
        try {
            // a dropped connection (TV Wi-Fi, CDN hiccup) is retried a few times before giving up
            var hash = ""
            for (attempt in 1..DOWNLOAD_ATTEMPTS) {
                try {
                    hash = fetchApk(rel, tmp)
                    break
                } catch (e: HttpStatusException) {
                    throw IOException("Не удалось скачать обновление (HTTP ${e.code})")
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    Log.w(TAG, "download attempt $attempt failed: $e")
                    if (attempt == DOWNLOAD_ATTEMPTS) throw IOException("Не удалось скачать обновление: проверьте подключение и попробуйте ещё раз")
                    progress = -1f
                    kotlinx.coroutines.delay(1500L * attempt)
                }
            }
            rel.sha256Url?.let { url ->
                val expected = http.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("Не удалось получить контрольную сумму (HTTP ${r.code})")
                    (r.body?.string() ?: "").trim().split(Regex("\\s+")).firstOrNull().orEmpty().lowercase()
                }
                if (expected.length == 64 && expected != hash) throw IOException("Контрольная сумма файла не совпала, попробуйте ещё раз")
            }
            verifyPackage(ctx, tmp)
            if (!tmp.renameTo(out)) throw IOException("Не удалось сохранить файл обновления")
            if (Build.VERSION.SDK_INT < 24) out.setReadable(true, false)
            Log.i(TAG, "downloaded ${out.name} sha256=$hash")
            return out
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")

    /** Streams the APK into [tmp] with progress; returns its SHA-256. */
    private suspend fun fetchApk(rel: Release, tmp: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(rel.apkUrl).get().build()).execute().use { r ->
            if (!r.isSuccessful) throw HttpStatusException(r.code)
            val body = r.body ?: throw IOException("empty body")
            val total = body.contentLength().takeIf { it > 0 } ?: rel.apkSize
            Log.i(TAG, "downloading ${rel.apkUrl}: $total bytes")
            body.byteStream().use { inp ->
                tmp.outputStream().use { os ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = inp.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (total > 0 && done - shown >= 128 * 1024) {
                            shown = done
                            progress = (done.toFloat() / total).coerceIn(0f, 1f)
                        }
                    }
                    if (total > 0 && done != total) throw IOException("incomplete download: $done of $total bytes")
                }
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Same package, newer version and (when Android can tell) the same signing key as the installed app. */
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun verifyPackage(ctx: Context, apk: File) {
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(apk.path, flags) ?: throw IOException("Скачанный файл повреждён")
        if (info.packageName != ctx.packageName) throw IOException("Файл не является обновлением AnimeOn TV")
        val newCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (newCode <= BuildConfig.VERSION_CODE) throw IOException("В релизе нет более новой версии")
        val mine = runCatching { signers(pm.getPackageInfo(ctx.packageName, flags)) }.getOrNull().orEmpty()
        val theirs = runCatching {
            info.applicationInfo?.let { it.sourceDir = apk.path; it.publicSourceDir = apk.path }
            signers(info)
        }.getOrNull().orEmpty()
        if (mine.isNotEmpty() && theirs.isNotEmpty() && mine.intersect(theirs).isEmpty()) {
            throw IOException("Установленная сборка подписана другим ключом: обновление поверх неё невозможно. Удалите приложение и установите версию из GitHub Releases")
        }
    }

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = p.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else p.signatures
        return sigs.orEmpty().map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    // ------------------------------------------------------------------ install

    /** the "Install unknown apps" settings were opened from [install] */
    private var awaitingPermission = false

    /** Activity resumed: if the user just allowed installs for us, open the installer right away. */
    fun onResume(ctx: Context) {
        if (!awaitingPermission || ready == null) return
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            error = "Без разрешения на установку приложений обновиться не получится"
            return
        }
        awaitingPermission = false
        dialog = true
        install(ctx)
    }

    /** Opens the system installer for the downloaded APK. Returns false when the user must allow installs first. */
    fun install(ctx: Context): Boolean {
        awaitingPermission = false
        val f = ready ?: return false
        if (!f.exists()) {
            ready = null
            error = "Файл обновления не найден, скачайте его ещё раз"
            return false
        }
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            error = "Разрешите AnimeOn установку приложений и вернитесь назад: установка продолжится сама"
            awaitingPermission = true
            val opened = tryStart(
                ctx,
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")),
            ) || tryStart(ctx, Intent(Settings.ACTION_SECURITY_SETTINGS))
            if (!opened) error = "Разрешите установку из неизвестных источников для AnimeOn в настройках телевизора"
            return false
        }
        val uri = if (Build.VERSION.SDK_INT >= 24) FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", f)
        else Uri.fromFile(f)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        @Suppress("DEPRECATION")
        val legacy = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (tryStart(ctx, view) || tryStart(ctx, legacy)) {
            error = null
            return true
        }
        error = "На устройстве не найден установщик приложений"
        return false
    }

    private fun tryStart(ctx: Context, i: Intent): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "start $i: $e")
        false
    }
}
