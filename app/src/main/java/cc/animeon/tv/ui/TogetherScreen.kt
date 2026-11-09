package cc.animeon.tv.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import cc.animeon.tv.data.Anime
import cc.animeon.tv.data.CoWatch
import cc.animeon.tv.data.CwRoom
import cc.animeon.tv.data.Details
import cc.animeon.tv.data.HistoryItem
import cc.animeon.tv.data.LiveInfo
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.voiceLabel
import cc.animeon.tv.player.CwInvites
import cc.animeon.tv.player.RoomActivity
import cc.animeon.tv.player.plural
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- "Вместе" tab: live channel + watch-together rooms
class TogetherState {
    var filter by mutableStateOf("all")
    var rooms by mutableStateOf<List<CwRoom>?>(null)
    var cursor = ""
    var loadingMore = false
    var totalLive by mutableIntStateOf(0)
    var totalViewers by mutableIntStateOf(0)
    var live by mutableStateOf<LiveInfo?>(null)
    var error by mutableStateOf<String?>(null)
    val grid = LazyGridState()
    val mem = FocusMemory()
}

private val FILTERS = listOf("all" to "Все", "public" to "Открытые", "premium" to "Premium", "mine" to "Мои")

fun openRoom(app: AppState, ctx: Context, code: String, invite: String? = null) {
    if (!Session.loggedIn) {
        app.showToast("Войдите, чтобы смотреть вместе")
        app.open(Route.Login())
        return
    }
    RoomActivity.start(ctx, code, invite)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TogetherScreen(app: AppState) {
    val s = app.together
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var joinAsk by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf(false) }
    var create by remember { mutableStateOf<HistoryItem?>(null) }

    suspend fun load(reset: Boolean) {
        val f = s.filter
        try {
            val p = CoWatch.rooms(f, if (reset) "" else s.cursor)
            if (f != s.filter) return
            s.rooms = if (reset) p.rooms else (s.rooms.orEmpty() + p.rooms).distinctBy { it.code }
            s.cursor = p.cursor
            s.totalLive = p.totalLive
            s.totalViewers = p.totalViewers
            s.error = null
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            if (reset) s.error = CoWatch.message(e)
            if (s.rooms == null) s.rooms = emptyList()
        }
    }
    LaunchedEffect(s.filter, Session.version, app.resumeTick) {
        launch { s.live = cc.animeon.tv.data.attempt { CoWatch.live() }.getOrNull() ?: s.live }
        load(true)
        // the list is live: refresh while the screen is open
        while (true) {
            delay(30_000)
            launch { s.live = cc.animeon.tv.data.attempt { CoWatch.live() }.getOrNull() ?: s.live }
            load(true)
        }
    }
    LaunchedEffect(s.grid) {
        snapshotFlow { s.grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last ->
                val n = s.rooms?.size ?: 0
                if (n > 0 && last >= n - 3 && s.cursor.isNotEmpty() && !s.loadingMore) {
                    s.loadingMore = true
                    load(false)
                    s.loadingMore = false
                }
            }
    }
    LaunchedEffect(Unit) {
        delay(80)
        if (!s.mem.restore()) s.mem.restore("tg:live")
    }

    val rooms = s.rooms
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = s.grid,
        modifier = Modifier.fillMaxSize().testTag("together"),
        contentPadding = PaddingValues(start = ContentStart, end = 48.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        fullSpan("title") {
            Row(Modifier.padding(top = 28.dp), verticalAlignment = Alignment.Bottom) {
                Text("Смотреть вместе", style = T.h1)
                if (s.totalLive > 0) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "${s.totalLive} ${plural(s.totalLive, "комната", "комнаты", "комнат")} · ${s.totalViewers} ${plural(s.totalViewers, "зритель", "зрителя", "зрителей")}",
                        style = T.body, color = C.Text3, modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
        }
        fullSpan("hero") {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                LiveCard(s.live, Modifier.width(420.dp).memo(s.mem, "tg:live")) { RoomActivity.startLive(ctx) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Синхронный просмотр с друзьями: пауза, перемотка и серии — у всех одновременно, плюс общий чат.", style = T.body)
                    TvButton("Создать комнату", { if (!Session.loggedIn) app.open(Route.Login()) else pick = true }, Modifier.memo(s.mem, "tg:create").testTag("tg:create"), icon = Ic.Add, primary = true)
                    TvButton("Войти по коду", { if (!Session.loggedIn) app.open(Route.Login()) else joinAsk = true }, Modifier.memo(s.mem, "tg:code").testTag("tg:code"), icon = Ic.Login)
                }
            }
        }
        fullSpan("filters") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                for ((k, l) in FILTERS) {
                    TvChip(l, s.filter == k, {
                        if (s.filter != k) {
                            s.filter = k
                            s.rooms = null
                            s.cursor = ""
                        }
                    }, Modifier.memo(s.mem, "tg:f:$k").testTag("tg:f:$k"))
                }
            }
        }
        when {
            rooms == null -> fullSpan("loading") { Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { Spinner() } }
            rooms.isEmpty() -> fullSpan("empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        s.error ?: when (s.filter) {
                            "mine" -> if (Session.loggedIn) "У вас пока нет комнат" else "Войдите, чтобы видеть свои комнаты"
                            else -> "Сейчас нет открытых комнат"
                        }, style = T.h2,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("Создайте свою и пригласите друзей — или загляните в общий эфир.", style = T.body)
                }
            }
            else -> items(rooms, key = { it.code }) { r ->
                RoomCard(r, Modifier.memo(s.mem, "tg:r:${r.code}").testTag("tg:room:${r.code}")) { openRoom(app, ctx, r.code) }
            }
        }
    }

    if (joinAsk) JoinCodeDialog(onClose = { joinAsk = false }) { code, inv ->
        joinAsk = false
        openRoom(app, ctx, code, inv)
    }
    if (pick) PickAnimePanel(onClose = { pick = false }) { h ->
        pick = false
        create = h
    }
    create?.let { h ->
        TogetherPanel(app, h.anime, null, h.episode, h.translation, onClose = { create = null })
    }
}

