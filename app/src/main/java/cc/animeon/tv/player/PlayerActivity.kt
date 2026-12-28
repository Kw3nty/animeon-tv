package cc.animeon.tv.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import cc.animeon.tv.data.Net
import cc.animeon.tv.data.PlayerSource
import cc.animeon.tv.data.Prefs
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.fmtTime
import cc.animeon.tv.ui.AnimeOnTheme
import cc.animeon.tv.ui.C
import cc.animeon.tv.ui.IconBtn
import cc.animeon.tv.ui.Ic
import cc.animeon.tv.ui.OptionItem
import cc.animeon.tv.ui.SidePanel
import cc.animeon.tv.ui.Spinner
import cc.animeon.tv.ui.T
import cc.animeon.tv.ui.TvButton
import cc.animeon.tv.ui.tryFocus
import kotlinx.coroutines.delay

internal fun createPlayer(context: Context, networkOnly: Boolean = false): ExoPlayer {
    val http = DefaultHttpDataSource.Factory()
        .setUserAgent(Net.UA)
        .setAllowCrossProtocolRedirects(!networkOnly)
        .setConnectTimeoutMs(6_000)
        .setReadTimeoutMs(10_000)
    val load = DefaultLoadControl.Builder().setBufferDurationsMs(20_000, 60_000, 1_500, 3_000).build()
    val data = if (networkOnly) http else DefaultDataSource.Factory(context, http)
    return ExoPlayer.Builder(context, playbackRenderers(context))
        .setTrackSelector(SubtitleSelector(context))
        .setMediaSourceFactory(DefaultMediaSourceFactory(data).setLoadErrorHandlingPolicy(QuickRetryPolicy()))
        .setLoadControl(load)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .build()
}

class PlayerActivity : ComponentActivity() {
    companion object {
        fun start(ctx: Context, animeId: String, slug: String, episode: Int, voice: String, startSec: Long) {
            ctx.startActivity(
                Intent(ctx, PlayerActivity::class.java)
                    .putExtra("id", animeId).putExtra("slug", slug).putExtra("ep", episode)
                    .putExtra("voice", voice).putExtra("start", startSec)
            )
        }
    }

    private lateinit var player: ExoPlayer
    private var controller: PlayerController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player = createPlayer(this)
        val id = intent.getStringExtra("id") ?: ""
        val slug = intent.getStringExtra("slug") ?: ""
        val ep = intent.getIntExtra("ep", 1)
        val voice = intent.getStringExtra("voice") ?: ""
        val start = intent.getLongExtra("start", 0L)
        setContent {
            AnimeOnTheme {
                val scope = rememberCoroutineScope()
                val ctl = remember { PlayerController(player, scope, id, slug).also { controller = it } }
                LaunchedEffect(Unit) {
                    if (!ctl.autoStarted) {
                        ctl.autoStarted = true
                        ctl.load(ep, voice, start)
                    }
                }
                DisposableEffect(Unit) { onDispose { ctl.release() } }
                PlayerScreen(ctl, player, onExit = { finish() }, onLogin = {
                    // MainActivity opens the login screen and starts this episode again after a successful login
                    startActivity(
                        Intent(this@PlayerActivity, cc.animeon.tv.ui.MainActivity::class.java)
                            .setAction(cc.animeon.tv.ui.MainActivity.ACTION_LOGIN_PLAY)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra("id", id).putExtra("slug", slug)
                            .putExtra("ep", ctl.episode.takeIf { it > 0 } ?: ep)
                            .putExtra("voice", ctl.voice?.name ?: voice)
                            .putExtra("start", if (ctl.episode == ep || ctl.episode == 0) maxOf(start, ctl.position / 1000) else ctl.position / 1000)
                    )
                    finish()
                })
            }
        }
    }

    override fun onStop() {
        super.onStop()
        controller?.leaving()
        player.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player.release()
    }
}

/** Kodik CDN TLS handshakes fail intermittently: retry network errors more times with short delays (default is 3 tries, 1-5 s backoff). */
private class QuickRetryPolicy : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(6) {
    override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val d = super.getRetryDelayMsFor(info)
        return if (d == androidx.media3.common.C.TIME_UNSET) d else minOf(300L * info.errorCount, 1500L)
    }
}

