package cc.animeon.tv.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import cc.animeon.tv.R
import cc.animeon.tv.data.CatalogQuery
import cc.animeon.tv.data.Mirrors
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.Session
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** collapsed rail: items are centred between the screen edge and the content start */
val RailW = 96.dp
val RailPad = 20.dp
val ContentStart = 96.dp

enum class TabId(val label: String, val icon: ImageVector) {
    Home("Главная", Ic.Home),
    Search("Поиск", Ic.Search),
    Catalog("Каталог", Ic.Grid),
    Schedule("Расписание", Ic.Calendar),
    Together("Вместе", Ic.Group),
    Lists("Мои списки", Ic.Bookmark),
    History("История", Ic.History),
    Profile("Профиль", Ic.Person),
}

sealed interface Route {
    data class Details(val key: String, val autoplay: Boolean = false) : Route
    data class Catalog(val title: String, val query: CatalogQuery) : Route
    /** [then]: episode to start right after a successful login */
    data class Login(val then: PlayReq? = null) : Route
    /** "Подбор для вас": a full screen like the catalog, opened from the catalog (not in the nav rail) */
    object ForYou : Route
}

data class PlayReq(val id: String, val slug: String, val ep: Int, val voice: String, val start: Long)

class AppState {
    var tab by mutableStateOf(TabId.Home)
    val stack = mutableStateListOf<Route>()
    var resumeTick by mutableIntStateOf(0)
    var toast by mutableStateOf<String?>(null)
    private var toastId = 0

    val home = HomeState()
    val catalog = CatalogState(CatalogQuery())
    val search = SearchState()
    val schedule = ScheduleState()
    val lists = ListsState()
    val history = HistoryState()
    val together = TogetherState()
    val profileMem = FocusMemory()
    val detailsMem = HashMap<String, FocusMemory>()
    val presetStates = HashMap<String, CatalogState>()
    val forYou = ForYouState()

    fun open(r: Route) {
        stack.add(r)
    }

