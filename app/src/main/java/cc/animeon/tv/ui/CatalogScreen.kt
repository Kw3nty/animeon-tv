package cc.animeon.tv.ui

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import cc.animeon.tv.data.Anime
import cc.animeon.tv.data.CatalogQuery
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.kindLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- shared grid
@Composable
fun PosterGrid(
    items: List<Anime>,
    state: LazyGridState,
    mem: FocusMemory,
    onOpen: (Anime) -> Unit,
    modifier: Modifier = Modifier,
    columns: Int = 6,
    subtitle: (Anime) -> String? = { null },
    badge: (Anime) -> String? = { null },
    onNearEnd: (() -> Unit)? = null,
    onLong: ((Anime) -> Unit)? = null,
    footer: (LazyGridScope.() -> Unit)? = null,
    header: (LazyGridScope.() -> Unit)? = null,
    marks: Boolean = true,
    privateGrid: Boolean = false,
) {
    if (onNearEnd != null) {
        LaunchedEffect(state, items.size) {
            snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .distinctUntilChanged()
                .collect { last -> if (items.isNotEmpty() && last >= items.size - columns * 2) onNearEnd() }
        }
    }
    val lastRepeat = remember { longArrayOf(0L) }
    val repeatGap = if (cc.animeon.tv.Perf.lite) 120L else 85L
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        modifier = modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount > 0 &&
                (e.key == androidx.compose.ui.input.key.Key.DirectionDown || e.key == androidx.compose.ui.input.key.Key.DirectionUp)
            ) {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastRepeat[0] < repeatGap) true else { lastRepeat[0] = now; false }
            } else false
        },
        // In Black the focused poster grows by 8% and has a 14 dp halo. Keep both inside the grid's clip.
        contentPadding = PaddingValues(start = if (privateGrid) 48.dp else ContentStart, end = 48.dp,
            top = if (privateGrid) 26.dp else 8.dp, bottom = 56.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        header?.invoke(this)
        itemsIndexed(items, key = { i, a -> "${a.key}#$i" }, contentType = { _, _ -> "poster" }) { i, a ->
            PosterCard(
                a, onClick = { onOpen(a) }, width = Dp.Unspecified,
                subtitle = subtitle(a), badge = badge(a),
                onLongClick = onLong?.let { f -> { f(a) } },
                modifier = Modifier.memo(mem, if (privateGrid) "g:$i" else "g:${a.key}"),
                mark = marks,
            )
        }
        footer?.invoke(this)
    }
}

fun LazyGridScope.fullSpan(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

// ---------------------------------------------------------------- text field for TV
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    password: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    tag: String = "field",
    outerRequester: FocusRequester = remember { FocusRequester() },
    /** open the keyboard right away (message dialogs) */
    autoEdit: Boolean = false,
    onDone: () -> Unit = {},
) {
    var editing by remember { mutableStateOf(autoEdit) }
    val inner = remember { FocusRequester() }
    val fm = androidx.compose.ui.platform.LocalFocusManager.current
    var hadFocus by remember { mutableStateOf(false) }
    Box(modifier.height(52.dp)) {
        FocusSurface(
            onClick = { editing = true },
            modifier = Modifier.fillMaxSize().focusRequester(outerRequester).testTag(tag),
            shape = RoundedCornerShape(14.dp),
            scale = 1.02f,
            color = C.Surface2,
            focusedColor = C.Surface3,
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(icon, null, Modifier.size(20.dp), tint = C.Text2)
                    Spacer(Modifier.width(12.dp))
                }
                if (!editing) {
                    val shown = if (password) "•".repeat(value.length) else value
                    Text(
                        shown.ifEmpty { placeholder }, style = T.title.copy(fontSize = T.body.fontSize),
                        color = if (value.isEmpty()) C.Text3 else C.Text, maxLines = 1,
                    )
                }
            }
        }
        if (editing) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = T.title.copy(fontSize = T.body.fontSize, color = C.Text),
                cursorBrush = SolidColor(C.Accent2),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard, imeAction = imeAction),
                keyboardActions = KeyboardActions(onAny = {
                    editing = false
                    outerRequester.tryFocus()
                    onDone()
                }),
                modifier = Modifier.fillMaxSize().padding(start = if (icon != null) 50.dp else 18.dp, end = 18.dp, top = 15.dp)
                    .focusRequester(inner)
                    .onPreviewKeyEvent { e ->
                        // D-pad up/down leaves the field, BACK (after the keyboard is hidden) stops editing
                        when (e.key) {
                            androidx.compose.ui.input.key.Key.DirectionDown, androidx.compose.ui.input.key.Key.DirectionUp -> {
                                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) {
                                    val dir = if (e.key == androidx.compose.ui.input.key.Key.DirectionDown) androidx.compose.ui.focus.FocusDirection.Down
                                    else androidx.compose.ui.focus.FocusDirection.Up
                                    if (!fm.moveFocus(dir)) { editing = false; outerRequester.tryFocus() }
                                }
                                true
                            }
                            androidx.compose.ui.input.key.Key.Back -> {
                                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyUp) { editing = false; outerRequester.tryFocus() }
                                true
                            }
                            else -> false
                        }
                    }
                    .onFocusChanged {
                        if (it.isFocused) hadFocus = true
                        else if (hadFocus) {
                            hadFocus = false
                            editing = false
                        }
                    }
                    .testTag("$tag:input"),
            )
            LaunchedEffect(Unit) {
                delay(30)
                inner.tryFocus()
            }
        }
    }
}

