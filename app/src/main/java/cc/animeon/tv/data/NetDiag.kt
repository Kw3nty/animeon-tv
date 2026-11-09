package cc.animeon.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import kotlinx.coroutines.Dispatchers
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

/** One line of the connection check. state: OK / WARN / FAIL. */
data class DiagCheck(val title: String, val state: Int, val detail: String) {
    companion object { const val OK = 0; const val WARN = 1; const val FAIL = 2 }
}

object NetDiag {
    private fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000

    private fun tech(e: Throwable) = (e as? ApiException)?.let { "HTTP ${it.code}" } ?: e.javaClass.simpleName

    private fun network(ctx: Context): DiagCheck {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return DiagCheck("Сеть", DiagCheck.WARN, "Не удалось узнать состояние сети")
        val n = cm.activeNetwork
            ?: return DiagCheck("Сеть", DiagCheck.FAIL, "Телевизор не подключён к сети. Проверьте Wi‑Fi или кабель.")
        val c = cm.getNetworkCapabilities(n)
            ?: return DiagCheck("Сеть", DiagCheck.WARN, "Подключение есть, но его параметры недоступны")
        val type = when {
            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "кабель (Ethernet)"
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi‑Fi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            else -> "сеть"
        } + if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) ", через VPN" else ""
        val speed = c.linkDownstreamBandwidthKbps.takeIf { it > 0 }?.let { " · до ${it / 1000} Мбит/с" } ?: ""
        return if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            DiagCheck("Сеть", DiagCheck.OK, "Подключено: $type$speed")
        else DiagCheck("Сеть", DiagCheck.WARN, "Подключено ($type), но система не подтвердила доступ в интернет")
    }

    /** Runs the checks one by one; [onUpdate] gets the growing list on the main thread. */
    suspend fun run(ctx: Context, onUpdate: (List<DiagCheck>) -> Unit): List<DiagCheck> {
        val out = ArrayList<DiagCheck>()
        suspend fun push(c: DiagCheck) {
            out += c
            val copy = out.toList()
            withContext(Dispatchers.Main) { onUpdate(copy) }
        }
        val net = network(ctx)
        push(net)
        if (net.state == DiagCheck.FAIL) return out

        val origin = Prefs.origin
        val host = Uri.parse(origin).host ?: "animeon.cc"
        push(withContext(Dispatchers.IO) {
            try {
                val t0 = System.nanoTime()
                val a = InetAddress.getAllByName(host)
                DiagCheck("Поиск сервера (DNS)", DiagCheck.OK, "$host → ${a.firstOrNull()?.hostAddress ?: "?"} · ${ms(t0)} мс")
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                DiagCheck("Поиск сервера (DNS)", DiagCheck.FAIL, NetErrors.friendly(e) + " (${tech(e)})")
            }
        })

        var serverOk = false
        push(try {
            val t0 = System.nanoTime()
            val before = System.currentTimeMillis()
            val o = Net.getObj("/api/cowatch/time")
            val rtt = ms(t0)
            val srv = o.optLong("server_time_ms")
            val skew = if (srv > 0) srv - (before + rtt / 2) else 0L
            serverOk = true
            when {
                srv > 0 && abs(skew) > 120_000 -> DiagCheck("Сервер AnimeOn", DiagCheck.WARN,
                    "Отвечает за $rtt мс, но часы телевизора отстают/спешат на ${abs(skew) / 60_000} мин — это ломает вход и синхронизацию. Включите автоматическое время в настройках ТВ.")
                rtt > 1500 -> DiagCheck("Сервер AnimeOn", DiagCheck.WARN, "Отвечает медленно: $rtt мс. Возможны задержки при загрузке и в совместном просмотре.")
                else -> DiagCheck("Сервер AnimeOn", DiagCheck.OK, "${origin.removePrefix("https://")} · ответ за $rtt мс")
            }
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            DiagCheck("Сервер AnimeOn", DiagCheck.FAIL, NetErrors.friendly(e) + " (${tech(e)})")
        })

        var poster = ""
        push(try {
            val t0 = System.nanoTime()
            val o = Net.getObj("/api/anime?page=1&limit=1")
            poster = o.optJSONArray("items")?.optJSONObject(0)?.let { parseAnime(it).poster }.orEmpty()
            DiagCheck("Каталог", DiagCheck.OK, "Доступен: ${o.optInt("total_count")} тайтлов · ${ms(t0)} мс")
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            DiagCheck("Каталог", DiagCheck.FAIL, NetErrors.friendly(e) + " (${tech(e)})")
        })

        if (poster.isNotEmpty()) push(withContext(Dispatchers.IO) {
            try {
                val t0 = System.nanoTime()
                val c = Net.client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
                val code = c.newCall(Request.Builder().url(poster).build()).execute().use { it.code }
                if (code in 200..399) DiagCheck("Картинки (CDN)", DiagCheck.OK, "Постеры загружаются · ${ms(t0)} мс")
                else DiagCheck("Картинки (CDN)", DiagCheck.WARN, "Сервер картинок ответил кодом $code — постеры могут не отображаться")
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                DiagCheck("Картинки (CDN)", DiagCheck.WARN, "Постеры не загружаются: " + NetErrors.friendly(e))
            }
        })

        push(if (!Session.loggedIn) DiagCheck("Аккаунт", DiagCheck.WARN, "Вы не вошли. Войдите, чтобы синхронизировать историю и списки.")
        else try {
            val o = Net.getObj("/api/auth/me")
            val name = o.optString("name").ifEmpty { o.optString("username") }
            DiagCheck("Аккаунт", DiagCheck.OK, "Вход активен" + if (name.isNotEmpty()) ": $name" else "")
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            DiagCheck("Аккаунт", if (e is ApiException && e.code == 401) DiagCheck.FAIL else DiagCheck.WARN, NetErrors.friendly(e))
        })

        if (!serverOk) {
            val alive = withContext(Dispatchers.IO) {
                val c = Net.client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
                Prefs.origins.filter { it != origin }.filter { o ->
                    cc.animeon.tv.data.attempt { c.newCall(Request.Builder().url("$o/api/cowatch/time").build()).execute().use { it.isSuccessful } }.getOrDefault(false)
                }
            }
            push(if (alive.isNotEmpty()) DiagCheck("Зеркала", DiagCheck.WARN,
                "Работает: ${alive.joinToString { it.removePrefix("https://") }}. Выберите его в Профиле → «Зеркало сайта».")
            else DiagCheck("Зеркала", DiagCheck.FAIL, "Другие зеркала тоже недоступны — похоже на проблему с интернетом или блокировку. Попробуйте VPN."))
        }
        return out
    }
}
