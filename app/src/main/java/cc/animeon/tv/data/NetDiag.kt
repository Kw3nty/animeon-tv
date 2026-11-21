package cc.animeon.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Human-readable Russian texts for network / server failures. */
object NetErrors {
    private fun cyr(s: String?) = s != null && s.any { it in 'а'..'я' || it in 'А'..'Я' }

    fun friendly(e: Throwable): String {
        if (e is ApiException) {
            if (e.code == 401) return "Сессия истекла — войдите в аккаунт заново (Профиль → Войти)."
            if (cyr(e.message) && e.code < 500) return e.message!!
            return when (e.code) {
                403 -> "Сервер отказал в доступе (403). Возможно, сайт блокирует запросы из вашей сети — смените зеркало в Профиле или включите VPN."
                404 -> "Не найдено на сервере (404). Возможно, страницу удалили."
                408 -> "Сервер не дождался ответа. Попробуйте ещё раз."
                429 -> "Слишком много запросов. Подождите минуту и повторите."
                in 500..599 -> "Сервер AnimeOn временно не отвечает (${e.code}). Попробуйте через пару минут или смените зеркало."
                else -> "Ошибка сервера (${e.code}). Попробуйте ещё раз."
            }
        }
        val chain = generateSequence(e) { it.cause }.take(6).toList()
        fun has(k: Class<*>) = chain.any { k.isInstance(it) }
        return when {
            has(java.net.UnknownHostException::class.java) ->
                "Нет интернета или не удаётся найти сервер (DNS). Проверьте подключение телевизора к сети."
            has(java.net.SocketTimeoutException::class.java) || chain.any { it is java.io.InterruptedIOException && it.message == "timeout" } ->
                "Сервер долго не отвечает. Проверьте скорость интернета или смените зеркало в Профиле."
            has(java.security.cert.CertificateException::class.java) || has(javax.net.ssl.SSLHandshakeException::class.java) ->
                "Не удалось установить защищённое соединение. Проверьте дату и время на телевизоре."
            has(javax.net.ssl.SSLException::class.java) ->
                "Защищённое соединение оборвалось. Возможно, провайдер или VPN вмешивается в трафик — повторите позже."
            has(java.net.ConnectException::class.java) || has(java.net.NoRouteToHostException::class.java) ->
                "Не удаётся подключиться к серверу. Возможно, сайт заблокирован провайдером — смените зеркало или включите VPN."
            has(java.io.IOException::class.java) -> "Соединение прервалось. Проверьте интернет и попробуйте ещё раз."
            cyr(e.message) -> e.message!!
            else -> "Что-то пошло не так. Попробуйте ещё раз."
        }
    }
}

/**
 * One line of the connection check. A finished line is OK / WARN / FAIL or INFO (a fact, not a problem);
 * while the check runs the list also holds the line being checked (RUN) and the ones waiting for their turn (WAIT).
 */
data class DiagCheck(val title: String, val state: Int, val detail: String) {
    val done: Boolean get() = state <= INFO

    companion object {
        const val OK = 0
        const val WARN = 1
        const val FAIL = 2
        const val INFO = 3
        const val RUN = 4
        const val WAIT = 5
    }
}

object NetDiag {
    private const val T_NET = "Сеть"
    private const val T_DNS = "Поиск сервера (DNS)"
    private const val T_SERVER = "Сервер AnimeOn"
    private const val T_CATALOG = "Каталог"
    private const val T_CDN = "Картинки (CDN)"
    private const val T_KODIK = "Плеер Kodik"
    private const val T_ACCOUNT = "Аккаунт"
    private const val T_MIRRORS = "Зеркала"

    /** A check that answers at once would flash by: every step stays "running" at least this long. */
    private const val MIN_STEP_MS = 350L

    private fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000

    private fun tech(e: Throwable) = (e as? ApiException)?.let { "HTTP ${it.code}" } ?: e.javaClass.simpleName

