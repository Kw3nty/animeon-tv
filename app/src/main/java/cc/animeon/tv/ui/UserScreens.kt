package cc.animeon.tv.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import cc.animeon.tv.BuildConfig
import cc.animeon.tv.data.Anime
import cc.animeon.tv.data.BlackAccess
import cc.animeon.tv.data.HistoryItem
import cc.animeon.tv.data.ListEntry
import cc.animeon.tv.data.Mirrors
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.ScheduleItem
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.fmtTime
import cc.animeon.tv.data.watchStatuses
import cc.animeon.tv.player.PlayerActivity
import cc.animeon.tv.update.CheckResult
import cc.animeon.tv.update.Updater
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

@Composable
fun LoginRequired(app: AppState, text: String) {
    MessageBox(
        "Войдите в аккаунт", text, action = "Войти", icon = Ic.Person,
        onAction = { app.open(Route.Login()) },
    )
}

@Composable
fun ScreenTitle(title: String, sub: String? = null) {
    Row(Modifier.padding(start = ContentStart, top = 28.dp, bottom = 14.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = T.h1)
        if (sub != null) {
            Spacer(Modifier.width(12.dp))
            Text(sub, style = T.body, color = C.Text3, modifier = Modifier.padding(bottom = 4.dp))
        }
    }
}

// ---------------------------------------------------------------- schedule
class ScheduleState {
    var items by mutableStateOf<List<ScheduleItem>?>(null)
    var error by mutableStateOf<String?>(null)
    val list = LazyListState()
    val mem = FocusMemory()
    val rows = HashMap<String, LazyListState>()
}

@Composable
fun ScheduleScreen(app: AppState) {
    val s = app.schedule
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        if (s.items == null) try {
            s.items = Repo.schedule()
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            s.error = e.message
        }
    }
    val items = s.items
    if (items == null) {
        if (s.error != null) MessageBox("Не удалось загрузить расписание", s.error ?: "", action = "Повторить",
            onAction = { scope.launch { s.error = null; s.items = cc.animeon.tv.data.attempt { Repo.schedule() }.getOrNull() } })
        else LoadingBox()
        return
    }
    val groups = remember(items) {
        val cal = Calendar.getInstance()
        items.groupBy {
            cal.timeInMillis = it.nextAt
            cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        }.toSortedMap().values.toList()
    }
    LaunchedEffect(groups) {
        delay(60)
        if (!s.mem.restore()) groups.firstOrNull()?.firstOrNull()?.let { s.mem.restore("s:${it.anime.key}:${it.nextEpisode}") }
    }
    LazyColumn(state = s.list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { ScreenTitle("Расписание", "выход новых серий") }
        // groups are local days; index keys can never collide (UTC-day keys did: crash on TV)
        itemsIndexed(groups, key = { i, _ -> "day$i" }) { _, g ->
            val day = g.first().nextAt
            val title = dayLabel(day)
            CardRow(title, g, startPadding = ContentStart, rowState = s.rows.getOrPut(title) { LazyListState() }, key = { "${it.anime.key}:${it.nextEpisode}" }, extra = "${g.size}") { _, it ->
                PosterCard(
                    it.anime, onClick = { app.open(Route.Details(it.anime.key)) },
                    subtitle = if (it.anime.episodesTotal > 0) "Серия ${it.nextEpisode} из ${it.anime.episodesTotal}" else "Серия ${it.nextEpisode}",
                    badge = fmtDate(it.nextAt, "HH:mm"),
                    modifier = Modifier.memo(s.mem, "s:${it.anime.key}:${it.nextEpisode}"),
                )
            }
        }
    }
}

fun dayLabel(ms: Long): String {
    val now = Calendar.getInstance()
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    val diff = (c.get(Calendar.YEAR) - now.get(Calendar.YEAR)) * 366 + c.get(Calendar.DAY_OF_YEAR) - now.get(Calendar.DAY_OF_YEAR)
    val base = fmtDate(ms, "EEEE, d MMMM").replaceFirstChar { it.uppercase() }
    return when (diff) {
        0 -> "Сегодня · $base"
        1 -> "Завтра · $base"
        else -> base
    }
}