    fun selectMirror(origin: String, automatic: Boolean) {
        val previous = Prefs.origin
        Prefs.selectOrigin(origin, automatic)
        if (origin == previous) return
        reloadMirror()
        showToast("Зеркало изменено: ${origin.substringAfter("://")}")
    }

    fun reloadMirror() {
        Repo.clearMirrorCaches()
        home.data = null
        home.cont = emptyList()
        catalog.loadedQuery = null
        catalog.items.clear()
        presetStates.clear()
        forYou.reset()
        search.popular = emptyList()
        search.searched = ""
        search.results = emptyList()
        schedule.items = null
        schedule.error = null
        lists.entries = null
        lists.counts = emptyMap()
        history.items = null
        Session.load()
    }

    fun back(): Boolean {
        if (stack.isNotEmpty()) {
            stack.removeAt(stack.lastIndex)
            return true
        }
        if (tab != TabId.Home) {
            tab = TabId.Home
            return true
        }
        return false
    }

    fun tabMem(): FocusMemory = when (tab) {
        TabId.Home -> home.mem
        TabId.Search -> search.mem
        TabId.Catalog -> catalog.mem
        TabId.Schedule -> schedule.mem
        TabId.Lists -> lists.mem
        TabId.History -> history.mem
        TabId.Together -> together.mem
        TabId.Profile -> profileMem
    }

    /** Scrolls the current tab to the very top and forgets its remembered focus (re-selecting the tab in the rail). */
    suspend fun scrollTabTop() {
        runCatching {
            when (tab) {
                TabId.Home -> home.list.scrollToItem(0)
                TabId.Search -> search.grid.scrollToItem(0)
                TabId.Catalog -> catalog.grid.scrollToItem(0)
                TabId.Schedule -> schedule.list.scrollToItem(0)
                TabId.Lists -> lists.grid.scrollToItem(0)
                TabId.History -> history.grid.scrollToItem(0)
                TabId.Together -> together.grid.scrollToItem(0)
                TabId.Profile -> Unit
            }
        }
        tabMem().last = null
    }

    fun showToast(msg: String) {
        toast = msg
        toastId++
    }

    val toastKey get() = toastId
}

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_PLAY = "cc.animeon.tv.action.PLAY"
        const val ACTION_SEARCH = "cc.animeon.tv.action.SEARCH"
        const val ACTION_OPEN = "cc.animeon.tv.action.OPEN"
        const val ACTION_LOGIN_PLAY = "cc.animeon.tv.action.LOGIN_PLAY"
        const val ACTION_LOGIN = "cc.animeon.tv.action.LOGIN"
        private const val REQ_CHANNEL = 7
    }

    private val state = AppState()
    private var checkingMirror by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        checkingMirror = savedInstanceState == null && Prefs.autoMirror
        setContent {
            AnimeOnTheme {
                if (checkingMirror) {
                    LoadingBox()
                    // Resolve before any account, deep-link or playback requests start on the old mirror.
                    LaunchedEffect(Unit) {
                        Mirrors.find(Prefs.origin, Prefs.discoveredOrigin)?.let { state.selectMirror(it, automatic = true) }
                        checkingMirror = false
                        handleIntent(intent)
                    }
                } else AppRoot(state)
            }
        }
        if (savedInstanceState == null && !checkingMirror) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!checkingMirror) handleIntent(intent)
    }

    private fun playReq(i: Intent) = PlayReq(
        i.getStringExtra("id") ?: "", i.getStringExtra("slug") ?: "", i.getIntExtra("ep", 1).coerceAtLeast(1),
        i.getStringExtra("voice") ?: "", i.getLongExtra("start", 0L).coerceAtLeast(0),
    )

    /** Watch Next cards, system (voice) search, search results and "login to watch" from the player. */
    private fun handleIntent(i: Intent?) {
        val action = i?.action ?: return
        android.util.Log.i("AnimeOnLink", "intent $action")
        when (action) {
            ACTION_PLAY -> {
                val p = playReq(i)
                if (p.id.isEmpty() && p.slug.isEmpty()) return
                state.stack.clear()
                state.tab = TabId.Home
                cc.animeon.tv.player.PlayerActivity.start(this, p.id, p.slug, p.ep, p.voice, p.start)
            }
            ACTION_SEARCH -> {
                val q = i.getStringExtra("query")?.trim() ?: ""
                state.stack.clear()
                state.tab = TabId.Search
                if (q.isNotEmpty()) state.search.text = q
            }
            ACTION_OPEN -> {
                val key = i.getStringExtra("key") ?: ""
                if (key.isEmpty()) return
                state.stack.clear()
                state.open(Route.Details(key))
            }
            ACTION_LOGIN -> {
                state.tab = TabId.Together
                if (!Session.loggedIn && state.stack.lastOrNull() !is Route.Login) state.open(Route.Login())
            }
            ACTION_LOGIN_PLAY -> {
                val p = playReq(i)
                if (Session.loggedIn) cc.animeon.tv.player.PlayerActivity.start(this, p.id, p.slug, p.ep, p.voice, p.start)
                else if (state.stack.lastOrNull() !is Route.Login) state.open(Route.Login(p))
            }
        }
        i.action = null // handled once (not again after a configuration change)
    }

    /** Mic / search key of the remote: our own search screen starts listening (in-app voice search). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_SEARCH || keyCode == android.view.KeyEvent.KEYCODE_VOICE_ASSIST ||
            keyCode == android.view.KeyEvent.KEYCODE_ASSIST
        ) {
            if (event.repeatCount == 0) openVoiceSearch()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSearchRequested(): Boolean {
        openVoiceSearch()
        return true
    }

    private fun openVoiceSearch() {
        state.stack.clear()
        state.tab = TabId.Search
        state.search.voiceRequest++
    }

    override fun onResume() {
        super.onResume()
        state.resumeTick++
        // back from "Install unknown apps" with the permission granted: continue the update install
        cc.animeon.tv.update.Updater.onResume(this)
        askChannel()
    }

    /** Once per channel: the system dialog that adds our "continue watching" row to the home screen. */
    private fun askChannel() {
        val sp = getSharedPreferences("watchnext", MODE_PRIVATE)
        Thread {
            val ch = cc.animeon.tv.WatchNext.hiddenChannel()
            if (ch <= 0 || sp.getLong("asked2", -1L) == ch) return@Thread
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26) android.media.tv.TvContract.requestChannelBrowsable(this, ch)
                android.util.Log.i("AnimeOnWatchNext", "requested browsable $ch")
            } catch (t: Throwable) {
                android.util.Log.w("AnimeOnWatchNext", "requestChannelBrowsable: $t")
            }
            window.decorView.postDelayed({
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@postDelayed
                if (sp.getLong("asked2", -1L) == ch) return@postDelayed
                sp.edit().putLong("asked2", ch).apply()
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        Intent("android.media.tv.action.REQUEST_CHANNEL_BROWSABLE")
                            .putExtra("android.media.tv.extra.CHANNEL_ID", ch), REQ_CHANNEL,
                    )
                } catch (t: Throwable) {
                    android.util.Log.w("AnimeOnWatchNext", "request browsable: $t")
                }
            }, 1500)
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CHANNEL) android.util.Log.i("AnimeOnWatchNext", "channel browsable result=$resultCode")
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AppRoot(state: AppState) {
    val scope = rememberCoroutineScope()
    val contentFr = remember { FocusRequester() }
    var exitAsk by remember { mutableStateOf(false) }
    var crash by remember { mutableStateOf(cc.animeon.tv.CrashLog.pending()) }
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    // RIGHT from the rail (it overlaps the content when expanded, so 2D search finds nothing) and closing the exit
    // dialog return to the element of the current tab that had focus before
    fun focusContent(after: Long = 0) {
        scope.launch {
            if (after > 0) delay(after) // let a closing overlay leave the composition first
            val m = state.tabMem()
            if (m.last == null || !m.restore()) contentFr.tryFocus()
        }
    }
    LaunchedEffect(Unit) { Repo.refreshMe() }
    // the lists behind the marks on posters: after login / logout / a mirror change and when the app is back on screen
    LaunchedEffect(Session.version, state.resumeTick) { cc.animeon.tv.data.WatchMarks.refresh() }
    // new version on GitHub Releases (silently nothing while the repository is private)
    LaunchedEffect(Unit) {
        delay(5000)
        activity?.let { cc.animeon.tv.update.Updater.check(it) }
    }
    // BACK walks the route stack, then returns to Home; on Home it asks to confirm leaving the app
    BackHandler(enabled = !exitAsk) {
        if (!state.back()) {
            exitAsk = true
            android.util.Log.i("AnimeOnFocus", "exit dialog")
        }
    }

    Box(
        Modifier.fillMaxSize().background(C.Bg).semantics { testTagsAsResourceId = true }
    ) {
        val top = state.stack.lastOrNull()
        cc.animeon.tv.CrashLog.where = top?.toString() ?: ("tab " + state.tab.name)
        if (top == null) {
            Box(Modifier.fillMaxSize().focusRequester(contentFr).focusGroup()) {
                key(state.tab) {
                    when (state.tab) {
                        TabId.Home -> HomeScreen(state)
                        TabId.Search -> SearchScreen(state)
                        TabId.Catalog -> CatalogScreen(state, state.catalog, null)
                        TabId.Schedule -> ScheduleScreen(state)
                        TabId.Lists -> ListsScreen(state)
                        TabId.History -> HistoryScreen(state)
                        TabId.Together -> TogetherScreen(state)
                        TabId.Profile -> ProfileScreen(state)
                    }
                }
            }
            NavRail(state.tab, contentFr, onRight = { focusContent() }, onSelect = { t ->
                if (t == state.tab) {
                    scope.launch {
                        state.scrollTabTop()
                        delay(90)
                        contentFr.tryFocus() // focus leaves the rail -> it collapses
                        delay(260)
                        state.scrollTabTop() // the focused element may have been brought into view a bit lower
                    }
                    return@NavRail
                }
                state.tab = t
            })
        } else {
            key(top) {
                when (top) {
                    is Route.Details -> DetailsScreen(state, top)
                    is Route.Catalog -> {
                        val cs = state.presetStates.getOrPut(top.title + top.query.toString()) { CatalogState(top.query) }
                        CatalogScreen(state, cs, top.title)
                    }
                    is Route.Login -> LoginScreen(state, top)
                    Route.ForYou -> ForYouScreen(state)
                }
            }
        }

        // toast
        val msg = state.toast
        LaunchedEffect(state.toastKey) {
            if (msg != null) {
                delay(3200)
                state.toast = null
            }
        }
        AnimatedVisibility(
            visible = msg != null,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp).zIndex(10f),
        ) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(C.Surface3).padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Ic.Info, null, Modifier.size(18.dp), tint = C.Accent2)
                Spacer(Modifier.width(10.dp))
                Text(state.toast ?: "", style = T.bodyBold)
            }
        }
        crash?.let { c ->
            CrashDialog(c) {
                cc.animeon.tv.CrashLog.clear()
                crash = null
                focusContent(after = 80)
            }
        }
        if (crash == null && !exitAsk && cc.animeon.tv.update.Updater.dialog) {
            UpdateDialog(onClose = { focusContent(after = 80) })
        }
        if (exitAsk) ExitDialog(
            onExit = { activity?.finish() },
            onStay = {
                exitAsk = false
                focusContent(after = 80)
            },
        )
    }
}

