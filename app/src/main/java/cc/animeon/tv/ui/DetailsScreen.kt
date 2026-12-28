package cc.animeon.tv.ui

import androidx.compose.ui.focus.onFocusChanged

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import cc.animeon.tv.data.Comment
import cc.animeon.tv.data.Details
import cc.animeon.tv.data.HistoryItem
import cc.animeon.tv.data.ListEntry
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Repo
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.Voice
import cc.animeon.tv.data.fmtRating
import cc.animeon.tv.data.fmtTime
import cc.animeon.tv.data.fmtVotes
import cc.animeon.tv.data.kindLabel
import cc.animeon.tv.data.statusLabel
import cc.animeon.tv.data.watchStatusLabel
import cc.animeon.tv.data.watchStatuses
import cc.animeon.tv.player.PlayerActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

private val DetailsStart = 56.dp

/** Shikimori-style score names. */
private val scoreLabels = listOf(
    10 to "Шедевр", 9 to "Великолепно", 8 to "Очень хорошо", 7 to "Хорошо", 6 to "Неплохо",
    5 to "Нормально", 4 to "Не очень", 3 to "Плохо", 2 to "Ужасно", 1 to "Хуже некуда",
)

fun fmtDate(ms: Long, pattern: String = "d MMMM, HH:mm"): String =
    if (ms <= 0) "" else SimpleDateFormat(pattern, Locale("ru")).format(java.util.Date(ms))