// ---------------------------------------------------------------- catalog
class CatalogState(initial: CatalogQuery) {
    var query by mutableStateOf(initial)
    val items = mutableStateListOf<Anime>()
    var page = 0
    var totalPages = 1
    var total by mutableStateOf(0)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var loadedQuery: CatalogQuery? = null
    val grid = LazyGridState()
    val mem = FocusMemory()

    private var gen = 0

    suspend fun reload() {
        gen++ // a page request still in flight for the previous filters must not block or overwrite this one
        loading = false
        items.clear()
        page = 0
        totalPages = 1
        loadedQuery = query
        more()
    }

    suspend fun more() {
        if (loading || page >= totalPages) return
        loading = true
        error = null
        val q = query
        val g = gen
        try {
            val p = Repo.catalog(q, page + 1)
            if (g != gen || q != query) return
            page = p.page
            totalPages = p.totalPages.coerceAtLeast(page)
            total = p.total
            val have = items.map { it.key }.toHashSet()
            items.addAll(p.items.filter { have.add(it.key) })
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            if (g == gen) error = cc.animeon.tv.data.NetErrors.friendly(e)
        } finally {
            if (g == gen) loading = false
        }
    }
}

private val sorts = listOf(
    "votes" to "По популярности", "rating" to "По рейтингу", "updated" to "По обновлению",
    "date" to "По дате добавления", "name" to "По названию",
)
private val statuses = listOf("" to "Любой статус", "ongoing" to "Онгоинги", "released" to "Вышедшие", "anons" to "Анонсы")
private val kinds = listOf("" to "Любой тип") + listOf("tv", "movie", "ova", "ona", "special", "tv_special", "music").map { it to kindLabel(it) }
private val years: List<Triple<String, Int, Int>> = buildList {
    add(Triple("Любой год", 0, 0))
    val cur = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    for (y in cur downTo cur - 9) add(Triple(y.toString(), y, y))
    add(Triple("2010–2015", 2010, 2015))
    add(Triple("2000–2009", 2000, 2009))
    add(Triple("1990–1999", 1990, 1999))
    add(Triple("До 1990", 1900, 1989))
}