@Composable
private fun LiveCard(info: LiveInfo?, modifier: Modifier, onClick: () -> Unit) {
    val slot = info?.slot
    var focused by remember { mutableStateOf(false) }
    FocusSurface(
        onClick = onClick,
        modifier = modifier.aspectRatio(16f / 9f).onFocusChanged { focused = it.isFocused }.testTag("tg:live"),
        shape = RoundedCornerShape(14.dp),
        scale = 1.04f,
        glow = true,
        color = C.Surface2,
        focusedColor = C.Surface2,
    ) {
        Img(slot?.screenshot?.ifEmpty { null } ?: slot?.poster, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x33000000), Color(0xE6000000)))))
        Row(Modifier.align(Alignment.TopStart).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("ЭФИР", bg = C.Red, fg = Color.White, icon = Ic.Live)
            if ((info?.viewers ?: 0) > 0) Pill("${info?.viewers}", icon = Ic.Group)
        }
        Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
            Text("Общий эфир AnimeOn", style = T.smallBold.copy(color = C.Accent2))
            Text(slot?.animeTitle ?: "Сейчас пауза в эфире", style = T.h2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (slot != null) Text(
                listOfNotNull(if (slot.episode > 0) "Серия ${slot.episode}" else null, slot.translation.ifEmpty { null }?.let { voiceLabel(it) }).joinToString(" · "),
                style = T.small,
            )
        }
        if (focused) Icon(Ic.Play, null, Modifier.align(Alignment.Center).size(44.dp), tint = Color.White)
    }
}

