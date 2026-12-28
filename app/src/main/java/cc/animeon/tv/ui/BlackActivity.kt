package cc.animeon.tv.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import cc.animeon.tv.data.*
import cc.animeon.tv.player.PlayerController
import cc.animeon.tv.player.PlayerScreen
import cc.animeon.tv.player.createPlayer
import coil.ImageLoader
import coil.request.CachePolicy
import kotlinx.coroutines.delay

/** One private screen stack. No catalogue state, URLs or play requests in saved state or intents. */
class BlackActivity : ComponentActivity() {
    private var api: BlackApi? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val service = BlackApi().also { api = it }
        setContent { AnimeOnTheme { BlackScreen(service) { finish() } } }
    }

    override fun onStop() {
        super.onStop()
        api?.close()
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        api?.close()
        super.onDestroy()
    }
}

private fun Throwable.explain(step: String) =
    if (this is BlackError) message.orEmpty() else "$step: нет ответа от сервера. Проверьте подключение."

@Composable
internal fun BlackScreen(api: BlackApi, exit: () -> Unit) {
    val ctx = LocalContext.current
    var ready by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val locked by api.locked.collectAsState()
    LaunchedEffect(api) {
        attempt { api.enter() }.onSuccess { ready = true }.onFailure { error = it.explain("Вход в Black") }
    }
    BlackTheme {
        Box(Modifier.fillMaxSize().clubLight()) {
            when {
                locked != null || error != null -> MessageBox("AnimeOn Black", locked ?: error.orEmpty(), action = "Вернуться в AnimeOn", onAction = exit)
                !ready -> LoadingBox()
                else -> {
                    val images = remember { ImageLoader.Builder(ctx).diskCachePolicy(CachePolicy.DISABLED).diskCache(null).build() }
                    DisposableEffect(images) { onDispose { images.shutdown() } }
                    CompositionLocalProvider(LocalPrivateImages provides images) { ClubCatalog(api, exit) }
                }
            }
        }
    }
}

