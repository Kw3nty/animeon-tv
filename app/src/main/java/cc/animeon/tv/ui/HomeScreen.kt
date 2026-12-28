package cc.animeon.tv.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import cc.animeon.tv.data.HistoryItem
import cc.animeon.tv.data.HomeData
import cc.animeon.tv.data.Mirrors
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.fmtTime
import cc.animeon.tv.data.fmtVotes
import cc.animeon.tv.data.kindLabel
import cc.animeon.tv.data.statusLabel
import cc.animeon.tv.player.PlayerActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HomeState {
    var data by mutableStateOf<HomeData?>(null)
    var error by mutableStateOf<String?>(null)
    var cont by mutableStateOf<List<HistoryItem>>(emptyList())
    var heroIndex by mutableIntStateOf(0)
    var heroFocused = false
    val mem = FocusMemory()
    val list = LazyListState()
    val rows = HashMap<String, LazyListState>()
    var loadedFor = -1
    var contFor = -1

    fun row(k: String) = rows.getOrPut(k) { LazyListState() }

    suspend fun load(force: Boolean = false) {
        error = null
        try {
            data = Repo.home(force)
        } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
            if (data == null) error = cc.animeon.tv.data.NetErrors.friendly(e)
        }
    }

    suspend fun loadContinue() {
        if (!Session.loggedIn) {
            cont = emptyList()
            return
        }
        try {
            val list = Repo.history(1).filter { !it.completed || it.episode < it.anime.episodesAired }.take(20)
            cont = list
            cc.animeon.tv.player.BgScope.launch { cc.animeon.tv.WatchNext.sync(list) }
        } catch (ce_: Exception) { cc.animeon.tv.data.rethrowCancel(ce_);
        }
    }
}

@Composable
fun HomeScreen(app: AppState) {
    val s = app.home
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Session.version) {
        if (s.data == null || s.loadedFor != Session.version) {
            s.loadedFor = Session.version
            s.load(force = s.data != null)
        }
    }
    LaunchedEffect(Session.version, app.resumeTick) { s.loadContinue() }

    val data = s.data
    when {
        data == null && s.error != null -> MessageBox(
            "Не удалось загрузить главную", s.error ?: "", action = "Повторить",
            icon = Ic.Refresh, onAction = {
                scope.launch {
                    s.error = null
                    val current = Prefs.origin
                    val found = if (Prefs.autoMirror) Mirrors.find(current, Prefs.discoveredOrigin) else null
                    if (found != null && found != current) app.selectMirror(found, automatic = true)
                    else s.load(true)
                }
            },
        )
        data == null -> LoadingBox()
        else -> {
            LaunchedEffect(data) {
                delay(60)
                s.mem.restore("hero:watch")
            }
            ProvideHomeScroll(s.list, 70.dp, atTop = { s.heroFocused }) { LazyColumn(
                state = s.list,
                modifier = Modifier.fillMaxSize().testTag("home"),
                contentPadding = PaddingValues(bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                if (data.hero.isNotEmpty()) item(key = "hero") { Hero(app, s) }
                else item(key = "top") { Spacer(Modifier.height(36.dp)) }
                if (s.cont.isNotEmpty()) item(key = "cont") {
                    CardRow("Продолжить просмотр", s.cont, startPadding = ContentStart, rowState = s.row("cont"), key = { "${it.anime.id}:${it.episode}" }) { _, h ->
                        val dur = Prefs.localDur(h.anime.id, h.episode)
                        WideCard(
                            image = h.shot.ifEmpty { h.anime.poster },
                            title = h.anime.title,
                            subtitle = "Серия ${h.episode}" + if (h.position > 0) " · ${fmtTime(h.position)}" else "",
                            progress = if (dur > 0) h.position.toFloat() / dur else null,
                            onClick = {
                                PlayerActivity.start(ctx, h.anime.id, h.anime.slug, h.episode, h.translation, h.position)
                            },
                            modifier = Modifier.memo(s.mem, "cont:${h.anime.id}").testTag("cont:${h.anime.key}"),
                        )
                    }
                }
                itemsIndexed(data.sections, key = { i, sec -> "sec:$i:" + sec.title }) { _, sec ->
                    CardRow(
                        sec.title, sec.items, startPadding = ContentStart, rowState = s.row(sec.title),
                        key = { it.id + it.slug },
                        trailing = sec.query?.let { q ->
                            @Composable { SeeAllTile(onClick = { app.open(Route.Catalog(sec.title, q)) }) }
                        },
                    ) { _, a ->
                        PosterCard(
                            a, onClick = { app.open(Route.Details(a.key)) },
                            modifier = Modifier.memo(s.mem, "${sec.title}:${a.key}"),
                        )
                    }
                }
            } }
        }
    }
}

@Composable
fun SeeAllTile(onClick: () -> Unit) {
    Column(Modifier.width(132.dp)) {
        FocusSurface(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
            shape = RoundedCornerShape(10.dp),
            scale = 1.08f,
            color = C.Surface,
            focusedColor = C.Surface2,
            glow = true,
        ) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(C.Accent.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                    Icon(Ic.Grid, null, Modifier.size(22.dp), tint = C.Accent2)
                }
                Spacer(Modifier.height(10.dp))
                Text("Смотреть все", style = T.bodyBold)
            }
        }
    }
}