@Composable
fun RoomCard(r: CwRoom, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        FocusSurface(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).onFocusChanged { focused = it.isFocused },
            shape = RoundedCornerShape(10.dp),
            scale = 1.07f,
            glow = true,
            color = C.Surface2,
            focusedColor = C.Surface2,
        ) {
            Img(r.screenshot.ifEmpty { r.poster }, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x22000000), Color(0xCC000000)), startY = 40f)))
            Row(Modifier.align(Alignment.TopStart).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                when {
                    r.status == "ended" -> Pill("Завершена", bg = Color(0xCC000000), fg = C.Text3)
                    r.isPlaying -> Pill("Идёт", bg = Color(0xCC065F46), fg = C.Green, icon = Ic.Play)
                    else -> Pill("Пауза", bg = Color(0xCC000000), fg = C.Text2, icon = Ic.Pause)
                }
                if (r.type == "premium") Pill("Premium", bg = Color(0xCC78350F), fg = C.Yellow, icon = Ic.Star)
                if (r.type == "private" || r.hasPassword) Pill("", bg = Color(0xCC000000), icon = Ic.Lock)
            }
            Pill(
                "${r.viewersCount.coerceAtLeast(0)}" + if (r.capacity > 0) " / ${r.capacity}" else "",
                Modifier.align(Alignment.TopEnd).padding(6.dp), bg = Color(0xCC000000), icon = Ic.Group,
            )
            Row(Modifier.align(Alignment.BottomStart).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Img(r.hostAvatar, Modifier.size(22.dp).clip(CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(r.hostName, style = T.smallBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (focused) Icon(Ic.Play, null, Modifier.align(Alignment.Center).size(38.dp), tint = Color.White)
        }
        Spacer(Modifier.height(8.dp))
        Text(r.animeTitle.ifEmpty { r.title }, style = T.bodyBold, color = if (focused) C.Text else C.Text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = listOfNotNull(
            r.title.takeIf { it.isNotEmpty() && it != r.animeTitle },
            if (r.episode > 0) "серия ${r.episode}" else null,
            r.translation.ifEmpty { null }?.let { voiceLabel(it) },
        ).joinToString(" · ")
        if (sub.isNotEmpty()) Text(sub, style = T.small, color = C.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- dialog helpers
/**
 * Closes an overlay on BACK. Only a full press (down + up) delivered to us counts: when the IME is up it consumes
 * the BACK key-down to hide itself and the key-up still reaches the app — closing on that orphan key-up removes the
 * text field mid IME-hide animation, and Gboard for TV then stays "shown" invisibly and eats every D-pad key.
 */
fun Modifier.backCloses(onClose: () -> Unit): Modifier = composed {
    var down by remember { mutableStateOf(false) }
    Modifier.onPreviewKeyEvent { e ->
        if (e.key == androidx.compose.ui.input.key.Key.Back) {
            when (e.type) {
                androidx.compose.ui.input.key.KeyEventType.KeyDown -> down = true
                androidx.compose.ui.input.key.KeyEventType.KeyUp -> if (down) { down = false; onClose() }
            }
            true
        } else false
    }
}

/** Hides the soft keyboard of this window for real (the Compose controller is a no-op once the field is gone). */
@Composable
fun HideImeOnDispose() {
    val view = androidx.compose.ui.platform.LocalView.current
    val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            kb?.hide()
            cc.animeon.tv.data.attempt {
                val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.hideSoftInputFromWindow(view.windowToken, 0)
            }
        }
    }
}

// ---------------------------------------------------------------- join by code
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun JoinCodeDialog(onClose: () -> Unit, onJoin: (String, String?) -> Unit) {
    BackHandler(onBack = onClose)
    HideImeOnDispose()
    var code by remember { mutableStateOf("") }
    var inv by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    val fr = remember { FocusRequester() }
    fun go() {
        val (c, i) = CwInvites.parse(code)
        if (c.length < 4) {
            err = "Введите код комнаты — он есть в приглашении"
            return
        }
        onJoin(c, inv.trim().uppercase().ifEmpty { null } ?: i)
    }
    Box(
        Modifier.fillMaxSize().zIndex(20f).background(Color(0xD9000000))
            .focusProperties { exit = { FocusRequester.Cancel } }
            // the trap swallows BACK (it becomes a focus exit): close on key-up here
            .backCloses(onClose)
            .focusGroup()
            .testTag("tg:joindialog"),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.width(520.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface).padding(horizontal = 32.dp, vertical = 28.dp)) {
            Text("Войти по коду", style = T.h1)
            Spacer(Modifier.height(6.dp))
            Text("Код комнаты есть в приглашении: например, TVGXNAY7U8. Для закрытой комнаты нужен ещё код приглашения.", style = T.body)
            Spacer(Modifier.height(18.dp))
            TvTextField(code, { code = it.trim(); err = null }, "Код комнаты", Modifier.fillMaxWidth(), icon = Ic.Group, keyboard = KeyboardType.Ascii, tag = "tg:codefield", outerRequester = fr)
            Spacer(Modifier.height(12.dp))
            TvTextField(inv, { inv = it.trim() }, "Код приглашения (если есть)", Modifier.fillMaxWidth(), icon = Ic.Lock, keyboard = KeyboardType.Ascii, tag = "tg:invfield", onDone = { go() })
            err?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = T.body.copy(color = C.Red))
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Войти", { go() }, Modifier.testTag("tg:joingo"), icon = Ic.Login, primary = true)
                TvButton("Отмена", onClose, icon = Ic.Close)
            }
        }
    }
    LaunchedEffect(Unit) { delay(50); fr.tryFocus() }
}