@Composable
private fun ClubCatalog(api: BlackApi, exit: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var query by remember { mutableStateOf(CatalogQuery()) }
    var selected by remember { mutableStateOf<Anime?>(null) }
    val grid = remember(query) { LazyGridState() }
    val mem = remember(query) { FocusMemory() }
    val items = remember(query) { mutableStateListOf<Anime>() }
    var page by remember(query) { mutableIntStateOf(1) }
    var pages by remember(query) { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember(query) { mutableStateOf(true) }
    var error by remember(query) { mutableStateOf<String?>(null) }

    LaunchedEffect(query, page, retry) {
        loading = true
        error = null
        attempt { api.catalog(query, page) }.onSuccess { data ->
            pages = if (data.items.isEmpty()) page else data.totalPages
            items.addAll(data.items)
        }.onFailure { error = it.explain("Каталог Black") }
        loading = false
    }
    val title = selected
    if (title != null) {
        ClubDetails(api, title) { selected = null }
        return
    }
    BackHandler {
        if (query.search.isNotEmpty()) { input = ""; query = query.copy(search = "") } else exit()
    }
    val field = remember { FocusRequester() }
    LaunchedEffect(query, items.isNotEmpty()) {
        if (items.isNotEmpty()) { delay(60); mem.restore("g:0") }
        else field.tryFocus()
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(Club.ink.copy(alpha = .72f)).padding(start = 48.dp, end = 48.dp, top = 20.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            ClubWordmark()
            ClubBadge()
            TvTextField(input, { input = it }, "Поиск в Black", Modifier.weight(1f), icon = Ic.Search,
                tag = "black:search", outerRequester = field, onDone = { query = query.copy(search = input.trim()) })
            TvChip("Популярное", query.sort == "votes", { query = query.copy(sort = "votes") })
            TvChip("Новые", query.sort == "updated", { query = query.copy(sort = "updated") })
            TvButton("Выйти", exit, icon = Ic.Logout, compact = true)
        }
        when {
            items.isEmpty() && loading -> LoadingBox()
            items.isEmpty() && error != null -> MessageBox("Каталог Black", error.orEmpty(), action = "Повторить", onAction = { retry++ })
            items.isEmpty() -> MessageBox("Ничего не найдено", "Попробуйте изменить запрос.", action = "К поиску", onAction = { field.tryFocus() })
            else -> PosterGrid(items, grid, mem, { selected = it }, marks = false, privateGrid = true,
                onNearEnd = { if (!loading && error == null && page < pages) { loading = true; page++ } },
                footer = {
                    if (loading) fullSpan("loading") { Spinner() }
                    if (error != null) fullSpan("error") { TvButton("Повторить загрузку", { retry++ }, icon = Ic.Refresh) }
                })
        }
    }
}

@Composable
private fun ClubDetails(api: BlackApi, item: Anime, back: () -> Unit) {
    var details by remember { mutableStateOf<Details?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var chooseVoice by remember { mutableStateOf(false) }
    var voice by remember { mutableStateOf<Voice?>(null) }
    var episode by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    LaunchedEffect(item.key) {
        attempt { api.details(item.key) }.onSuccess { d ->
            voice = FavVoices.ordered(d.voices).firstOrNull()
            episode = voice?.vodEpisodes?.minOrNull() ?: 0
            details = d
        }.onFailure { error = it.explain("Карточка Black") }
    }
    val d = details
    val v = voice
    if (playing && d != null && v != null) {
        ClubPlayer(api, d, v, episode) { ctl ->
            ctl.voice?.let { voice = it }
            if (ctl.episode > 0) episode = ctl.episode
            playing = false
        }
        return
    }
    BackHandler { if (chooseVoice) chooseVoice = false else back() }
    if (error != null) { MessageBox("AnimeOn Black", error.orEmpty(), action = "В каталог", onAction = back); return }
    if (d == null) { LoadingBox(); return }
    val a = d.anime
    val focus = remember { FocusRequester() }
    LaunchedEffect(chooseVoice) { if (!chooseVoice) focus.tryFocus() }
    Column(Modifier.fillMaxSize().padding(top = 30.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Row(Modifier.padding(horizontal = 48.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            val frame = RoundedCornerShape(12.dp)
            Img(a.poster, Modifier.size(156.dp, 234.dp).border(1.5.dp, Club.rim, frame).clip(frame), fallback = d.alternatePoster)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClubBadge()
                    if (a.rating > 0) RatingPill(a.rating)
                    Text((listOfNotNull(a.year.takeIf { it > 0 }?.toString()) + a.genres.take(4)).joinToString(" · "), style = T.body, maxLines = 1)
                }
                Text(a.title, style = Club.heading(T.h1), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(a.description, style = T.body, color = Club.muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (v != null) {
                        TvButton("Смотреть · серия $episode", { playing = true }, Modifier.focusRequester(focus), icon = Ic.Play, primary = true)
                        TvButton(v.label, { chooseVoice = true }, Modifier.widthIn(max = 215.dp), icon = Ic.Mic)
                    } else Text("Серии Black недоступны", style = T.body)
                    TvButton("В каталог", back, if (v == null) Modifier.focusRequester(focus) else Modifier, icon = Ic.Grid)
                }
            }
        }
        if (v != null) key(v.name) {
            val eps = v.vodEpisodes.sorted()
            CardRow("Серии", eps, extra = v.label, key = { it }, entryIndex = eps.indexOf(episode).coerceAtLeast(0)) { _, ep ->
                WideCard(d.episodeShots[ep]?.firstOrNull() ?: a.backdrop, "Серия $ep", v.label,
                    { episode = ep; playing = true }, fallback = a.poster, current = ep == episode)
            }
        }
    }
    if (chooseVoice) SidePanel("Озвучка", { chooseVoice = false }, selected = d.voices.indexOf(v)) {
        items(d.voices) { choice ->
            OptionItem(choice.label, v == choice, {
                voice = choice
                if (episode !in choice.vodEpisodes) episode = choice.vodEpisodes.minOrNull() ?: 0
                chooseVoice = false
            }, sub = "${choice.vodEpisodes.size} сер.", requestFocus = v == choice)
        }
    }
}

@Composable
private fun ClubPlayer(api: BlackApi, details: Details, voice: Voice, episode: Int, back: (PlayerController) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember { createPlayer(context, networkOnly = true) }
    val ctl = remember { PlayerController(player, scope, details.anime.id, details.anime.slug, api, details) }
    DisposableEffect(ctl) { onDispose { ctl.release(); player.release() } }
    LaunchedEffect(ctl) { ctl.load(episode, voice.name, 0L) }
    PlayerScreen(ctl, player, onExit = { back(ctl) })
}