@Composable
private fun Hero(app: AppState, s: HomeState) {
    val slides = s.data?.hero ?: return
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val idx = s.heroIndex.coerceIn(0, slides.size - 1)
    LaunchedEffect(tick, slides.size) {
        while (true) {
            delay(9000)
            s.heroIndex = (s.heroIndex + 1) % slides.size
        }
    }
    Box(Modifier.fillMaxWidth().height(400.dp).onFocusChanged { focused = it.hasFocus; s.heroFocused = it.hasFocus }) {
        AnimatedContent(
            targetState = idx,
            transitionSpec = { fadeIn(tween(700)) togetherWith fadeOut(tween(700)) },
            label = "hero",
            modifier = Modifier.fillMaxSize(),
        ) { i ->
            val sl = slides[i]
            Box(Modifier.fillMaxSize()) {
                Img(sl.image, Modifier.fillMaxSize(), placeholder = C.Bg)
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.horizontalGradient(0f to Color(0xF20B0A10), 0.45f to Color(0x990B0A10), 0.8f to Color(0x000B0A10))
                    )
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0f to Color(0x660B0A10), 0.25f to Color.Transparent, 0.7f to Color(0x330B0A10), 1f to C.Bg)
                    )
                )
            }
        }
        val sl = slides[idx]
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = ContentStart, bottom = 26.dp).width(500.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill("В тренде", bg = C.Accent.copy(alpha = 0.25f), fg = C.Accent2, icon = Ic.Star)
                Spacer(Modifier.width(10.dp))
                Text("${idx + 1} / ${slides.size}", style = T.small, color = C.Text3)
            }
            Spacer(Modifier.height(10.dp))
            Text(sl.title, style = T.hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val a = sl.anime
                if (a.rating > 0) {
                    RatingPill(a.rating)
                    if (a.votes > 0) Text("  ${fmtVotes(a.votes)}", style = T.small, color = C.Text3)
                    MetaDot()
                }
                val meta = listOfNotNull(
                    a.year.takeIf { it > 0 }?.toString(),
                    a.kind.takeIf { it.isNotEmpty() }?.let { kindLabel(it) },
                    a.status.takeIf { it.isNotEmpty() }?.let { statusLabel(it) },
                    a.genres.take(3).joinToString(", ").ifEmpty { null },
                ).joinToString("  ·  ")
                Text(meta, style = T.body, color = C.Text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (sl.description.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(sl.description, style = T.body, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton(
                    if (busy) "Загрузка…" else sl.button.ifEmpty { "Смотреть" },
                    onClick = {
                        if (busy) return@TvButton
                        busy = true
                        scope.launch {
                            try {
                                val d = Repo.details(sl.anime.key)
                                val start = pickStart(d)
                                if (start != null) PlayerActivity.start(ctx, d.anime.id, d.anime.slug, start.first, start.second, start.third)
                                else app.open(Route.Details(sl.anime.key))
                            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                                app.open(Route.Details(sl.anime.key))
                            } finally {
                                busy = false
                            }
                        }
                    },
                    icon = Ic.Play, primary = true,
                    modifier = Modifier.memo(s.mem, "hero:watch").testTag("hero:watch"),
                )
                TvButton("Подробнее", onClick = { app.open(Route.Details(sl.anime.key)) }, icon = Ic.Info,
                    modifier = Modifier.memo(s.mem, "hero:info"))
                Spacer(Modifier.width(8.dp))
                IconBtn(Ic.Prev, onClick = {
                    s.heroIndex = (idx - 1 + slides.size) % slides.size; tick++
                }, size = 40.dp, modifier = Modifier.memo(s.mem, "hero:prev"))
                IconBtn(Ic.Next, onClick = {
                    s.heroIndex = (idx + 1) % slides.size; tick++
                }, size = 40.dp, modifier = Modifier.memo(s.mem, "hero:next").testTag("hero:next"))
                Spacer(Modifier.width(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    slides.indices.forEach { i ->
                        Box(
                            Modifier.height(6.dp).width(if (i == idx) 22.dp else 6.dp).clip(RoundedCornerShape(3.dp))
                                .background(if (i == idx) C.Accent2 else Color(0x55FFFFFF))
                        )
                    }
                }
            }
        }
    }
}

/** Picks (episode, voice, startSec) for a quick "watch" action. */
suspend fun pickStart(d: cc.animeon.tv.data.Details): Triple<Int, String, Long>? {
    if (d.voices.isEmpty() || d.episodes.isEmpty()) return null
    val h = if (Session.loggedIn) cc.animeon.tv.data.attempt { Repo.historyFor(d.anime.id) }.getOrNull() else null
    val saved = Prefs.voiceFor(d.anime.id)
    // a guest watches through Kodik: only the voices (and episodes) it has
    val pool = cc.animeon.tv.data.PlayerSource.voices(d.voices)
    val voice = pool.firstOrNull { it.name == h?.translation } ?: pool.firstOrNull { it.name == saved }
        ?: cc.animeon.tv.data.FavVoices.best(pool)
        ?: pool.firstOrNull { it.name == Prefs.lastVoice && it.episodes.isNotEmpty() } ?: pool.first()
    val eps = cc.animeon.tv.data.PlayerSource.episodes(voice).ifEmpty { voice.episodes }
    if (h != null && h.episode in eps) {
        return Triple(h.episode, voice.name, h.position)
    }
    val localEp = Prefs.lastEp(d.anime.id)
    if (localEp > 0 && localEp in eps) return Triple(localEp, voice.name, Prefs.localPos(d.anime.id, localEp))
    val ep = eps.minOrNull() ?: return null
    return Triple(ep, voice.name, 0L)
}