// ---------------------------------------------------------------- pick what to watch (from the history)
@Composable
private fun PickAnimePanel(onClose: () -> Unit, onPick: (HistoryItem) -> Unit) {
    var items by remember { mutableStateOf<List<HistoryItem>?>(null) }
    LaunchedEffect(Unit) {
        items = cc.animeon.tv.data.attempt { Repo.history(1) }.getOrNull()?.distinctBy { it.anime.id } ?: emptyList()
    }
    SidePanel("Что смотрим?", onClose, width = 460.dp) {
        item {
            Text("Недавно просмотренные. Любое другое аниме: откройте его страницу и нажмите «Вместе».", style = T.small, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        }
        val l = items
        if (l == null) item { Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Spinner() } }
        else if (l.isEmpty()) item { Text("История пуста — выберите аниме в каталоге и нажмите «Вместе».", style = T.body, modifier = Modifier.padding(12.dp)) }
        else items(l, key = { it.anime.id }) { h ->
            OptionItem(
                h.anime.title, false, { onPick(h) }, sub = "Серия ${h.episode}" + (h.translation.ifEmpty { null }?.let { " · " + voiceLabel(it) } ?: ""),
                requestFocus = h == l.first(), modifier = Modifier.testTag("pick:${h.anime.key}"),
                leading = { Img(h.anime.poster, Modifier.width(34.dp).height(48.dp).clip(RoundedCornerShape(6.dp))) },
            )
        }
    }
}

// ---------------------------------------------------------------- rooms of a title + create a room
private val CAPACITIES = listOf(2, 5, 10, 20, 50)
private val POLICIES = listOf("host", "mods", "everyone")

/**
 * "Вместе" for one title: rooms already watching it, and a new room (episode, voice, access, who controls the player).
 * [det] may be null: it is loaded here.
 */