// ---------------------------------------------------------------- lists
class ListsState {
    var status by mutableStateOf("watching")
    var entries by mutableStateOf<List<ListEntry>?>(null)
    var counts by mutableStateOf<Map<String, Int>>(emptyMap())
    var loadedFor = ""
    var dirty = true
    val grid = LazyGridState()
    val mem = FocusMemory()
}

@Composable
fun ListsScreen(app: AppState) {
    if (!Session.loggedIn) {
        LoginRequired(app, "Чтобы видеть свои списки и синхронизировать прогресс с сайтом.")
        return
    }
    val s = app.lists
    val key = "${s.status}|${Session.version}|${app.resumeTick}"
    LaunchedEffect(key) {
        if (s.loadedFor != key || s.dirty) {
            s.dirty = false
            if (s.loadedFor.substringBefore('|') != s.status) s.entries = null
            s.loadedFor = key
            s.counts = cc.animeon.tv.data.attempt { Repo.counts() }.getOrDefault(s.counts)
            s.entries = cc.animeon.tv.data.attempt { Repo.watchlist(s.status) }.getOrDefault(s.entries ?: emptyList())
        }
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(60)
        if (!s.mem.restore()) first.tryFocus()
    }
    val entries = s.entries
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<ListEntry?>(null) }
    Box(Modifier.fillMaxSize()) {
    PosterGrid(
        items = entries?.map { it.anime } ?: emptyList(),
        onLong = { a -> menu = entries?.firstOrNull { it.anime.key == a.key } },
        state = s.grid,
        mem = s.mem,
        onOpen = { app.open(Route.Details(it.key)) },
        // every card here is in the list named by the selected chip
        marks = false,
        subtitle = { a ->
            val e = entries?.firstOrNull { it.anime.key == a.key }
            when {
                e == null -> null
                a.episodesTotal > 0 -> "Прогресс: ${e.episode} / ${a.episodesTotal}"
                e.episode > 0 -> "Прогресс: ${e.episode} эп."
                else -> null
            }
        },
        header = {
            fullSpan("head") {
                Column(Modifier.padding(top = 28.dp)) {
                    Text("Мои списки", style = T.h1)
                    Spacer(Modifier.height(6.dp))
                    Text("Удерживайте ОК на карточке, чтобы убрать тайтл или перенести его в другой список", style = T.body, color = C.Text3)
                    Spacer(Modifier.height(14.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 2.dp)) {
                        items(watchStatuses) { (k, l) ->
                            val n = s.counts[k] ?: 0
                            TvChip(
                                if (n > 0) "$l · $n" else l, s.status == k, { s.status = k },
                                if (k == "watching") Modifier.focusRequester(first).testTag("list:$k") else Modifier.testTag("list:$k"),
                            )
                        }
                    }
                }
            }
        },
        footer = {
            if (entries == null) fullSpan("loading") { Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { Spinner() } }
            else if (entries.isEmpty()) fullSpan("empty") {
                Box(Modifier.fillMaxWidth().height(260.dp)) {
                    MessageBox("Здесь пока пусто", "Добавляйте аниме в список со страницы тайтла", icon = Ic.Bookmark)
                }
            }
        },
    )
    menu?.let { me ->
        val a = me.anime
        fun afterChange(msg: String) {
            s.entries = s.entries?.filter { it.anime.key != a.key }
            app.showToast(msg)
            scope.launch {
                s.counts = cc.animeon.tv.data.attempt { Repo.counts() }.getOrDefault(s.counts)
                delay(120)
                first.tryFocus()
            }
        }
        SidePanel(a.title, { menu = null }) {
            item(key = "open") {
                OptionItem("Открыть страницу тайтла", false, { menu = null; app.open(Route.Details(a.key)) }, Modifier.testTag("lmenu:open"), requestFocus = true)
            }
            item(key = "remove") {
                OptionItem("Убрать из списков", false, {
                    menu = null
                    scope.launch {
                        try {
                            Repo.removeFromList(a)
                            afterChange("«${a.title}» убрано из списков")
                        } catch (ex: Exception) { cc.animeon.tv.data.rethrowCancel(ex);
                            app.showToast("Не удалось: " + cc.animeon.tv.data.NetErrors.friendly(ex))
                        }
                    }
                }, Modifier.testTag("lmenu:remove"), sub = "Тайтл пропадёт из всех ваших списков")
            }
            items(watchStatuses.filter { it.first != s.status }) { (k, l) ->
                OptionItem("Перенести в «$l»", false, {
                    menu = null
                    scope.launch {
                        try {
                            Repo.setStatus(a, k)
                            afterChange("Перенесено в «$l»")
                        } catch (ex: Exception) { cc.animeon.tv.data.rethrowCancel(ex);
                            app.showToast("Не удалось: " + cc.animeon.tv.data.NetErrors.friendly(ex))
                        }
                    }
                }, Modifier.testTag("lmenu:$k"))
            }
        }
    }
    }
}