@Composable
fun DetailsScreen(app: AppState, r: Route.Details) {
    val mem = app.detailsMem.getOrPut(r.key) { FocusMemory() }
    var d by remember { mutableStateOf(Repo.cachedDetails(r.key)) }
    var error by remember { mutableStateOf<String?>(null) }
    var hist by remember { mutableStateOf<HistoryItem?>(null) }
    var entry by remember { mutableStateOf<ListEntry?>(null) }
    var voiceName by remember { mutableStateOf<String?>(null) }
    var comments by remember { mutableStateOf<List<Comment>>(emptyList()) }
    var commentsTotal by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var myRating by remember { mutableStateOf<Pair<Double, Int>?>(null) } // AnimeOn average after our own vote
    var rating by remember { mutableStateOf(false) }
    var listBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current

    LaunchedEffect(r.key, reloadKey) {
        if (d == null) {
            error = null
            try {
                d = Repo.details(r.key)
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                error = cc.animeon.tv.data.NetErrors.friendly(e)
            }
        }
    }
    val id = d?.anime?.id
    LaunchedEffect(id, Session.version, app.resumeTick) {
        if (id == null || !Session.loggedIn) return@LaunchedEffect
        hist = cc.animeon.tv.data.attempt { Repo.historyFor(id) }.getOrNull()
        entry = cc.animeon.tv.data.attempt { Repo.entry(id) }.getOrNull()
    }
    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        cc.animeon.tv.data.attempt { Repo.comments(id) }.getOrNull()?.let { comments = it.first; commentsTotal = it.second }
    }

    val det = d
    if (det == null) {
        if (error != null) MessageBox("Не удалось открыть тайтл", error ?: "", action = "Повторить", icon = Ic.Refresh, onAction = { reloadKey++ })
        else LoadingBox()
        return
    }
    val a = det.anime
    // a guest watches through Kodik (the site's own player needs an account): the default voice is one Kodik has.
    // A voice picked in the panel is kept as it is - "Смотреть" then offers to log in.
    val pool = cc.animeon.tv.data.PlayerSource.voices(det.voices)
    val voice: Voice? = det.voices.firstOrNull { it.name == voiceName }
        ?: pool.firstOrNull { it.name == hist?.translation }
        ?: pool.firstOrNull { it.name == Prefs.voiceFor(a.id) }
        ?: cc.animeon.tv.data.FavVoices.best(pool)
        ?: pool.firstOrNull { it.name == Prefs.lastVoice }
        ?: pool.firstOrNull()
    val eps = voice?.let { cc.animeon.tv.data.PlayerSource.episodes(it).ifEmpty { it.episodes } }?.sorted() ?: emptyList()
    val h = hist
    val localEp = Prefs.lastEp(a.id)
    val resumeEp = when {
        h != null && h.episode in eps -> h.episode
        localEp > 0 && localEp in eps -> localEp
        else -> eps.firstOrNull()
    }
    val resumePos = when {
        resumeEp == null -> 0L
        h != null && h.episode == resumeEp -> h.position
        else -> Prefs.localPos(a.id, resumeEp)
    }
    val watchedUpTo = entry?.episode ?: 0

    fun play(ep: Int, start: Long) {
        val v = voice ?: return
        Prefs.setVoiceFor(a.id, v.name)
        Prefs.lastVoice = v.name
        if (!cc.animeon.tv.data.PlayerSource.playable(v, ep)) {
            // a guest and a voice that only the site's own player has: log in, then this episode starts
            app.showToast("Эта озвучка есть только в плеере AnimeOn — войдите или выберите другую")
            app.open(Route.Login(PlayReq(a.id, a.slug, ep, v.name, start)))
            return
        }
        PlayerActivity.start(ctx, a.id, a.slug, ep, v.name, start)
    }

    val myScore = entry?.score ?: 0
    fun rate(v: Int) {
        if (rating) return
        val listed = entry?.status.let { it != null && it.isNotEmpty() && it != "none" }
        rating = true
        scope.launch {
            try {
                Repo.rate(a, v)?.let { myRating = it }
                entry = cc.animeon.tv.data.attempt { Repo.entry(a.id) }.getOrNull()
                app.lists.dirty = true
                app.showToast(
                    when {
                        v == 0 -> "Оценка снята"
                        !listed -> "Оценка $v — тайтл в списке «Просмотрено»"
                        else -> "Оценка $v сохранена"
                    }
                )
            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                app.showToast(
                    if ((e as? cc.animeon.tv.data.ApiException)?.code == 429) "Слишком часто — попробуйте через пару секунд"
                    else "Не удалось сохранить оценку"
                )
            } finally {
                rating = false
            }
        }
    }

    LaunchedEffect(det) {
        delay(80)
        if (!mem.restore("d:play")) mem.restore("d:list")
    }
    var viewer by remember { mutableIntStateOf(-1) } // full-screen screenshot index, -1 = closed
    // a closed side panel returns focus to the button that opened it (Compose would pick the first button)
    var opener by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(panel) {
        if (panel != null) {
            if (opener == null) opener = mem.last
        } else opener?.let { k ->
            opener = null
            delay(60)
            mem.last = k // Compose already moved focus (and the memory) to the first button
            mem.restore("d:play")
        }
    }

    Box(Modifier.fillMaxSize().testTag("details")) {
        // backdrop
        val backdrop = det.screenshots.firstOrNull()
        Box(Modifier.fillMaxWidth().height(470.dp)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(0.72f).align(Alignment.TopEnd)) {
                Img(backdrop?.url, Modifier.fillMaxSize(), placeholder = C.Bg, fallback = backdrop?.backup ?: a.poster)
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(0f to C.Bg, 0.3f to C.Bg, 0.55f to Color(0xB30B0A10), 0.85f to Color(0x330B0A10))
                )
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0f to Color(0x550B0A10), 0.3f to Color.Transparent, 0.75f to Color(0x990B0A10), 1f to C.Bg)
                )
            )
        }

        val listState = rememberLazyListState()
        val headFocus = remember { booleanArrayOf(false) }
        ProvideHomeScroll(listState, 64.dp, atTop = { headFocus[0] }) { LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            item(key = "head") {
                Row(Modifier.onFocusChanged { headFocus[0] = it.hasFocus }.padding(start = DetailsStart, top = 40.dp, end = 48.dp)) {
                    Box(
                        Modifier.width(150.dp).height(225.dp).clip(RoundedCornerShape(12.dp)).background(C.Surface2)
                    ) { Img(a.poster, Modifier.fillMaxSize(), fallback = det.alternatePoster) }
                    Spacer(Modifier.width(28.dp))
                    Column(Modifier.width(560.dp)) {
                        Text(a.title, style = T.h1.copy(fontSize = T.hero.fontSize * 0.88f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val orig = listOf(a.titleOrig).plus(det.otherTitles.take(1)).filter { it.isNotBlank() && it != a.title }.joinToString(" / ")
                        if (orig.isNotEmpty()) Text(orig, style = T.body, color = C.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (a.rating > 0) ScoreChip("Shikimori", a.rating, a.votes)
                            val aoAvg = myRating?.first ?: det.animeonRating
                            if (aoAvg > 0) ScoreChip("AnimeOn", aoAvg, myRating?.second ?: det.animeonCount)
                            if (det.imdb > 0) ScoreChip("IMDb", det.imdb, 0)
                            if (det.kp > 0) ScoreChip("КиноПоиск", det.kp, 0)
                        }
                        Spacer(Modifier.height(10.dp))
                        val epsText = when {
                            a.episodesTotal > 0 && a.episodesAired in 1 until a.episodesTotal -> "${a.episodesAired} из ${a.episodesTotal} эп."
                            a.episodesTotal > 0 -> "${a.episodesTotal} эп."
                            a.episodesAired > 0 -> "${a.episodesAired} эп."
                            else -> null
                        }
                        val meta = listOfNotNull(
                            a.year.takeIf { it > 0 }?.toString(),
                            a.kind.takeIf { it.isNotEmpty() }?.let { kindLabel(it) },
                            a.status.takeIf { it.isNotEmpty() }?.let { statusLabel(it) },
                            epsText,
                            det.duration.takeIf { it > 0 }?.let { "$it мин." },
                            det.mpaa.takeIf { it.isNotEmpty() }?.uppercase(),
                            det.studios.firstOrNull(),
                        ).joinToString("  ·  ")
                        Text(meta, style = T.bodyBold.copy(color = C.Text2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (a.genres.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                a.genres.take(6).forEach { Pill(it, bg = Color(0x1FFFFFFF), fg = C.Text2) }
                            }
                        }
                        val next = Repo.parseIso(det.nextEpisodeAt)
                        if (next > System.currentTimeMillis()) {
                            Spacer(Modifier.height(10.dp))
                            Pill("Следующая серия: ${fmtDate(next)}", bg = C.Accent.copy(alpha = 0.22f), fg = C.Accent2, icon = Ic.Clock)
                        }
                        if (a.description.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text(a.description, style = T.body, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(20.dp))
                        // two rows so every button is always visible: play · voice, then list · rate · together.
                        // The rows may use the whole width up to the screen edge (the text column stays narrow).
                        val rowW = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - DetailsStart - 226.dp).coerceAtLeast(560.dp)
                        val rowMod = Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(rowW)
                        Row(rowMod, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (voice != null && resumeEp != null) {
                                val label = if ((h != null && h.episode == resumeEp) || (localEp == resumeEp && resumePos > 0))
                                    "Продолжить · серия $resumeEp" + if (resumePos > 30) " (${fmtTime(resumePos)})" else ""
                                else if (eps.size > 1) "Смотреть · серия $resumeEp" else "Смотреть"
                                TvButton(label, { play(resumeEp, resumePos) }, Modifier.memo(mem, "d:play").testTag("details:play"), icon = Ic.Play, primary = true)
                                if (det.voices.size > 1) TvButton(
                                    // long voice names shrink (ellipsis)
                                    voice.label, { panel = "voice" }, Modifier.weight(1f, fill = false).memo(mem, "d:voice").testTag("details:voice"), icon = Ic.Mic,
                                )
                            } else {
                                Pill("Серии пока недоступны", bg = Color(0x22FFFFFF), fg = C.Text2)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(rowMod, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val st = entry?.status
                            TvButton(
                                if (st != null && st.isNotEmpty() && st != "none") watchStatusLabel(st) else "В список",
                                {
                                    if (!Session.loggedIn) app.open(Route.Login()) else panel = "status"
                                },
                                Modifier.memo(mem, "d:list").testTag("details:list"),
                                icon = if (st != null && st.isNotEmpty() && st != "none") Ic.Check else Ic.Add,
                            )
                            TvButton(
                                if (myScore > 0) "Моя оценка $myScore" else "Оценить",
                                { if (!Session.loggedIn) app.open(Route.Login()) else panel = "rate" },
                                Modifier.memo(mem, "d:rate").testTag("details:rate"),
                                icon = Ic.Star,
                            )
                            if (voice != null && resumeEp != null) TvButton(
                                "Смотреть вместе", { if (!Session.loggedIn) app.open(Route.Login()) else panel = "together" },
                                Modifier.memo(mem, "d:together").testTag("details:together"), icon = Ic.Group,
                            )
                        }
                    }
                }
            }

            if (voice != null && eps.isNotEmpty()) item(key = "eps") {
                val startIdx = (resumeEp?.let { eps.indexOf(it) } ?: 0).coerceAtLeast(0)
                val rowState = rememberLazyListState(initialFirstVisibleItemIndex = startIdx)
                // the current episode can change after the first frame (site history arrives later): keep it in view
                LaunchedEffect(startIdx) {
                    if (rowState.firstVisibleItemIndex != startIdx) rowState.scrollToItem(startIdx)
                }
                CardRow(
                    "Серии", eps, startPadding = DetailsStart, rowState = rowState, key = { it }, entryIndex = startIdx,
                    extra = "${eps.size} · ${voice.label}",
                ) { _, ep ->
                    val frames = det.episodeShots[ep].orEmpty()
                    val still = det.screenshots.getOrNull(ep % maxOf(1, det.screenshots.size))
                    val shot = frames.getOrNull(1) ?: frames.firstOrNull() ?: still?.url ?: a.poster
                    val badge = when (ep) {
                        in det.fillers -> "Филлер"
                        in det.recaps -> "Рекап"
                        in det.mixed -> "Частично филлер"
                        else -> null
                    }
                    val isCur = h?.episode == ep
                    val pos = if (isCur) h!!.position else Prefs.localPos(a.id, ep)
                    val dur = Prefs.localDur(a.id, ep).takeIf { it > 0 } ?: (det.duration * 60L)
                    WideCard(
                        image = shot,
                        fallback = frames.firstOrNull { it != shot } ?: still?.url?.takeUnless { it == shot } ?: a.poster,
                        title = "Серия $ep",
                        subtitle = if (pos > 30) "Остановлено на ${fmtTime(pos)}" else voice.label,
                        onClick = { play(ep, if (pos > 30 && (dur <= 0 || pos < dur - 60)) pos else 0L) },
                        width = 208.dp,
                        progress = if (pos > 30 && dur > 0) pos.toFloat() / dur else null,
                        badge = badge,
                        watched = ep <= watchedUpTo && !isCur,
                        current = isCur,
                        modifier = Modifier.memo(mem, "ep:$ep").testTag("ep:$ep"),
                    )
                }
            }

            if (det.franchise.isNotEmpty()) item(key = "fr") {
                val curIdx = det.franchise.indexOfFirst { it.current }
                val frRow = rememberLazyListState(initialFirstVisibleItemIndex = (curIdx - 2).coerceAtLeast(0))
                CardRow(
                    "Хронология франшизы", det.franchise, startPadding = DetailsStart, extra = titlesCountRu(det.franchise.size),
                    rowState = frRow, key = { it.anime.key }, entryIndex = curIdx.coerceAtLeast(0),
                ) { i, n ->
                    Column(Modifier.width(132.dp)) {
                        FranchiseStep(i, det.franchise.size, curIdx, n, 132.dp, 16.dp)
                        PosterCard(
                            n.anime,
                            onClick = { if (!n.current) app.open(Route.Details(n.anime.key)) },
                            subtitle = listOfNotNull(n.anime.year.takeIf { it > 0 }?.toString(), n.kindLabel.ifEmpty { null }).joinToString(" · "),
                            badge = if (n.current) "Сейчас" else null,
                            modifier = Modifier.memo(mem, "fr:${n.anime.key}").testTag("fr:$i"),
                        )
                    }
                }
            }

            if (det.screenshots.isNotEmpty() || det.trailerId.isNotEmpty()) item(key = "shots") {
                val shots = det.screenshots
                val hasTrailer = det.trailerId.isNotEmpty()
                val tiles = if (hasTrailer) listOf(null) + shots else shots
                val heading = when {
                    !hasTrailer -> "Кадры"
                    shots.isEmpty() -> "Трейлер"
                    else -> "Трейлер и кадры"
                }
                CardRow(heading, tiles, startPadding = DetailsStart) { i, still ->
                    if (still == null) {
                        TrailerCard(det.trailerId, backdrop, a.poster, Modifier.memo(mem, "trailer").testTag("shots:trailer"),
                            onLongClick = { panel = "trailer" }) {
                            if (!openTrailer(ctx, det.trailerId)) panel = "trailer"
                        }
                    } else {
                        val si = if (hasTrailer) i - 1 else i
                        FocusSurface(
                            onClick = { viewer = si }, modifier = Modifier.width(236.dp).height(133.dp).memo(mem, "shot:$si").testTag("shot:$si"),
                            shape = RoundedCornerShape(10.dp), scale = 1.05f, color = C.Surface2, focusedColor = C.Surface2,
                        ) { Img(still.url, Modifier.fillMaxSize(), fallback = still.backup ?: a.poster) }
                    }
                }
            }

            if (comments.isNotEmpty()) item(key = "comments") {
                CardRow("Комментарии", comments, startPadding = DetailsStart, extra = if (commentsTotal > 0) "$commentsTotal" else null, key = { it.id }) { _, c ->
                    CommentCard(c, Modifier.memo(mem, "c:${c.id}"))
                }
            }
        } }

        when (panel) {
            "together" -> TogetherPanel(app, a, det, resumeEp ?: 1, voice?.name ?: "", onClose = { panel = null })
            "voice" -> {
                // favourites first; the order is fixed while the panel is open so toggling a star doesn't move rows
                // (for a guest the voices that need an account go last)
                val guest = !Session.loggedIn
                val ordered = remember(det.voices, guest) {
                    cc.animeon.tv.data.FavVoices.ordered(det.voices).sortedBy { if (cc.animeon.tv.data.PlayerSource.episodes(it).isEmpty()) 1 else 0 }
                }
                SidePanel("Озвучка", { panel = null }, selected = ordered.indexOfFirst { it.name == voice?.name } + 1) {
                    item { FavVoicesHint() }
                    items(ordered) { v ->
                        val src = listOfNotNull(
                            if (v.vodEpisodes.isNotEmpty()) "AnimeOn" else null,
                            if (v.classicLinks.isNotEmpty()) "Kodik" else null,
                        ).joinToString(" + ")
                        val sub = when {
                            !guest -> "${v.episodes.size} сер. · $src"
                            v.classicLinks.isEmpty() -> "${v.episodes.size} сер. · AnimeOn · нужен вход"
                            else -> "${v.classicLinks.size} сер. · Kodik"
                        }
                        VoiceOptionRow(
                            v, v.name == voice?.name, sub,
                            { voiceName = v.name; Prefs.setVoiceFor(a.id, v.name); panel = null },
                            { app.showToast(it) }, requestFocus = v.name == voice?.name,
                        )
                    }
                }
            }
            "rate" -> SidePanel("Ваша оценка", { panel = null }, selected = if (myScore > 0) 10 - myScore else 2) {
                items(scoreLabels) { (v, l) ->
                    OptionItem(
                        "$v", myScore == v, { panel = null; rate(v) }, Modifier.testTag("rate:$v"), sub = l,
                        requestFocus = myScore == v || (myScore == 0 && v == 8),
                    )
                }
                if (myScore > 0) item(key = "clear") {
                    OptionItem("Снять оценку", false, { panel = null; rate(0) }, Modifier.testTag("rate:0"))
                }
            }
            "status" -> SidePanel(if (entry?.status.isNullOrEmpty() || entry?.status == "none") "Добавить в список" else "Изменить список", { panel = null }) {
                items(watchStatuses) { (k, l) ->
                    OptionItem(l, entry?.status == k, {
                        panel = null
                        if (!listBusy) scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            listBusy = true
                            try {
                                Repo.setStatus(a, k)
                                entry = cc.animeon.tv.data.attempt { Repo.entry(a.id) }.getOrNull()
                                app.showToast("Добавлено: $l")
                                app.lists.dirty = true
                            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                                app.showToast("Не удалось: ${cc.animeon.tv.data.NetErrors.friendly(e)}")
                            } finally { listBusy = false }
                        }
                    }, Modifier.testTag("status:$k"), requestFocus = entry?.status == k || (entry == null && k == "watching"))
                }
                if (!entry?.status.isNullOrEmpty() && entry?.status != "none") item(key = "remove") {
                    OptionItem("Убрать из списков", false, {
                        panel = null
                        if (!listBusy) scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            listBusy = true
                            try {
                                Repo.removeFromList(a)
                                entry = null
                                app.showToast("Убрано из списков")
                                app.lists.dirty = true
                            } catch (e: Exception) { cc.animeon.tv.data.rethrowCancel(e);
                                app.showToast("Не удалось: " + cc.animeon.tv.data.NetErrors.friendly(e))
                            } finally { listBusy = false }
                        }
                    }, Modifier.testTag("status:remove"), sub = "Тайтл пропадёт из всех ваших списков")
                }
            }
        }
        if (panel == "trailer") TrailerQr(det.trailerId) { panel = null }
        if (viewer >= 0 && det.screenshots.isNotEmpty()) ShotViewer(det.screenshots, viewer, a.poster) {
            val k = viewer
            viewer = -1
            scope.launch { delay(80); mem.last = "shot:$k"; mem.restore("d:play") }
        }
    }
}

@Composable
private fun ScoreChip(label: String, v: Double, votes: Int) {
    val col = when {
        v >= 7.5 -> C.Green
        v >= 6 -> C.Yellow
        else -> C.Orange
    }
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0x1AFFFFFF)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(fmtRating(v), style = T.bodyBold.copy(color = col))
        Spacer(Modifier.width(6.dp))
        Text(label + if (votes > 0) " · ${fmtVotes(votes)}" else "", style = T.small, color = C.Text2)
    }
}

@Composable
fun CommentCard(c: Comment, modifier: Modifier = Modifier) {
    FocusSurface(
        onClick = {}, modifier = modifier.width(330.dp).height(150.dp),
        shape = RoundedCornerShape(12.dp), scale = 1.03f, color = C.Surface, focusedColor = C.Surface2,
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Img(c.avatar, Modifier.size(28.dp).clip(CircleShape))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(c.author, style = T.bodyBold, maxLines = 1)
                    Text(fmtDate(Repo.parseIso(c.date), "d MMM yyyy"), style = T.small, color = C.Text3)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(c.body, style = T.body.copy(color = C.Text), maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}