@Composable
fun TogetherPanel(app: AppState, anime: Anime, det: Details?, startEp: Int, startVoice: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf(det ?: Repo.cachedDetails(anime.key)) }
    var rooms by remember { mutableStateOf<List<CwRoom>>(emptyList()) }
    var mode by remember { mutableStateOf("main") }
    var ep by remember { mutableIntStateOf(startEp.coerceAtLeast(1)) }
    var voice by remember { mutableStateOf(startVoice) }
    val premium = Session.user?.premium == true
    var type by remember { mutableStateOf("private") }
    var policy by remember { mutableStateOf("host") }
    var cap by remember { mutableIntStateOf(10) }
    var autoNext by remember { mutableStateOf(true) }
    var creating by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(anime.key) {
        if (d == null) d = cc.animeon.tv.data.attempt { Repo.details(anime.key) }.getOrNull()
        rooms = cc.animeon.tv.data.attempt { CoWatch.rooms("all", limit = 50).rooms }.getOrNull().orEmpty()
            .filter { it.animeId == (d?.anime?.id ?: anime.id) && it.status != "ended" }
    }
    val dd = d
    val voices = dd?.voices.orEmpty()
    // a voice that has the chosen episode (the room plays the site's own streams)
    val v = voices.firstOrNull { it.name == voice && ep in it.episodes }
        ?: cc.animeon.tv.data.FavVoices.ordered(voices).firstOrNull { ep in it.episodes }
        ?: voices.firstOrNull { it.name == voice }
    val eps = (v?.episodes ?: dd?.episodes?.toSet() ?: emptySet()).sorted()

    fun create() {
        if (creating) return
        val a = dd?.anime ?: anime
        creating = true
        err = null
        scope.launch {
            try {
                val s = CoWatch.create(
                    title = a.title.take(80), type = type, animeId = a.id, episode = ep, translation = v?.name ?: voice,
                    capacity = cap, controlPolicy = policy, autoNext = autoNext,
                )
                val code = s.room?.code ?: throw IllegalStateException("no room")
                val inv = CwInvites.parse(s.inviteUrl).second
                onClose()
                RoomActivity.start(ctx, code, inv, created = true)
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                err = CoWatch.message(e)
            } finally {
                creating = false
            }
        }
    }

    key(mode) {
        when (mode) {
            "ep" -> SidePanel("Серия", { mode = "main" }, selected = eps.indexOf(ep)) {
                items(eps) { e -> OptionItem("Серия $e", e == ep, { ep = e; mode = "main" }, requestFocus = e == ep, modifier = Modifier.testTag("cr:ep:$e")) }
            }
            "voice" -> {
                val ordered = remember(voices) { cc.animeon.tv.data.FavVoices.ordered(voices) }
                SidePanel("Озвучка", { mode = "main" }, selected = ordered.indexOfFirst { it.name == v?.name }) {
                    items(ordered) { o ->
                        val has = ep in o.episodes
                        OptionItem(
                            o.label, o.name == v?.name, { voice = o.name; if (!has) o.episodes.minOrNull()?.let { ep = it }; mode = "main" },
                            sub = if (has) null else "нет серии $ep · ${o.episodes.size} сер.", requestFocus = o.name == v?.name,
                        )
                    }
                }
            }
            else -> SidePanel("Смотреть вместе", onClose, width = 460.dp) {
                item { Text(anime.title, style = T.title, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)) }
                if (rooms.isNotEmpty()) {
                    item { Text("Уже смотрят", style = T.smallBold.copy(color = C.Text3), modifier = Modifier.padding(start = 4.dp, top = 6.dp)) }
                    items(rooms, key = { "r:" + it.code }) { r ->
                        OptionItem(
                            r.title.ifEmpty { r.animeTitle }, false, { onClose(); openRoom(app, ctx, r.code) },
                            sub = listOfNotNull("серия ${r.episode}", r.hostName.ifEmpty { null }, "${r.viewersCount} ${plural(r.viewersCount, "зритель", "зрителя", "зрителей")}").joinToString(" · "),
                            leading = { Img(r.hostAvatar, Modifier.size(30.dp).clip(CircleShape)) },
                            modifier = Modifier.testTag("cr:room:${r.code}"),
                        )
                    }
                    item { Text("Новая комната", style = T.smallBold.copy(color = C.Text3), modifier = Modifier.padding(start = 4.dp, top = 10.dp)) }
                }
                if (dd == null) {
                    item { Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) { Spinner() } }
                } else if (voices.isEmpty()) {
                    item { Text("У этого аниме пока нет серий для совместного просмотра.", style = T.body, modifier = Modifier.padding(12.dp)) }
                } else {
                    item(key = "ep") { OptionItem("Серия", false, { mode = "ep" }, sub = "$ep", requestFocus = rooms.isEmpty(), modifier = Modifier.testTag("cr:ep")) }
                    item(key = "voice") { OptionItem("Озвучка", false, { mode = "voice" }, sub = v?.label ?: voiceLabel(voice), modifier = Modifier.testTag("cr:voice")) }
                    item(key = "type") {
                        val types = if (premium) listOf("private", "public", "premium") else listOf("private", "public")
                        OptionItem(
                            "Доступ", false, { type = types[(types.indexOf(type) + 1) % types.size] },
                            sub = CoWatch.typeLabel(type) + when (type) {
                                "public" -> " — видна всем в списке"
                                "premium" -> " — только для Premium"
                                else -> " — по ссылке или коду"
                            },
                            modifier = Modifier.testTag("cr:type"),
                        )
                    }
                    item(key = "policy") { OptionItem("Кто управляет плеером", false, { policy = POLICIES[(POLICIES.indexOf(policy) + 1) % POLICIES.size] }, sub = CoWatch.policyLabel(policy), modifier = Modifier.testTag("cr:policy")) }
                    item(key = "cap") { OptionItem("Мест в комнате", false, { cap = CAPACITIES[(CAPACITIES.indexOf(cap) + 1) % CAPACITIES.size] }, sub = "$cap", modifier = Modifier.testTag("cr:cap")) }
                    item(key = "auto") { OptionItem("Следующая серия автоматически", autoNext, { autoNext = !autoNext }, sub = if (autoNext) "Включено" else "Выключено", modifier = Modifier.testTag("cr:auto")) }
                    err?.let { e -> item(key = "err") { Text(e, style = T.body.copy(color = C.Red), modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) } }
                    item(key = "go") {
                        Box(Modifier.padding(top = 10.dp)) {
                            TvButton(if (creating) "Создаём…" else "Создать и войти", { create() }, Modifier.testTag("cr:go"), icon = Ic.Group, primary = true)
                        }
                    }
                }
            }
        }
    }
}