// ---------------------------------------------------------------- history
class HistoryState {
    var items by mutableStateOf<List<HistoryItem>?>(null)
    var loadedFor = ""
    val grid = LazyGridState()
    val mem = FocusMemory()
}

@Composable
fun HistoryScreen(app: AppState) {
    if (!Session.loggedIn) {
        LoginRequired(app, "История просмотра хранится в вашем аккаунте AnimeOn.")
        return
    }
    val s = app.history
    val ctx = LocalContext.current
    val key = "${Session.version}|${app.resumeTick}"
    LaunchedEffect(key) {
        if (s.loadedFor != key) {
            s.loadedFor = key
            s.items = cc.animeon.tv.data.attempt { Repo.history(1) + Repo.history(2) }.getOrNull()?.distinctBy { it.anime.id } ?: s.items ?: emptyList()
        }
    }
    val items = s.items
    if (items == null) {
        LoadingBox(); return
    }
    if (items.isEmpty()) {
        MessageBox("История пуста", "Здесь появятся серии, которые вы смотрели", icon = Ic.History)
        return
    }
    LaunchedEffect(items) {
        delay(60)
        if (!s.mem.restore()) s.mem.restore("h:${items.first().anime.id}")
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        state = s.grid,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = ContentStart, end = 48.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        fullSpan("title") { Text("История просмотра", style = T.h1, modifier = Modifier.padding(top = 28.dp)) }
        itemsIndexed(items, key = { i, h -> "${h.anime.id}#$i" }) { _, h ->
            val dur = Prefs.localDur(h.anime.id, h.episode)
            WideCard(
                image = h.shot.ifEmpty { h.anime.poster },
                title = h.anime.title,
                subtitle = "Серия ${h.episode}" + (if (h.position > 0) " · ${fmtTime(h.position)}" else "") +
                    (if (h.updated.isNotEmpty()) " · ${fmtDate(Repo.parseIso(h.updated), "d MMM")}" else ""),
                onClick = { PlayerActivity.start(ctx, h.anime.id, h.anime.slug, h.episode, h.translation, h.position) },
                width = androidx.compose.ui.unit.Dp.Unspecified,
                progress = if (dur > 0) h.position.toFloat() / dur else null,
                watched = h.completed,
                modifier = Modifier.memo(s.mem, "h:${h.anime.id}").testTag("hist:${h.anime.key}"),
            )
        }
    }
}