/** Shown on the next launch after a crash: the tester can photograph the text or scan the QR code. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun CrashDialog(text: String, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val fr = remember { FocusRequester() }
    val short = remember(text) { cc.animeon.tv.CrashLog.compact(text) }
    val qr = remember(short) { runCatching { qrBitmap(short, 640).asImageBitmap() }.getOrNull() }
    Box(
        Modifier.fillMaxSize().zIndex(30f).background(Color(0xF00B0A10))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .testTag("crash:dialog"),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.fillMaxWidth(0.92f).fillMaxHeight(0.9f).clip(RoundedCornerShape(24.dp)).background(C.Surface).padding(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                Text("Приложение закрылось из-за ошибки", style = T.h1)
                Spacer(Modifier.height(8.dp))
                Text("Сфотографируйте экран или отсканируйте QR-код телефоном и отправьте текст разработчику.", style = T.body)
                Spacer(Modifier.height(14.dp))
                Text(
                    short, style = T.small.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = C.Text2),
                    modifier = Modifier.weight(1f, fill = false),
                    maxLines = 14, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(18.dp))
                TvButton("Закрыть", onClose, Modifier.focusRequester(fr).testTag("crash:close"), icon = Ic.Check, primary = true)
            }
            if (qr != null) {
                Spacer(Modifier.width(28.dp))
                Box(Modifier.size(360.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).padding(10.dp)) {
                    Image(qr, null, Modifier.fillMaxSize(), filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
                }
            }
        }
    }
    LaunchedEffect(Unit) { delay(300); fr.tryFocus() }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ExitDialog(onExit: () -> Unit, onStay: () -> Unit) {
    BackHandler(onBack = onStay)
    val fr = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize().zIndex(20f).background(Color(0xD9000000))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .testTag("exit:dialog"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(500.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface).padding(horizontal = 36.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painterResource(R.drawable.brand_cat), null,
                Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Crop,
            )
            Spacer(Modifier.height(18.dp))
            Text("Выйти из AnimeOn?", style = T.h1)
            Spacer(Modifier.height(8.dp))
            Text(
                "Прогресс просмотра сохранён — можно продолжить с того же места.", style = T.body,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(26.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvButton("Выйти", onExit, Modifier.focusRequester(fr).testTag("exit:yes"), icon = Ic.Logout, primary = true)
                TvButton("Остаться", onStay, Modifier.testTag("exit:no"))
            }
        }
    }
    LaunchedEffect(Unit) { delay(40); fr.tryFocus() }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun NavRail(current: TabId, contentFr: FocusRequester, onRight: () -> Unit, onSelect: (TabId) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val currentFr = remember { FocusRequester() }
    val railSpec: androidx.compose.animation.core.AnimationSpec<androidx.compose.ui.unit.Dp> =
        if (cc.animeon.tv.Perf.lite) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring()
    val width by animateDpAsState(if (expanded) 256.dp else RailW, animationSpec = railSpec, label = "rail")
    val user = Session.user
    Box(
        Modifier.fillMaxHeight().width(if (expanded) 440.dp else 150.dp).zIndex(5f)
            .background(
                if (expanded) Brush.horizontalGradient(listOf(Color(0xFA0B0A10), Color(0xE60B0A10), Color.Transparent))
                else Brush.horizontalGradient(
                    0f to Color(0xFF0B0A10), 0.5f to Color(0xF20B0A10), 0.6f to Color(0x990B0A10), 0.7f to Color.Transparent,
                )
            )
    ) {
        Column(
            Modifier.fillMaxHeight().width(width)
                .onFocusChanged { expanded = it.hasFocus }
                .onPreviewKeyEvent { e ->
                    if (e.key == Key.DirectionRight) {
                        if (e.type == KeyEventType.KeyDown) onRight()
                        true
                    } else false
                }
                // entering the rail always lands on the current tab (like Google TV), even after a full-screen route
                .focusProperties { enter = { currentFr } }
                .focusGroup()
                .padding(vertical = 22.dp, horizontal = RailPad),
        ) {
            Row(Modifier.height(48.dp).padding(start = (RailW - RailPad * 2 - 40.dp) / 2), verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painterResource(R.drawable.brand_cat), null,
                    Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop,
                )
                if (expanded) {
                    Spacer(Modifier.width(12.dp))
                    Text("AnimeOn", style = T.h2.copy(color = C.Text))
                }
            }
            Spacer(Modifier.weight(1f))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (t in TabId.entries) {
                    if (t == TabId.Profile) continue
                    RailItem(t, t == current, expanded, onSelect, contentFr, fr = if (t == current) currentFr else null)
                }
            }
            Spacer(Modifier.weight(1f))
            RailItem(TabId.Profile, current == TabId.Profile, expanded, onSelect, contentFr, fr = if (current == TabId.Profile) currentFr else null, label = user?.name?.ifEmpty { null } ?: if (Session.loggedIn) "Профиль" else "Войти")
        }
    }
}

@Composable
private fun RailItem(t: TabId, selected: Boolean, expanded: Boolean, onSelect: (TabId) -> Unit, contentFr: FocusRequester, fr: FocusRequester? = null, label: String = t.label) {
    FocusSurface(
        onClick = { onSelect(t) },
        modifier = Modifier.fillMaxWidth().height(46.dp).then(if (fr != null) Modifier.focusRequester(fr) else Modifier)
            .focusProperties { right = contentFr }.testTag("nav:${t.name}"),
        shape = RoundedCornerShape(12.dp),
        scale = 1.0f,
        color = if (selected) C.Accent.copy(alpha = 0.22f) else Color.Transparent,
        focusedColor = Color.White,
        contentColor = if (selected) C.Accent2 else C.Text2,
        focusedContentColor = C.Bg,
        border = false,
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            // icon centred in the collapsed item; it stays in place when the rail expands
            Box(Modifier.width(RailW - RailPad * 2).fillMaxHeight(), contentAlignment = Alignment.Center) {
                if (t == TabId.Profile && Session.user?.avatar?.isNotEmpty() == true) {
                    Img(Session.user?.avatar, Modifier.size(26.dp).clip(CircleShape))
                } else {
                    Icon(t.icon, null, Modifier.size(22.dp), tint = LocalContentColor.current)
                }
            }
            if (expanded) {
                Spacer(Modifier.width(2.dp))
                Text(label, style = T.bodyBold.copy(color = LocalContentColor.current), maxLines = 1)
            }
        }
    }
}