@Composable
fun CatalogScreen(app: AppState, s: CatalogState, title: String?) {
    val scope = rememberCoroutineScope()
    var panel by remember { mutableStateOf<String?>(null) }
    var genres by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(s.query) {
        if (s.loadedQuery != s.query) s.reload()
    }
    LaunchedEffect(Unit) {
        genres = cc.animeon.tv.data.attempt { Repo.genres() }.getOrDefault(emptyList())
    }
    val firstChip = remember { FocusRequester() }
    LaunchedEffect(s.items.isNotEmpty()) {
        delay(50)
        if (!s.mem.restore()) firstChip.tryFocus()
    }
    val q = s.query
    Box(Modifier.fillMaxSize()) {
        PosterGrid(
            items = s.items,
            state = s.grid,
            mem = s.mem,
            onOpen = { app.open(Route.Details(it.key)) },
            onNearEnd = { scope.launch { s.more() } },
            header = {
                fullSpan("title") {
                    Column(Modifier.padding(top = 28.dp, bottom = 6.dp)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(title ?: "Каталог", style = T.h1)
                            if (s.total > 0) {
                                Spacer(Modifier.width(12.dp))
                                Text(titlesCountRu(s.total), style = T.body, color = C.Text3, modifier = Modifier.padding(bottom = 4.dp))
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 2.dp)) {
                            item {
                                TvChip(sorts.firstOrNull { it.first == q.sort }?.second ?: "Сортировка", true, { panel = "sort" },
                                    Modifier.focusRequester(firstChip).testTag("chip:sort"), icon = Ic.Tune)
                            }
                            item { TvChip(statuses.first { it.first == q.status }.second, q.status.isNotEmpty(), { panel = "status" }) }
                            item { TvChip(kinds.firstOrNull { it.first == q.kind }?.second ?: q.kind, q.kind.isNotEmpty(), { panel = "kind" }) }
                            item {
                                TvChip(
                                    if (q.genres.isEmpty()) "Жанры" else q.genres.joinToString(", ").take(28),
                                    q.genres.isNotEmpty(), { panel = "genre" },
                                )
                            }
                            item {
                                val yl = years.firstOrNull { it.second == q.yearFrom && it.third == q.yearTo }?.first
                                    ?: if (q.yearFrom > 0) "${q.yearFrom}–${q.yearTo}" else "Любой год"
                                TvChip(yl, q.yearFrom > 0, { panel = "year" })
                            }
                            item {
                                TvChip(if (busy == "rnd") "Ищем…" else "Случайное аниме", false, {
                                    if (busy == null) {
                                        busy = "rnd"
                                        scope.launch {
                                            try {
                                                val a = cc.animeon.tv.data.Discover.random(q)
                                                if (a != null) app.open(Route.Details(a.key))
                                                else app.showToast("По этим фильтрам ничего не нашлось")
                                            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                                                app.showToast(cc.animeon.tv.data.NetErrors.friendly(e))
                                            } finally { busy = null }
                                        }
                                    }
                                }, Modifier.testTag("chip:random"), icon = Ic.Refresh)
                            }
                            item {
                                TvChip("Подбор для вас", false, {
                                    if (!cc.animeon.tv.data.Session.loggedIn) app.showToast("Войдите в аккаунт — подбор строится по вашим спискам и истории")
                                    else { app.forYou.reset(); app.open(Route.ForYou) }
                                }, Modifier.testTag("chip:foryou"), icon = Ic.Star)
                            }
                            if (q.status.isNotEmpty() || q.kind.isNotEmpty() || q.genres.isNotEmpty() || q.yearFrom > 0) item {
                                TvChip("Сбросить", false, { s.query = CatalogQuery(sort = q.sort) }, icon = Ic.Close)
                            }
                        }
                    }
                }
            },
            footer = {
                if (s.loading) fullSpan("loading") { Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Spinner() } }
                else if (s.items.isEmpty()) fullSpan("empty") {
                    Box(Modifier.fillMaxWidth().height(260.dp)) {
                        MessageBox(
                            if (s.error != null) "Ошибка загрузки" else "Ничего не найдено",
                            s.error ?: "Попробуйте изменить фильтры",
                            action = if (s.error != null) "Повторить" else null,
                            onAction = { scope.launch { s.reload() } },
                        )
                    }
                }
            },
        )

        when (panel) {
            "sort" -> SidePanel("Сортировка", { panel = null }) {
                items(sorts) { (k, l) ->
                    OptionItem(l, q.sort == k, { s.query = q.copy(sort = k); panel = null }, requestFocus = q.sort == k)
                }
            }
            "status" -> SidePanel("Статус", { panel = null }) {
                items(statuses) { (k, l) ->
                    OptionItem(l, q.status == k, { s.query = q.copy(status = k); panel = null }, requestFocus = q.status == k)
                }
            }
            "kind" -> SidePanel("Тип", { panel = null }) {
                items(kinds) { (k, l) ->
                    OptionItem(l, q.kind == k, { s.query = q.copy(kind = k); panel = null }, requestFocus = q.kind == k)
                }
            }
            "year" -> SidePanel("Год выхода", { panel = null }, selected = years.indexOfFirst { (_, a, b) -> q.yearFrom == a && q.yearTo == b }) {
                items(years) { (l, a, b) ->
                    val sel = q.yearFrom == a && q.yearTo == b
                    OptionItem(l, sel, { s.query = q.copy(yearFrom = a, yearTo = b); panel = null }, requestFocus = sel)
                }
            }
            "genre" -> SidePanel("Жанры", { panel = null }) {
                item {
                    OptionItem("Все жанры", q.genres.isEmpty(), { s.query = s.query.copy(genres = emptyList()) }, requestFocus = true)
                }
                items(genres) { g ->
                    val cur = s.query.genres
                    OptionItem(g, g in cur, {
                        s.query = s.query.copy(genres = if (g in cur) cur - g else cur + g)
                    })
                }
            }
        }
    }
}