private const val E2E = "AnimeOnE2E"

/** testTag + a machine-readable focus log line, so the autonomous e2e test can drive the player blind (no UI dumps). */
private fun Modifier.e2e(name: String): Modifier =
    this.testTag(name).onFocusChanged { if (it.isFocused || it.hasFocus) Log.i(E2E, "focus $name") }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun PlayerScreen(c: PlayerController, player: ExoPlayer, onExit: () -> Unit, onLogin: () -> Unit = {}) {
    var controls by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf<String?>(null) }
    var interaction by remember { mutableIntStateOf(0) }
    var seekFlash by remember { mutableLongStateOf(0L) }
    val rootFr = remember { FocusRequester() }
    val playFr = remember { FocusRequester() }
    val skipFr = remember { FocusRequester() }
    val panelFrs = remember { listOf("eps", "voice", "source", "subs", "quality", "speed").associateWith { FocusRequester() } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun toast(s: String) = android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_LONG).show()
    var lastPanel by remember { mutableStateOf<String?>(null) }
    var countdown by remember { mutableIntStateOf(-1) }

    fun show() {
        controls = true
        interaction++
    }

    fun hide() {
        controls = false
        rootFr.tryFocus()
    }

    BackHandler {
        when {
            c.presenceAsk -> {
                c.presenceStop()
                show()
            }
            panel != null -> panel = null
            countdown >= 0 -> countdown = -1
            controls && c.isPlaying -> hide()
            else -> {
                c.leaving()
                onExit()
            }
        }
    }
    // auto-hide controls
    LaunchedEffect(controls, interaction, c.isPlaying, panel) {
        if (controls && c.isPlaying && panel == null) {
            delay(5000)
            hide()
        }
    }
    LaunchedEffect(panel) {
        Log.i(E2E, "panel ${panel ?: "none"}")
        val p = panel
        if (p != null) {
            lastPanel = p
            return@LaunchedEffect
        }
        val lp = lastPanel ?: return@LaunchedEffect
        lastPanel = null
        // after a choice (or BACK) the controls stay up with focus on the button that opened the panel
        controls = true
        interaction++
        delay(80)
        if (panelFrs[lp]?.tryFocus() != true) playFr.tryFocus()
    }
    LaunchedEffect(controls) {
        Log.i(E2E, "controls $controls")
        if (controls) {
            delay(30)
            playFr.tryFocus()
        } else rootFr.tryFocus()
    }
    // end of episode -> next episode countdown
    LaunchedEffect(c.ended) {
        if (c.ended && c.nextEpisode != null && Prefs.autoNext) {
            countdown = 8
            while (countdown > 0) {
                delay(1000)
                if (countdown < 0) return@LaunchedEffect
                countdown--
            }
            if (countdown == 0) {
                countdown = -1
                c.autoNext()
            }
        } else if (c.ended) {
            show()
        }
    }

    val skip = c.activeSkip()

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .semantics { testTagsAsResourceId = true }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // remote activity for the site's presence check ("ia" of the watch events, idle / auto-next limits)
                if (e.nativeKeyEvent.repeatCount == 0) c.interaction()
                if (c.presenceAsk) {
                    // "Вы ещё смотрите?": play answers "continue", other media keys wait, the rest drives the dialog
                    return@onPreviewKeyEvent when (e.key) {
                        Key.MediaPlayPause, Key.MediaPlay -> { c.presenceContinue(); show(); true }
                        Key.MediaPause, Key.MediaFastForward, Key.MediaRewind, Key.MediaNext, Key.MediaPrevious -> true
                        else -> false
                    }
                }
                when (e.key) {
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        c.togglePlay(); show(); return@onPreviewKeyEvent true
                    }
                    Key.MediaFastForward -> { c.seekBy(30_000); seekFlash = System.currentTimeMillis(); return@onPreviewKeyEvent true }
                    Key.MediaRewind -> { c.seekBy(-30_000); seekFlash = System.currentTimeMillis(); return@onPreviewKeyEvent true }
                    Key.MediaNext -> { c.playNext(); return@onPreviewKeyEvent true }
                    Key.MediaPrevious -> { c.playPrev(); return@onPreviewKeyEvent true }
                }
                if (panel != null || countdown >= 0) return@onPreviewKeyEvent false
                if (controls) {
                    interaction++
                    return@onPreviewKeyEvent false
                }
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        val s = c.activeSkip()
                        if (s != null) c.skip(s) else {
                            c.togglePlay(); show()
                        }
                        true
                    }
                    Key.DirectionLeft -> { c.seekBy(-10_000); seekFlash = System.currentTimeMillis(); true }
                    Key.DirectionRight -> { c.seekBy(10_000); seekFlash = System.currentTimeMillis(); true }
                    Key.DirectionUp, Key.DirectionDown, Key.Menu -> { show(); true }
                    else -> false
                }
            }
            .focusRequester(rootFr)
            .focusable()
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    this.player = player
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    keepScreenOn = true
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    subtitleView?.setStyle(
                        CaptionStyleCompat(
                            android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null,
                        )
                    )
                    subtitleView?.setFractionalTextSize(0.058f)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (c.loading || c.buffering) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spinner(size = 56.dp)
                    if (c.stallTicks >= 16 && c.error == null) {
                        LaunchedEffect(Unit) { Log.i(E2E, "stall hint") }
                        Spacer(Modifier.height(18.dp))
                        Text("Источник отвечает медленно…", style = T.bodyBold, modifier = Modifier.testTag("player:stall"))
                        Text("Можно выбрать другую озвучку: ↑ → «Озвучка»", style = T.body.copy(color = C.Text2))
                    }
                }
            }
        }

        // controls overlay
        val flash = System.currentTimeMillis() - seekFlash < 2000
        LaunchedEffect(seekFlash) { if (seekFlash > 0) delay(2100); seekFlash = seekFlash }
        AnimatedVisibility(controls || c.error != null, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxWidth().height(160.dp).background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                )
                Box(
                    Modifier.fillMaxWidth().height(260.dp).align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                )
                Column(Modifier.padding(start = 48.dp, top = 30.dp, end = 48.dp)) {
                    Text(c.title, style = T.h1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = listOfNotNull(
                        if (c.episode > 0) "Серия ${c.episode}" else null,
                        c.voice?.label,
                        c.stream?.source?.let { if (c.isBlack) "AnimeOn Black" else if (it == "vod") "AnimeOn" else "Kodik" },
                    ).joinToString("  ·  ")
                    Text(sub, style = T.body.copy(color = C.Text2))
                }
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 30.dp)) {
                    SeekBar(c, onSeek = { c.seekBy(it); interaction++ })
                    Spacer(Modifier.height(14.dp))
                    // eleven buttons in one row: the gaps and the round buttons are sized so that the longest labels
                    // ("AnimeOn", "1.25x") still fit a 960 dp screen together with "previous episode"
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconBtn(if (c.isPlaying) Ic.Pause else Ic.Play, { c.togglePlay(); interaction++ },
                            Modifier.focusRequester(playFr).e2e("player:play"), size = 52.dp)
                        IconBtn(Ic.Rewind, { c.seekBy(-10_000); interaction++ }, Modifier.e2e("player:rew"), size = 40.dp)
                        IconBtn(Ic.Forward, { c.seekBy(10_000); interaction++ }, Modifier.e2e("player:fwd"), size = 40.dp)
                        if (c.prevEpisode != null) IconBtn(Ic.Prev, { c.playPrev() }, Modifier.e2e("player:prev"), size = 40.dp)
                        if (c.nextEpisode != null) IconBtn(Ic.Next, { c.playNext() }, Modifier.e2e("player:next"), size = 40.dp)
                        Spacer(Modifier.weight(1f))
                        TvButton("Серии", { panel = "eps" }, icon = Ic.Playlist, compact = true, modifier = Modifier.focusRequester(panelFrs.getValue("eps")).e2e("player:eps"))
                        TvButton("Озвучка", { panel = "voice" }, icon = Ic.Mic, compact = true, modifier = Modifier.focusRequester(panelFrs.getValue("voice")).e2e("player:voice"))
                        // the player in use: AnimeOn (the site's own) or Kodik (works without an account)
                        if (!c.isBlack) TvButton(PlayerSource.title(c.stream?.source).ifEmpty { "Плеер" }, { panel = "source" }, icon = Ic.Screen, compact = true, modifier = Modifier.focusRequester(panelFrs.getValue("source")).e2e("player:source"))
                        TvButton("Субтитры", { panel = "subs" }, icon = Ic.Subtitles, compact = true, modifier = Modifier.focusRequester(panelFrs.getValue("subs")).e2e("player:subs"))
                        TvButton("Качество", { panel = "quality" }, icon = Ic.Hd, compact = true, modifier = Modifier.focusRequester(panelFrs.getValue("quality")).e2e("player:quality"))
                        TvButton(if (c.speed == 1f) "1x" else "${c.speed}x", { panel = "speed" }, compact = true, modifier = Modifier.focusRequester(panelFrs.getValue("speed")).e2e("player:speed"))
                    }
                }
            }
        }
        // seek feedback while controls are hidden
        if (!controls && flash) {
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 30.dp)) {
                SeekBar(c, onSeek = {}, focusable = false)
            }
        }

        // skip OP/ED
        if (skip != null && panel == null && countdown < 0) {
            val label = when (skip.type) {
                "op" -> "Пропустить опенинг"
                "ed" -> if (c.nextEpisode != null && c.duration > 0 && skip.end * 1000 >= c.duration - 15_000) "Следующая серия" else "Пропустить эндинг"
                else -> "Пропустить"
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = if (controls) 150.dp else 48.dp)) {
                TvButton(
                    if (controls) label else "$label  ·  OK", { c.skip(skip) }, Modifier.focusRequester(skipFr).e2e("player:skip"),
                    icon = Ic.Skip, primary = true,
                )
            }
        }

        // error
        val err = c.error
        if (err != null) {
            Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(520.dp)) {
                    Icon(Ic.Info, null, Modifier.size(42.dp), tint = C.Red)
                    Spacer(Modifier.height(12.dp))
                    Text("Не удалось воспроизвести", style = T.h2)
                    Spacer(Modifier.height(6.dp))
                    Text(err, style = T.body, maxLines = 3, modifier = Modifier.testTag("player:error"))
                    Spacer(Modifier.height(18.dp))
                    val fr = remember { FocusRequester() }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (c.needLogin) TvButton("Войти", onLogin, Modifier.focusRequester(fr).e2e("player:login"), icon = Ic.Login, primary = true)
                        else TvButton("Повторить", { c.load(c.episode, c.voice?.name ?: "", c.position / 1000, fresh = true) }, Modifier.focusRequester(fr), icon = Ic.Refresh, primary = true)
                        TvButton("Другая озвучка", { panel = "voice" }, icon = Ic.Mic)
                        TvButton("Выйти", onExit, icon = Ic.Close)
                    }
                    LaunchedEffect(err) { delay(50); fr.tryFocus() }
                }
            }
        }

        // next episode countdown
        if (countdown >= 0) {
            Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Следующая серия через $countdown", style = T.h1)
                    Spacer(Modifier.height(18.dp))
                    val fr = remember { FocusRequester() }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("Смотреть сейчас", { countdown = -1; c.playNext() }, Modifier.focusRequester(fr), icon = Ic.Play, primary = true)
                        TvButton("Отмена", { countdown = -1; show() }, icon = Ic.Close)
                    }
                    LaunchedEffect(Unit) { delay(50); fr.tryFocus() }
                }
            }
        }

        // "Вы ещё смотрите?" - asked by the site or after hours without a key press; watch time is not credited meanwhile
        if (c.presenceAsk) {
            Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(620.dp)) {
                    Text("Вы ещё смотрите?", style = T.h1)
                    Spacer(Modifier.height(6.dp))
                    Text("Поставили на паузу, чтобы вы ничего не пропустили.", style = T.body.copy(color = C.Text2))
                    Spacer(Modifier.height(18.dp))
                    val fr = remember { FocusRequester() }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton(
                            "Продолжить просмотр", { c.presenceContinue(); show() }, Modifier.focusRequester(fr).e2e("player:presence"),
                            icon = Ic.Play, primary = true,
                        )
                        TvButton("Хватит на сегодня", { c.presenceStop(); c.leaving(); onExit() }, icon = Ic.Close)
                    }
                    LaunchedEffect(Unit) { delay(50); fr.tryFocus() }
                }
            }
        }

        // panels
        val tv = c.tracksVersion
        when (panel) {
            "eps" -> SidePanel("Серии", { panel = null }, selected = c.episodes.indexOf(c.episode)) {
                items(c.episodes) { ep ->
                    OptionItem("Серия $ep", ep == c.episode, { panel = null; if (ep != c.episode) c.load(ep, c.voice?.name ?: "", 0) }, requestFocus = ep == c.episode, modifier = Modifier.e2e("opt:$ep"))
                }
            }
            "voice" -> {
                // favourites first, voices without this episode last; fixed while the panel is open
                // (a guest: voices of the site's own player, which needs an account, go after the ones Kodik has)
                val vs = androidx.compose.runtime.remember(c.details) {
                    cc.animeon.tv.data.FavVoices.ordered(c.details?.voices ?: emptyList()).sortedBy {
                        when {
                            PlayerSource.playable(it, c.episode) -> 0
                            c.episode in it.episodes -> 1
                            else -> 2
                        }
                    }
                }
                SidePanel("Озвучка", { panel = null }, selected = vs.indexOfFirst { it.name == c.voice?.name } + (if (c.isBlack) 0 else 1)) {
                    if (!c.isBlack) item { cc.animeon.tv.ui.FavVoicesHint() }
                    items(vs) { v ->
                        if (c.isBlack) {
                            OptionItem(v.label, v == c.voice, { panel = null; c.switchVoice(v) },
                                sub = "${v.episodes.size} сер.", requestFocus = v == c.voice)
                            return@items
                        }
                        val sub = when {
                            c.episode !in v.episodes -> "нет этой серии · ${v.episodes.size} сер."
                            // the player this voice opens in; none = only the site's own player has it and the user is a guest
                            else -> PlayerSource.first(v, c.episode)?.let { PlayerSource.title(it) } ?: "AnimeOn · нужен вход"
                        }
                        cc.animeon.tv.ui.VoiceOptionRow(
                            v, v.name == c.voice?.name, sub,
                            { panel = null; if (v.name != c.voice?.name) c.switchVoice(v)?.let { toast(it) } },
                            { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show() },
                            requestFocus = v.name == c.voice?.name,
                            modifier = Modifier.e2e("opt:" + v.name.replace(' ', '_')),
                        )
                    }
                }
            }
            "source" -> {
                val v = c.voice
                val cur = c.stream?.source
                val hasVod = v != null && c.episode in v.vodEpisodes
                val hasKodik = v != null && c.episode in v.classicLinks
                val guest = !Session.loggedIn
                SidePanel("Плеер", { panel = null }) {
                    item {
                        OptionItem(
                            "AnimeOn", cur == PlayerSource.VOD,
                            {
                                panel = null
                                when {
                                    !hasVod -> toast("В плеере AnimeOn нет этой серии в этой озвучке")
                                    guest -> { Prefs.player = PlayerSource.ANIMEON; onLogin() }
                                    else -> c.switchSource(PlayerSource.ANIMEON)
                                }
                            },
                            sub = when {
                                !hasVod -> "нет этой серии в этой озвучке"
                                guest -> "плеер сайта · нужен вход в аккаунт"
                                else -> "плеер сайта · до 1080p, дорожки озвучек"
                            },
                            requestFocus = cur == PlayerSource.VOD, modifier = Modifier.e2e("opt:animeon"),
                        )
                    }
                    item {
                        OptionItem(
                            "Kodik", cur == PlayerSource.CLASSIC,
                            {
                                panel = null
                                if (hasKodik) c.switchSource(PlayerSource.KODIK) else toast("В плеере Kodik нет этой серии в этой озвучке")
                            },
                            sub = if (hasKodik) "работает без входа в аккаунт" else "нет этой серии в этой озвучке",
                            requestFocus = cur != PlayerSource.VOD, modifier = Modifier.e2e("opt:kodik"),
                        )
                    }
                }
            }
            "subs" -> SidePanel("Субтитры", { panel = null }) {
                val opts = if (tv >= 0) c.textOptions() else emptyList()
                val on = c.textEnabled && opts.any { it.selected }
                item { OptionItem("Выключены", !on, { c.disableText(); panel = null }, requestFocus = !on) }
                items(opts) { t ->
                    OptionItem(t.label, on && t.selected, { c.selectTrack(t); panel = null }, requestFocus = on && t.selected)
                }
                if (Prefs.subtitles == Prefs.RU_FORCED && opts.none { it.group.getTrackFormat(it.index).isRussianSigns() }) {
                    item { Text("В этом потоке нет отдельной русской дорожки для надписей.", style = T.body, modifier = Modifier.padding(12.dp)) }
                } else if (opts.isEmpty()) item { Text("Для этой серии нет субтитров", style = T.body, modifier = Modifier.padding(12.dp)) }
            }
            "quality" -> SidePanel("Качество", { panel = null }) {
                val s = c.stream
                if (s != null && s.qualities.isNotEmpty()) {
                    items(s.qualities.keys.sortedDescending()) { h ->
                        OptionItem("${h}p", h == c.classicQuality, { panel = null; c.changeClassicQuality(h) }, requestFocus = h == c.classicQuality)
                    }
                } else {
                    val opts = if (tv >= 0) c.videoOptions() else emptyList()
                    val overridden = player.trackSelectionParameters.overrides.keys.any { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
                    item { OptionItem("Авто", !overridden, { c.autoVideo(); panel = null }, sub = opts.firstOrNull { it.selected }?.label?.let { "сейчас $it" }, requestFocus = !overridden) }
                    items(opts.distinctBy { it.height }) { t ->
                        OptionItem(t.label, overridden && t.selected, { c.selectTrack(t); panel = null }, requestFocus = overridden && t.selected)
                    }
                }
            }
            "speed" -> SidePanel("Скорость", { panel = null }) {
                items(listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) { sp ->
                    OptionItem(if (sp == 1f) "Обычная" else "${sp}x", c.speed == sp, { c.changeSpeed(sp); panel = null }, requestFocus = c.speed == sp)
                }
            }
        }
    }
}