    private fun network(ctx: Context): DiagCheck {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return DiagCheck(T_NET, DiagCheck.WARN, "Не удалось узнать состояние сети")
        val n = cm.activeNetwork
            ?: return DiagCheck(T_NET, DiagCheck.FAIL, "Телевизор не подключён к сети. Проверьте Wi‑Fi или кабель.")
        val c = cm.getNetworkCapabilities(n)
            ?: return DiagCheck(T_NET, DiagCheck.WARN, "Подключение есть, но его параметры недоступны")
        val type = when {
            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "кабель (Ethernet)"
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi‑Fi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            else -> "сеть"
        } + if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) ", через VPN" else ""
        val speed = c.linkDownstreamBandwidthKbps.takeIf { it > 0 }?.let { " · до ${it / 1000} Мбит/с" } ?: ""
        return if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            DiagCheck(T_NET, DiagCheck.OK, "Подключено: $type$speed")
        else DiagCheck(T_NET, DiagCheck.WARN, "Подключено ($type), но система не подтвердила доступ в интернет")
    }

    /**
     * Kodik is what a guest watches through: opens an episode of [key] the way the player does (no account,
     * no site) and asks the video server for its playlist.
     */
    private suspend fun kodik(key: String): DiagCheck {
        val t0 = System.nanoTime()
        val link = Repo.details(key).voices.firstNotNullOfOrNull { it.classicLinks.values.firstOrNull() }
            ?: return DiagCheck(T_KODIK, DiagCheck.INFO, "У проверочного тайтла нет серий в Kodik — проверка пропущена")
        val s = Kodik.resolve(link)
        val code = withContext(Dispatchers.IO) {
            val c = Net.client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
            c.newCall(Request.Builder().url(s.url).build()).execute().use { it.code }
        }
        return if (code in 200..399)
            DiagCheck(T_KODIK, DiagCheck.OK, "Видео открывается без входа в аккаунт · до ${s.qualities.keys.max()}p · ${ms(t0)} мс")
        else DiagCheck(T_KODIK, DiagCheck.WARN, "Kodik отдал ссылку, но сервер видео ответил кодом $code — серии могут не запускаться")
    }

    /**
     * Runs the checks one by one. [onUpdate] gets the whole list on the main thread before every step:
     * the finished lines, the one being checked and the ones still waiting.
     */
    suspend fun run(ctx: Context, onUpdate: (List<DiagCheck>) -> Unit): List<DiagCheck> {
        val out = ArrayList<DiagCheck>()
        val plan = arrayListOf(T_NET, T_DNS, T_SERVER, T_CATALOG, T_CDN, T_KODIK, T_ACCOUNT)
        suspend fun publish(running: String?) {
            val list = out + listOfNotNull(running?.let { DiagCheck(it, DiagCheck.RUN, "Проверяем…") }) +
                plan.map { DiagCheck(it, DiagCheck.WAIT, "") }
            withContext(Dispatchers.Main) { onUpdate(list) }
        }
        suspend fun step(title: String, block: suspend () -> DiagCheck) {
            plan.remove(title)
            publish(title)
            val t0 = System.nanoTime()
            val c = block()
            (MIN_STEP_MS - ms(t0)).takeIf { it > 0 }?.let { delay(it) }
            out += c
        }
        suspend fun finish(): List<DiagCheck> {
            plan.clear()
            publish(null)
            return out
        }

        step(T_NET) { network(ctx) }
        if (out.last().state == DiagCheck.FAIL) return finish()

        val origin = Prefs.origin
        val host = Uri.parse(origin).host ?: "animeon.cc"
        step(T_DNS) {
            withContext(Dispatchers.IO) {
                try {
                    val t0 = System.nanoTime()
                    val a = InetAddress.getAllByName(host)
                    DiagCheck(T_DNS, DiagCheck.OK, "$host → ${a.firstOrNull()?.hostAddress ?: "?"} · ${ms(t0)} мс")
                } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                    DiagCheck(T_DNS, DiagCheck.FAIL, NetErrors.friendly(e) + " (${tech(e)})")
                }
            }
        }

        var serverOk = false
        step(T_SERVER) {
            try {
                val t0 = System.nanoTime()
                val before = System.currentTimeMillis()
                val o = Net.getObj("/api/cowatch/time")
                val rtt = ms(t0)
                val srv = o.optLong("server_time_ms")
                val skew = if (srv > 0) srv - (before + rtt / 2) else 0L
                serverOk = true
                when {
                    srv > 0 && abs(skew) > 120_000 -> DiagCheck(T_SERVER, DiagCheck.WARN,
                        "Отвечает за $rtt мс, но часы телевизора отстают/спешат на ${abs(skew) / 60_000} мин — это ломает вход и синхронизацию. Включите автоматическое время в настройках ТВ.")
                    rtt > 1500 -> DiagCheck(T_SERVER, DiagCheck.WARN, "Отвечает медленно: $rtt мс. Возможны задержки при загрузке и в совместном просмотре.")
                    else -> DiagCheck(T_SERVER, DiagCheck.OK, "${origin.removePrefix("https://")} · ответ за $rtt мс")
                }
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                DiagCheck(T_SERVER, DiagCheck.FAIL, NetErrors.friendly(e) + " (${tech(e)})")
            }
        }

        var poster = ""
        var sample = ""
        step(T_CATALOG) {
            try {
                val t0 = System.nanoTime()
                // the most popular title: it is also the sample for the picture and the Kodik checks
                val o = Net.getObj("/api/anime?page=1&limit=1&sort=votes")
                val first = o.optJSONArray("items")?.optJSONObject(0)?.let { parseAnime(it) }
                poster = first?.poster.orEmpty()
                sample = first?.key.orEmpty()
                DiagCheck(T_CATALOG, DiagCheck.OK, "Доступен: ${o.optInt("total_count")} тайтлов · ${ms(t0)} мс")
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                DiagCheck(T_CATALOG, DiagCheck.FAIL, NetErrors.friendly(e) + " (${tech(e)})")
            }
        }

        if (poster.isEmpty()) plan.remove(T_CDN)
        else step(T_CDN) {
            withContext(Dispatchers.IO) {
                try {
                    val t0 = System.nanoTime()
                    val c = Net.client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
                    val code = c.newCall(Request.Builder().url(poster).build()).execute().use { it.code }
                    if (code in 200..399) DiagCheck(T_CDN, DiagCheck.OK, "Постеры загружаются · ${ms(t0)} мс")
                    else DiagCheck(T_CDN, DiagCheck.WARN, "Сервер картинок ответил кодом $code — постеры могут не отображаться")
                } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                    DiagCheck(T_CDN, DiagCheck.WARN, "Постеры не загружаются: " + NetErrors.friendly(e))
                }
            }
        }

        if (sample.isEmpty()) plan.remove(T_KODIK)
        else step(T_KODIK) {
            try {
                kodik(sample)
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                DiagCheck(T_KODIK, DiagCheck.WARN, "Не отвечает — просмотр без входа может не работать. " + NetErrors.friendly(e))
            }
        }

        step(T_ACCOUNT) {
            if (!Session.loggedIn) DiagCheck(T_ACCOUNT, DiagCheck.INFO,
                "Вы не вошли: смотреть можно через плеер Kodik. Для плеера AnimeOn, истории и списков войдите в аккаунт.")
            else try {
                val o = Net.getObj("/api/auth/me")
                val name = o.optString("name").ifEmpty { o.optString("username") }
                DiagCheck(T_ACCOUNT, DiagCheck.OK, "Вход активен" + if (name.isNotEmpty()) ": $name" else "")
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                DiagCheck(T_ACCOUNT, if (e is ApiException && e.code == 401) DiagCheck.FAIL else DiagCheck.WARN, NetErrors.friendly(e))
            }
        }

        if (!serverOk) {
            plan.add(T_MIRRORS)
            step(T_MIRRORS) {
                val alive = withContext(Dispatchers.IO) {
                    val c = Net.client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
                    Prefs.origins.filter { it != origin }.filter { o ->
                        cc.animeon.tv.data.attempt { c.newCall(Request.Builder().url("$o/api/cowatch/time").build()).execute().use { it.isSuccessful } }.getOrDefault(false)
                    }
                }
                if (alive.isNotEmpty()) DiagCheck(T_MIRRORS, DiagCheck.WARN,
                    "Работает: ${alive.joinToString { it.removePrefix("https://") }}. Выберите его в Профиле → «Зеркало сайта».")
                else DiagCheck(T_MIRRORS, DiagCheck.FAIL, "Другие зеркала тоже недоступны — похоже на проблему с интернетом или блокировку. Попробуйте VPN.")
            }
        }
        return finish()
    }
}