// ---------------------------------------------------------------- profile + settings
@Composable
fun ProfileScreen(app: AppState) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val mem = app.profileMem
    var panel by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var lastPanel by remember { mutableStateOf<String?>(null) }
    var findingMirror by remember { mutableStateOf(false) }
    val user = Session.user
    fun chooseMirror(origin: String, automatic: Boolean = false) {
        val changed = origin != Prefs.origin
        app.selectMirror(origin, automatic)
        if (changed && Session.loggedIn) scope.launch { Repo.refreshMe() }
        if (!changed && automatic) app.showToast("Зеркало работает: ${origin.substringAfter("://")}")
        panel = null
        tick++
    }
    fun addMirror(raw: String) {
        val origin = Prefs.addCustomOrigin(raw)
        if (origin == null) app.showToast("Некорректный адрес зеркала") else chooseMirror(origin)
    }
    LaunchedEffect(panel, findingMirror) {
        if (panel != "mirror") findingMirror = false
        else if (findingMirror) {
            val found = Mirrors.find(Prefs.origin, Prefs.discoveredOrigin, refresh = true)
            findingMirror = false
            if (found == null) app.showToast("Нет доступных зеркал. Текущий адрес сохранён")
            else chooseMirror(found, automatic = true)
        }
    }
    // after a choice in a side panel focus goes back to the setting that opened it (not to the rail)
    LaunchedEffect(panel) {
        val p = panel
        if (p != null) lastPanel = p
        else lastPanel?.let { lp ->
            lastPanel = null
            mem.restore(if (lp == "quality") "set:q" else if (lp == "add_mirror") "set:mirror" else "set:$lp")
        }
    }
    LaunchedEffect(Unit) {
        delay(60)
        if (!mem.restore()) mem.restore(if (Session.loggedIn) "set:skip" else "p:login")
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = ContentStart, end = 48.dp, top = 28.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(72.dp).clip(CircleShape).background(C.Surface3), contentAlignment = Alignment.Center) {
                        if (user?.avatar?.isNotEmpty() == true) Img(user.avatar, Modifier.fillMaxSize())
                        else androidx.tv.material3.Icon(Ic.Person, null, Modifier.size(36.dp), tint = C.Text2)
                    }
                    Spacer(Modifier.width(20.dp))
                    Column(Modifier.weight(1f)) {
                        if (Session.loggedIn) {
                            Text(user?.name?.ifEmpty { null } ?: "Аккаунт AnimeOn", style = T.h1)
                            val sub = listOfNotNull(
                                user?.level?.takeIf { it > 0 }?.let { "Уровень $it" },
                                user?.xp?.takeIf { it > 0 }?.let { "$it XP" },
                                if (user?.premium == true) "Premium" else null,
                                if (Prefs.authMode == "tv") "вход по QR-коду" else "вход по паролю",
                            ).joinToString("  ·  ")
                            Text(sub, style = T.body)
                        } else {
                            Text("Гость", style = T.h1)
                            Text("Смотреть можно и без входа — через плеер Kodik. Войдите, чтобы открыть плеер AnimeOn, историю и списки", style = T.body)
                        }
                    }
                    if (Session.loggedIn) TvButton("Выйти", {
                        scope.launch { Repo.logout(); app.showToast("Вы вышли из аккаунта") }
                    }, Modifier.memo(mem, "p:logout").testTag("profile:logout"), icon = Ic.Logout)
                    else TvButton("Войти", { app.open(Route.Login()) }, Modifier.memo(mem, "p:login").testTag("profile:login"), icon = Ic.Login, primary = true)
                }
            }
            item { Text("Настройки плеера", style = T.h2, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp)) }
            item(key = "set:player") {
                val t = tick // re-read values after a change
                val kodik = Prefs.player == cc.animeon.tv.data.PlayerSource.KODIK
                SettingRow(
                    "Плеер", if (kodik) "Kodik" else if (Session.loggedIn) "AnimeOn" else "AnimeOn · без входа — Kodik",
                    { panel = "player" }, Modifier.memo(mem, "set:player").testTag("set:player"),
                )
            }
            item(key = "set:skip") {
                val t = tick // re-read values after a change
                SettingRow("Автопропуск опенинга и эндинга", if (Prefs.autoSkip) "Вкл" else "Выкл",
                    { Prefs.autoSkip = !Prefs.autoSkip; tick++ }, Modifier.memo(mem, "set:skip").testTag("set:skip"))
            }
            item(key = "set:next") {
                val t = tick // re-read values after a change
                SettingRow("Автовоспроизведение следующей серии", if (Prefs.autoNext) "Вкл" else "Выкл",
                    { Prefs.autoNext = !Prefs.autoNext; tick++ }, Modifier.memo(mem, "set:next").testTag("set:next"))
            }
            item(key = "set:drc") {
                val t = tick
                SettingRow("Сглаживать резкие звуки (DRC)", if (Prefs.audioDrc) "Вкл" else "Выкл",
                    { Prefs.audioDrc = !Prefs.audioDrc; tick++ }, Modifier.memo(mem, "set:drc").testTag("set:drc"))
            }
            item(key = "set:q") {
                val t = tick // re-read values after a change
                SettingRow("Качество по умолчанию", qualityLabel(Prefs.quality), { panel = "quality" }, Modifier.memo(mem, "set:q").testTag("set:q"))
            }
            item(key = "set:subs") {
                val t = tick // re-read values after a change
                val label = when (Prefs.subtitles) {
                    Prefs.RU_FORCED -> "Русские · только надписи"
                    "ru" -> "Русские"
                    "en" -> "Английские"
                    else -> "Выкл"
                }
                SettingRow("Субтитры", label, { panel = "subs" }, Modifier.memo(mem, "set:subs").testTag("set:subs"))
            }
            item { Text("Приложение", style = T.h2, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp)) }
            item(key = "set:black") {
                SettingRow("AnimeOn Black · 18+", "Premium", { panel = "black" },
                    Modifier.memo(mem, "set:black").testTag("set:black"), toggle = false)
            }
            item(key = "set:mirror") {
                val t = tick // re-read values after a change
                val prefix = if (Prefs.autoMirror) "Авто · " else ""
                SettingRow("Зеркало сайта", prefix + Prefs.origin.substringAfter("://"), { panel = "mirror" }, Modifier.memo(mem, "set:mirror").testTag("set:mirror"))
            }
            item(key = "set:diag") {
                SettingRow("Диагностика подключения", "Проверить", { panel = "diag" }, Modifier.memo(mem, "set:diag").testTag("set:diag"))
            }
            if (Updater.enabled) {
                item(key = "set:autoupd") {
                    val t = tick // re-read values after a change
                    SettingRow("Проверять обновления автоматически", if (Prefs.autoUpdate) "Вкл" else "Выкл",
                        { Prefs.autoUpdate = !Prefs.autoUpdate; tick++ }, Modifier.memo(mem, "set:autoupd").testTag("set:autoupd"))
                }
                item(key = "set:upd") {
                    val avail = Updater.available
                    SettingRow(
                        "Обновление приложения",
                        when {
                            Updater.checking -> "Проверка…"
                            avail != null -> "Доступна ${avail.version}"
                            else -> "Проверить"
                        },
                        {
                            if (avail != null) Updater.dialog = true
                            else if (!Updater.checking) scope.launch {
                                when (val r = Updater.check(ctx, manual = true)) {
                                    is CheckResult.Available -> Unit // the dialog opens by itself
                                    CheckResult.UpToDate -> app.showToast("У вас последняя версия")
                                    CheckResult.NoReleases -> app.showToast("Обновления на GitHub пока недоступны")
                                    CheckResult.Skipped -> Unit
                                    is CheckResult.Failed -> app.showToast(r.message)
                                }
                            }
                        },
                        Modifier.memo(mem, "set:upd").testTag("set:upd"),
                    )
                }
            }
            item {
                SettingRow("Версия", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", {}, Modifier.memo(mem, "set:ver"))
            }
        }
        when (panel) {
            "black" -> BlackTheme { SidePanel("AnimeOn Black · 18+", { panel = null }) {
                item {
                    Text("Для совершеннолетних с Premium. Войдите через animeon.cc и подтвердите возраст. Каталог и плеер откроются в приложении.",
                        style = T.body, modifier = Modifier.padding(8.dp))
                }
                item { OptionItem("Остаться в AnimeOn", false, { panel = null }, requestFocus = true) }
                item {
                    when {
                        !BlackAccess.trustedOrigin(Prefs.origin) -> OptionItem("Перейти на animeon.cc", false,
                            { chooseMirror(Mirrors.PRIMARY) }, sub = "Для входа в Black нужен основной сайт")
                        !Session.loggedIn -> OptionItem("Войти в AnimeOn", false, {
                            panel = null
                            app.open(Route.Login())
                        }, Modifier.testTag("black:login"), sub = "Войдите и снова выберите этот режим")
                        else -> OptionItem("Мне есть 18 лет · Включить", false, {
                            panel = null
                            ctx.startActivity(Intent(ctx, BlackActivity::class.java))
                        }, Modifier.testTag("black:confirm"), sub = "Проверим Premium перед открытием")
                    }
                }
                item { Text("Режим выключится при выходе. Карточки Black не передаются в поиск и рекомендации телевизора.",
                    style = T.small, modifier = Modifier.padding(8.dp)) }
            } }
            "quality" -> SidePanel("Качество", { panel = null }) {
                items(listOf(0, 1080, 720, 480, 360)) { q ->
                    OptionItem(qualityLabel(q), Prefs.quality == q, { Prefs.quality = q; panel = null; tick++ }, requestFocus = Prefs.quality == q)
                }
            }
            "subs" -> SidePanel("Субтитры по умолчанию", { panel = null }) {
                items(listOf("" to "Выключены", Prefs.RU_FORCED to "Русские · только надписи", "ru" to "Русские", "en" to "Английские")) { (k, l) ->
                    OptionItem(l, Prefs.subtitles == k, { Prefs.subtitles = k; panel = null; tick++ }, requestFocus = Prefs.subtitles == k)
                }
                item {
                    Text("Для надписей нужна отдельная дорожка Forced или Signs. Если её нет, субтитры останутся выключенными.",
                        style = T.small, color = C.Text2, modifier = Modifier.padding(8.dp))
                }
            }
            "player" -> SidePanel("Плеер", { panel = null }) {
                item {
                    OptionItem(
                        "AnimeOn", Prefs.player == cc.animeon.tv.data.PlayerSource.ANIMEON, { Prefs.player = cc.animeon.tv.data.PlayerSource.ANIMEON; panel = null; tick++ },
                        Modifier.testTag("set:player:animeon"), sub = "Плеер сайта, нужен вход · нет серии — Kodik",
                        requestFocus = Prefs.player == cc.animeon.tv.data.PlayerSource.ANIMEON,
                    )
                }
                item {
                    OptionItem(
                        "Kodik", Prefs.player == cc.animeon.tv.data.PlayerSource.KODIK, { Prefs.player = cc.animeon.tv.data.PlayerSource.KODIK; panel = null; tick++ },
                        Modifier.testTag("set:player:kodik"), sub = "Работает без входа в аккаунт",
                        requestFocus = Prefs.player == cc.animeon.tv.data.PlayerSource.KODIK,
                    )
                }
                item {
                    Text(
                        "AnimeOn — собственный плеер сайта: качество до 1080p и смена озвучки без перезагрузки, но только " +
                            "после входа в аккаунт. Kodik открывается и без входа. Если в выбранном плеере серии нет, " +
                            "включится другой. Сменить плеер можно и во время просмотра — кнопкой рядом с «Озвучка».",
                        style = T.small, color = C.Text2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp),
                    )
                }
            }
            "diag" -> DiagnosticsPanel { panel = null }
            "mirror" -> SidePanel("Зеркало сайта", { panel = null }) {
                val t = tick
                val automatic = Prefs.autoMirror
                item {
                    OptionItem(
                        text = if (findingMirror) "Проверяем зеркала…" else "Найти автоматически",
                        selected = automatic, requestFocus = automatic,
                        onClick = { findingMirror = true },
                        sub = if (automatic) "Сейчас: ${Prefs.origin.substringAfter("://")}" else "Проверять доступность при запуске",
                        modifier = Modifier.testTag("set:mirror:auto"),
                    )
                }
                items(Prefs.origins) { o ->
                    val selected = !automatic && Prefs.origin == o
                    OptionItem(
                        text = o.substringAfter("://"),
                        selected = selected,
                        sub = when {
                            o in Prefs.defaultOrigins -> null
                            o == Prefs.discoveredOrigin -> "Найдено автоматически"
                            else -> "Своё зеркало"
                        },
                        onClick = { chooseMirror(o) },
                        requestFocus = selected,
                    )
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    OptionItem(
                        text = "Вписать своё зеркало…",
                        selected = false,
                        onClick = { panel = "add_mirror" },
                        leading = { androidx.tv.material3.Icon(Ic.Add, null, Modifier.size(20.dp), tint = C.Accent2) },
                        modifier = Modifier.testTag("set:mirror:add_open"),
                    )
                }
                if (Prefs.customOrigins.isNotEmpty()) {
                    item {
                        OptionItem(
                            text = "Очистить свои зеркала",
                            selected = false,
                            onClick = {
                                Prefs.clearCustomOrigins()
                                app.reloadMirror()
                                app.showToast("Пользовательские зеркала удалены")
                                tick++
                            },
                            leading = { androidx.tv.material3.Icon(Ic.Close, null, Modifier.size(20.dp), tint = C.Red) },
                            modifier = Modifier.testTag("set:mirror:clear_custom"),
                        )
                    }
                }
                item {
                    Text("Автопоиск проверяет адрес из описания канала @animeon в Telegram и встроенные зеркала. Выберите адрес вручную, чтобы отключить автопоиск. Вход для каждого зеркала отдельный.",
                        style = T.small, color = C.Text2, modifier = Modifier.padding(8.dp))
                }
            }
            "add_mirror" -> {
                var customUrl by remember { mutableStateOf("") }
                SidePanel("Своё зеркало", { panel = "mirror" }, width = 480.dp) {
                    item {
                        Text(
                            "Укажите адрес или домен (например, v6.animeon.co или https://my-mirror.com):",
                            style = T.body, color = C.Text2
                        )
                        Spacer(Modifier.height(14.dp))
                        TvTextField(
                            value = customUrl,
                            onValueChange = { customUrl = it },
                            placeholder = "v6.animeon.co или https://...",
                            modifier = Modifier.fillMaxWidth(),
                            tag = "set:mirror:input",
                            autoEdit = true,
                            onDone = { addMirror(customUrl) }
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TvButton(
                                text = "Добавить",
                                onClick = { addMirror(customUrl) },
                                primary = true,
                                icon = Ic.Check,
                                modifier = Modifier.testTag("set:mirror:add_btn")
                            )
                            TvButton(
                                text = "Назад",
                                onClick = { panel = "mirror" },
                                modifier = Modifier.testTag("set:mirror:cancel")
                            )
                        }
                    }
                }
            }
        }
    }
}