fun titlesCountRu(n: Int): String {
    val m10 = n % 10
    val m100 = n % 100
    val w = when {
        m10 == 1 && m100 != 11 -> "тайтл"
        m10 in 2..4 && m100 !in 12..14 -> "тайтла"
        else -> "тайтлов"
    }
    return "$n $w"
}

// ---------------------------------------------------------------- picked for you (opened from the catalog)
class ForYouState {
    val items = mutableStateListOf<Anime>()
    var genres by mutableStateOf<List<String>>(emptyList())
    var fromLists by mutableStateOf(true)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var loadedFor = ""
    var grid = LazyGridState()
    var mem = FocusMemory()

    /** opened again from the catalog: rebuild (lists may have changed); coming back from a title keeps the grid */
    fun reset() {
        items.clear()
        error = null
        loadedFor = ""
        grid = LazyGridState()
        mem = FocusMemory()
    }

    suspend fun load(key: String) {
        if (loading) return
        loading = true
        error = null
        try {
            val p = cc.animeon.tv.data.Discover.forYou()
            items.clear()
            items.addAll(p.items)
            genres = p.genres
            fromLists = p.fromLists
            loadedFor = key
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            error = cc.animeon.tv.data.NetErrors.friendly(e)
            loadedFor = key
        } finally {
            loading = false
        }
    }
}