@Composable
private fun SeekBar(c: PlayerController, onSeek: (Long) -> Unit, focusable: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    val dur = c.duration
    val pos = c.position
    Column {
        Box(
            Modifier.fillMaxWidth().height(22.dp)
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        Key.DirectionLeft -> { onSeek(-10_000); true }
                        Key.DirectionRight -> { onSeek(10_000); true }
                        else -> false
                    }
                }
                .then(if (focusable) Modifier.focusable() else Modifier)
                .e2e("player:seek"),
            contentAlignment = Alignment.CenterStart,
        ) {
            val h = if (focused) 8.dp else 5.dp
            Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(4.dp)).background(Color(0x40FFFFFF))) {
                if (dur > 0) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((c.buffered.toFloat() / dur).coerceIn(0f, 1f)).background(Color(0x55FFFFFF)))
                    val fill = if (c.isBlack) cc.animeon.tv.ui.Club.seek else Brush.horizontalGradient(listOf(C.AccentDeep, C.Accent2))
                    Box(Modifier.fillMaxHeight().fillMaxWidth((pos.toFloat() / dur).coerceIn(0f, 1f)).background(fill))
                }
            }
            if (dur > 0) {
                // skip segment marks
                c.stream?.skips?.forEach { s ->
                    Box(
                        Modifier.fillMaxWidth((s.start * 1000 / dur).toFloat().coerceIn(0f, 1f)).height(h)
                    ) {
                        Box(Modifier.align(Alignment.CenterEnd).width(2.dp).height(h + 4.dp).background(C.Yellow))
                    }
                }
                if (focused) {
                    Box(Modifier.fillMaxWidth((pos.toFloat() / dur).coerceIn(0.005f, 1f))) {
                        Box(Modifier.align(Alignment.CenterEnd).offset(x = 8.dp).size(16.dp).clip(CircleShape).background(Color.White))
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row {
            Text(fmtTime(pos / 1000), style = T.bodyBold)
            Spacer(Modifier.weight(1f))
            Text(if (dur > 0) "-" + fmtTime((dur - pos) / 1000) + "  /  " + fmtTime(dur / 1000) else "", style = T.body.copy(color = C.Text2))
        }
    }
}