fun qualityLabel(q: Int) = if (q == 0) "Авто" else "${q}p"

@Composable
fun SettingRow(title: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier, toggle: Boolean? = null) {
    FocusSurface(
        onClick = onClick, modifier = modifier.fillMaxWidth().height(56.dp),
        shape = RoundedCornerShape(14.dp), scale = 1.01f, color = C.Surface, focusedColor = Color.White,
        contentColor = C.Text, focusedContentColor = C.Bg, border = false,
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = T.bodyBold.copy(color = androidx.tv.material3.LocalContentColor.current), modifier = Modifier.weight(1f))
            Text(value, style = T.bodyBold.copy(color = androidx.tv.material3.LocalContentColor.current.copy(alpha = 0.75f)))
            if (toggle != null) {
                Spacer(Modifier.width(12.dp))
                Box(Modifier.width(38.dp).height(22.dp).background(if (toggle) C.Accent else C.Text3, CircleShape).padding(3.dp),
                    contentAlignment = if (toggle) Alignment.CenterEnd else Alignment.CenterStart) {
                    Box(Modifier.size(16.dp).background(Color.White, CircleShape))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- login
fun qrBitmap(text: String, size: Int = 512): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(size * size)
    for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m.get(x, y)) 0xFF0B0A10.toInt() else -1
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
fun LoginScreen(app: AppState, route: Route.Login = Route.Login()) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<String?>(null) }
    var pairError by remember { mutableStateOf<String?>(null) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var expAt by remember { mutableStateOf(0L) } // when the QR code stops working (device clock)
    var expired by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val emailReq = remember { FocusRequester() }
    val passReq = remember { FocusRequester() }

    fun done() {
        app.showToast("Вы вошли как ${Session.user?.name ?: "пользователь"}")
        app.back()
        route.then?.let { p -> PlayerActivity.start(ctx, p.id, p.slug, p.ep, p.voice, p.start) }
    }

    LaunchedEffect(attempt) {
        code = null
        pairError = null
        expired = false
        try {
            val (c, exp) = Repo.pairCreate()
            if (c.isEmpty()) throw IllegalStateException("пустой код")
            // "exp" is a unix time; the TV clock can be off, so only the remaining time is taken from it
            val ttl = (exp - System.currentTimeMillis() / 1000).let { if (it in 30..3600) it else 300L }
            expAt = System.currentTimeMillis() + ttl * 1000
            now = System.currentTimeMillis()
            code = c
            while (System.currentTimeMillis() < expAt) {
                delay(2500)
                val st = try { Repo.pairPoll(c) } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e); "pending" }
                when (st) {
                    "confirmed" -> { done(); return@LaunchedEffect }
                    "expired", "used" -> break
                }
            }
            expired = true
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            pairError = cc.animeon.tv.data.NetErrors.friendly(e)
        }
    }
    LaunchedEffect(code, expired) {
        while (code != null && !expired) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    LaunchedEffect(Unit) {
        delay(80)
        emailReq.tryFocus()
    }

    Row(Modifier.fillMaxSize().padding(horizontal = 72.dp, vertical = 28.dp), verticalAlignment = Alignment.CenterVertically) {
        // QR
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Вход по QR-коду", style = T.h1)
            Spacer(Modifier.height(8.dp))
            Text("Отсканируйте код телефоном, на котором вы вошли на animeon.cc", style = T.body, maxLines = 2)
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.size(208.dp).clip(RoundedCornerShape(18.dp)).background(Color.White).padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val c = code
                if (c != null) {
                    val bmp = remember(c) { qrBitmap("${Prefs.origin}/tv/link?code=$c").asImageBitmap() }
                    Image(bmp, null, Modifier.fillMaxSize(), filterQuality = FilterQuality.None, alpha = if (expired) 0.12f else 1f)
                    if (expired) Text("Код истёк", style = T.bodyBold.copy(color = C.Bg), modifier = Modifier.testTag("login:expired"))
                } else if (pairError != null) {
                    Text("Не удалось получить код", style = T.bodyBold.copy(color = C.Bg))
                } else Spinner()
            }
            Spacer(Modifier.height(12.dp))
            Text("или откройте ${Prefs.origin.removePrefix("https://")}/tv/link и введите код", style = T.body)
            Spacer(Modifier.height(6.dp))
            Text(
                code?.chunked(3)?.joinToString(" ") ?: "——— ———",
                style = T.hero.copy(color = if (expired) C.Text3 else C.Accent2), modifier = Modifier.testTag("login:code"),
            )
            Spacer(Modifier.height(6.dp))
            val left = ((expAt - now) / 1000).coerceAtLeast(0)
            Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    pairError != null -> "Не удалось получить код: $pairError"
                    expired -> "Срок действия кода истёк"
                    code != null -> "Код действует ещё %d:%02d".format(left / 60, left % 60)
                    else -> "Получаем код…"
                },
                style = T.body.copy(color = if (expired || pairError != null || (code != null && left < 30)) C.Orange else C.Text2),
                modifier = Modifier.testTag("login:timer"),
            )
            Spacer(Modifier.width(14.dp))
            TvButton("Новый QR-код", { attempt++ }, Modifier.testTag("login:newcode"), icon = Ic.Refresh, compact = true, primary = expired)
            }
        }
        Box(Modifier.width(1.dp).height(360.dp).background(C.Line))
        // email + password
        Column(Modifier.weight(1f).padding(start = 56.dp)) {
            Text("Вход по почте", style = T.h1)
            Spacer(Modifier.height(8.dp))
            Text("Используйте данные аккаунта AnimeOn", style = T.body)
            Spacer(Modifier.height(22.dp))
            TvTextField(
                email, { email = it }, "Email", Modifier.fillMaxWidth(), icon = Ic.Person,
                keyboard = KeyboardType.Email, imeAction = ImeAction.Next, tag = "login:email", outerRequester = emailReq,
                onDone = { passReq.tryFocus() },
            )
            Spacer(Modifier.height(12.dp))
            TvTextField(
                password, { password = it }, "Пароль", Modifier.fillMaxWidth(), icon = Ic.Info, password = true,
                imeAction = ImeAction.Done, tag = "login:password", outerRequester = passReq,
            )
            Spacer(Modifier.height(18.dp))
            TvButton(
                if (busy) "Входим…" else "Войти",
                {
                    if (busy) return@TvButton
                    if (email.isBlank() || password.isEmpty()) {
                        formError = "Введите email и пароль"; return@TvButton
                    }
                    busy = true
                    formError = null
                    scope.launch {
                        try {
                            Repo.login(email.trim(), password)
                            done()
                        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                            formError = when ((e as? cc.animeon.tv.data.ApiException)?.code) {
                                401, 400 -> "Неверный email или пароль"
                                429 -> "Слишком много попыток, попробуйте позже"
                                else -> cc.animeon.tv.data.NetErrors.friendly(e)
                            }
                        } finally {
                            busy = false
                        }
                    }
                },
                Modifier.fillMaxWidth().testTag("login:submit"), icon = Ic.Login, primary = true,
            )
            if (formError != null) {
                Spacer(Modifier.height(12.dp))
                Text(formError ?: "", style = T.bodyBold.copy(color = C.Red), modifier = Modifier.testTag("login:error"))
            }
        }
    }
}