@Composable
fun ForYouScreen(app: AppState) {
    val s = app.forYou
    val scope = rememberCoroutineScope()
    val key = "${cc.animeon.tv.data.Session.version}"
    LaunchedEffect(key) {
        if (s.loadedFor != key) s.load(key)
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(s.items.isNotEmpty()) {
        delay(60)
        if (!s.mem.restore()) first.tryFocus()
    }
    PosterGrid(
        items = s.items,
        state = s.grid,
        mem = s.mem,
        onOpen = { app.open(Route.Details(it.key)) },
        header = {
            fullSpan("title") {
                Column(Modifier.padding(top = 28.dp, bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(if (s.fromLists) "Подбор для вас" else "Популярное, чего вы ещё не смотрели", style = T.h1)
                        if (s.items.isNotEmpty()) {
                            Spacer(Modifier.width(12.dp))
                            Text(titlesCountRu(s.items.size), style = T.body, color = C.Text3, modifier = Modifier.padding(bottom = 4.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            s.loading && s.items.isEmpty() -> "Смотрим ваши списки и историю…"
                            s.genres.isNotEmpty() -> "По вашим любимым жанрам: ${s.genres.joinToString(", ")}. Уже просмотренное и тайтлы из ваших списков скрыты."
                            else -> "Добавьте тайтлы в списки или посмотрите что-нибудь — подбор станет точнее."
                        },
                        style = T.body, color = C.Text2, maxLines = 2,
                    )
                    Spacer(Modifier.height(14.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 2.dp)) {
                        item {
                            TvChip("Случайное из подборки", false, {
                                if (s.items.isNotEmpty()) app.open(Route.Details(s.items.random().key))
                                else app.showToast(if (s.loading) "Подбор ещё загружается" else "В подборке пока пусто")
                            }, Modifier.focusRequester(first).onFocusChanged { if (it.isFocused) scope.launch { delay(180); s.grid.animateScrollToItem(0); delay(250); if (s.grid.firstVisibleItemIndex != 0 || s.grid.firstVisibleItemScrollOffset != 0) s.grid.animateScrollToItem(0) } }.testTag("foryou:random"), icon = Ic.Refresh)
                        }
                        item {
                            TvChip(if (s.loading) "Подбираем…" else "Обновить подбор", false, {
                                if (!s.loading) scope.launch { s.reset(); s.load(key) }
                            }, Modifier.onFocusChanged { if (it.isFocused) scope.launch { delay(180); s.grid.animateScrollToItem(0); delay(250); if (s.grid.firstVisibleItemIndex != 0 || s.grid.firstVisibleItemScrollOffset != 0) s.grid.animateScrollToItem(0) } }.testTag("foryou:reload"))
                        }
                    }
                }
            }
        },
        footer = {
            if (s.loading && s.items.isEmpty()) fullSpan("loading") { Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { Spinner() } }
            else if (s.items.isEmpty() && s.loadedFor.isNotEmpty()) fullSpan("empty") {
                Box(Modifier.fillMaxWidth().height(260.dp)) {
                    MessageBox(
                        if (s.error != null) "Не удалось составить подбор" else "Ничего не нашлось",
                        s.error ?: "Добавьте тайтлы в списки или посмотрите что-нибудь — подбор станет точнее.",
                        action = "Повторить",
                        onAction = { scope.launch { s.reset(); s.load(key) } },
                    )
                }
            }
        },
    )
}

// ---------------------------------------------------------------- search
class SearchState {
    var text by mutableStateOf("")
    var results by mutableStateOf<List<Anime>>(emptyList())
    var popular by mutableStateOf<List<Anime>>(emptyList())
    var loading by mutableStateOf(false)
    var searched by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    /** bumped by the remote's mic / search key: SearchScreen starts listening */
    var voiceRequest by mutableStateOf(0)
    var voiceHandled = 0
    val grid = LazyGridState()
    val mem = FocusMemory()
}

@Composable
fun SearchScreen(app: AppState) {
    val s = app.search
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (s.popular.isEmpty()) s.popular = cc.animeon.tv.data.attempt {
            Repo.catalog(CatalogQuery(sort = "votes", status = "ongoing"), 1, 24).items
        }.getOrDefault(emptyList())
    }
    LaunchedEffect(s.text) {
        val t = s.text.trim()
        if (t == s.searched) return@LaunchedEffect
        if (t.length < 2) {
            s.results = emptyList(); s.searched = t; return@LaunchedEffect
        }
        delay(450)
        s.loading = true
        try {
            s.results = Repo.catalog(CatalogQuery(sort = "", search = t), 1, 48).items
            s.searched = t
            s.error = null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            s.error = cc.animeon.tv.data.NetErrors.friendly(e)
        } finally {
            s.loading = false
        }
    }
    LaunchedEffect(Unit) {
        delay(60)
        if (!s.mem.restore()) field.tryFocus()
    }
    val voice = rememberVoiceSearch { t -> s.text = t }
    LaunchedEffect(s.voiceRequest) {
        if (s.voiceRequest != s.voiceHandled) {
            s.voiceHandled = s.voiceRequest
            delay(300)
            voice.start()
        }
    }
    val showing = if (s.text.trim().length >= 2) s.results else s.popular
    Box(Modifier.fillMaxSize()) {
    PosterGrid(
        items = showing,
        state = s.grid,
        mem = s.mem,
        onOpen = { app.open(Route.Details(it.key)) },
        header = {
            fullSpan("search") {
                Column(Modifier.padding(top = 28.dp, bottom = 4.dp)) {
                    Text("Поиск", style = T.h1)
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                    TvTextField(
                        value = s.text, onValueChange = { s.text = it },
                        placeholder = "Название аниме на русском, английском или японском",
                        icon = Ic.Search, imeAction = ImeAction.Search, tag = "search",
                        outerRequester = field,
                        modifier = Modifier.fillMaxWidth(0.75f),
                    )
                    Spacer(Modifier.width(12.dp))
                    TvButton("Голосом", { voice.start() }, Modifier.testTag("search:voice"), icon = Ic.Mic)
                    }
                    voice.error?.let {
                        Spacer(Modifier.height(10.dp))
                        Text(it, style = T.body, color = C.Accent2, maxLines = 3)
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                s.text.trim().length < 2 -> "Популярно сейчас"
                                s.loading -> "Ищем…"
                                s.error != null -> s.error ?: ""
                                s.results.isEmpty() -> "Ничего не найдено"
                                else -> "Результаты по запросу «${s.text.trim()}»"
                            }, style = T.h2,
                        )
                        if (s.loading) {
                            Spacer(Modifier.width(12.dp)); Spinner(size = 20.dp)
                        }
                    }
                }
            }
        },
    )
    VoiceOverlay(voice)
    }
}
