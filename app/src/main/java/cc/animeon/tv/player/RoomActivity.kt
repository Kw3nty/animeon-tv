package cc.animeon.tv.player

import cc.animeon.tv.data.Stickers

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import cc.animeon.tv.data.CoWatch
import cc.animeon.tv.data.CwMember
import cc.animeon.tv.data.CwMsg
import cc.animeon.tv.data.Net
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.SkipSeg
import cc.animeon.tv.data.fmtTime
import cc.animeon.tv.data.voiceLabel
import cc.animeon.tv.ui.AnimeOnTheme
import cc.animeon.tv.ui.HideImeOnDispose
import cc.animeon.tv.ui.backCloses
import cc.animeon.tv.ui.C
import cc.animeon.tv.ui.FocusSurface
import cc.animeon.tv.ui.IconBtn
import cc.animeon.tv.ui.Ic
import cc.animeon.tv.ui.Img
import cc.animeon.tv.ui.OptionItem
import cc.animeon.tv.ui.Pill
import cc.animeon.tv.ui.SidePanel
import cc.animeon.tv.ui.Spinner
import cc.animeon.tv.ui.T
import cc.animeon.tv.ui.TvButton
import cc.animeon.tv.ui.TvChip
import cc.animeon.tv.ui.TvTextField
import cc.animeon.tv.ui.qrBitmap
import cc.animeon.tv.ui.tryFocus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** "Смотреть вместе": a watch-together room of the site, or the site's live channel ([live]). */
class RoomActivity : ComponentActivity() {
    companion object {
        fun start(ctx: Context, code: String, invite: String? = null, password: String? = null, created: Boolean = false) {
            if (!invite.isNullOrBlank()) CwInvites.put(ctx, code, invite)
            ctx.startActivity(
                Intent(ctx, RoomActivity::class.java).putExtra("code", code)
                    .putExtra("invite", invite?.ifBlank { null } ?: CwInvites.get(ctx, code))
                    .putExtra("password", password).putExtra("created", created)
            )
        }

        fun startLive(ctx: Context) {
            ctx.startActivity(Intent(ctx, RoomActivity::class.java).putExtra("live", true))
        }
    }

    private lateinit var player: ExoPlayer
    private var controller: CoController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(6_000)
            .setReadTimeoutMs(10_000)
        // a small buffer target: sync seeks inside the buffer are instant, and catching up after a pause is quick
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 40_000, 1_200, 2_500).build()
        player = ExoPlayer.Builder(this, playbackRenderers(this))
            .setTrackSelector(SubtitleSelector(this))
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)).setLoadErrorHandlingPolicy(CwRetryPolicy())
            )
            .setLoadControl(load)
            .build()
        val live = intent.getBooleanExtra("live", false)
        val code = intent.getStringExtra("code") ?: ""
        val invite = intent.getStringExtra("invite")
        val password = intent.getStringExtra("password")
        val created = intent.getBooleanExtra("created", false)
        setContent {
            AnimeOnTheme {
                val scope = rememberCoroutineScope()
                val ctl = remember { CoController(player, scope, code, invite, password, live, created).also { controller = it } }
                LaunchedEffect(Unit) { ctl.start() }
                DisposableEffect(Unit) { onDispose { ctl.release() } }
                RoomScreen(ctl, onExit = { finish() }, onLogin = {
                    startActivity(
                        Intent(this@RoomActivity, cc.animeon.tv.ui.MainActivity::class.java)
                            .setAction(cc.animeon.tv.ui.MainActivity.ACTION_LOGIN)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                    finish()
                })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        controller?.resume()
    }

    override fun onStop() {
        super.onStop()
        controller?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player.release()
    }
}

/** Invite codes of private rooms we joined, so the room can be opened again from the list. */
object CwInvites {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("cowatch", Context.MODE_PRIVATE)
    fun put(ctx: Context, code: String, invite: String) {
        sp(ctx).edit().putString("inv:" + code.uppercase(), invite.trim()).apply()
    }

    fun get(ctx: Context, code: String): String? = sp(ctx).getString("inv:" + code.uppercase(), null)

    /** "https://animeon.cc/together/CODE?invite=XXXX" -> CODE to XXXX */
    fun parse(text: String): Pair<String, String?> {
        val t = text.trim()
        val m = Regex("""together/([A-Za-z0-9_-]+)""").find(t)
        val code = m?.groupValues?.get(1) ?: t.substringBefore('?').substringAfterLast('/')
        val inv = Regex("""[?&](?:invite|inv|i)=([A-Za-z0-9_-]+)""").find(t)?.groupValues?.get(1)
        return code.uppercase() to inv
    }
}

private class CwRetryPolicy : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(6) {
    override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val d = super.getRetryDelayMsFor(info)
        return if (d == androidx.media3.common.C.TIME_UNSET) d else minOf(300L * info.errorCount, 1500L)
    }
}

private const val E2E = "AnimeOnE2E"

private fun Modifier.e2e(name: String): Modifier =
    this.testTag(name).onFocusChanged { if (it.isFocused || it.hasFocus) Log.i(E2E, "focus $name") }

private val ChatW = 290.dp

fun roleColor(r: String): Color = when (r) {
    "host" -> C.Yellow
    "mod" -> C.Accent2
    else -> C.Text
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun RoomScreen(c: CoController, onExit: () -> Unit, onLogin: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val sp = remember { ctx.getSharedPreferences("cowatch", Context.MODE_PRIVATE) }
    var chat by remember { mutableStateOf(sp.getBoolean("chat", true)) }
    var controls by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf<String?>(null) }
    var memberSel by remember { mutableStateOf<CwMember?>(null) }
    var compose by remember { mutableStateOf(false) }
    var exitAsk by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var seekFlash by remember { mutableLongStateOf(0L) }
    val rootFr = remember { FocusRequester() }
    val playFr = remember { FocusRequester() }
    val writeFr = remember { FocusRequester() }
    val chatWriteFr = remember { FocusRequester() }
    var chatFocused by remember { mutableStateOf(false) }
    var lastPanel by remember { mutableStateOf<String?>(null) }
    val btnFrs = remember { listOf("eps", "voice", "quality", "members", "invite", "chat", "write", "exit").associateWith { FocusRequester() } }

    fun setChat(v: Boolean) {
        chat = v
        sp.edit().putBoolean("chat", v).apply()
    }

    fun show() {
        controls = true
        interaction++
    }

    fun hide() {
        controls = false
        rootFr.tryFocus()
    }

    // ---------------------------------------------------------------- not in the room yet
    if (c.phase != CoController.Phase.Ready) {
        BackHandler { onExit() }
        PhaseScreen(c, onExit, onLogin)
        return
    }

    fun onBack() {
        when {
            panel != null -> panel = null
            compose -> compose = false
            c.autoNextCountdown >= 0 -> c.cancelAutoNext()
            controls && c.media != null && c.mediaError == null -> hide()
            c.live -> onExit()
            else -> exitAsk = true
        }
    }
    BackHandler { onBack() }
    // BACK is handled on the root: left to Compose, a BACK on a focused button first becomes a "focus exit" that
    // parks focus on the invisible root (controls stay up, nothing is focused and the D-pad seems dead).
    var backDown by remember { mutableStateOf(false) }
    var rootFocused by remember { mutableStateOf(false) }
    LaunchedEffect(controls, interaction, c.isPlaying, panel, compose, exitAsk, chatFocused) {
        if (controls && c.isPlaying && panel == null && !compose && !exitAsk && !chatFocused) {
            delay(6000)
            hide()
        }
    }
    // someone paused the room: bring the controls up, like a regular player does
    val roomPlaying = c.state?.playing == true
    var wasPlaying by remember { mutableStateOf(roomPlaying) }
    LaunchedEffect(roomPlaying) {
        if (wasPlaying && !roomPlaying && !controls && panel == null && !compose && !exitAsk && c.media != null) show()
        wasPlaying = roomPlaying
    }
    fun focusMain() {
        if (c.canControl && playFr.tryFocus()) return
        if (btnFrs.getValue("write").tryFocus()) return
        rootFr.tryFocus()
    }
    LaunchedEffect(panel, compose, exitAsk) {
        val p = panel
        Log.i(E2E, "panel ${p ?: if (compose) "compose" else if (exitAsk) "exit" else "none"}")
        if (p != null || compose || exitAsk) {
            if (lastPanel == null) lastPanel = p ?: if (compose) (if (chatFocused) "chatwrite" else "write") else "exit"
            return@LaunchedEffect
        }
        val lp = lastPanel
        lastPanel = null
        if (lp == null) return@LaunchedEffect
        // after a choice (or BACK) the controls stay up with focus on the button that opened the panel
        controls = true
        interaction++
        delay(80)
        val key = if (lp.startsWith("member")) "members" else lp
        val ok = if (key == "chatwrite") chat && chatWriteFr.tryFocus() else btnFrs[key]?.tryFocus() == true
        if (!ok) focusMain()
    }
    LaunchedEffect(controls) {
        Log.i(E2E, "controls $controls")
        if (controls) {
            delay(40)
            focusMain()
        } else rootFr.tryFocus()
    }
    // role changes (became host / lost the remote) rebuild the controls: keep focus inside
    LaunchedEffect(c.canControl) {
        if (controls && panel == null && !compose) {
            delay(60)
            focusMain()
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .semantics { testTagsAsResourceId = true }
            .onPreviewKeyEvent { e ->
                // remote activity for the site's presence check ("ia" of the watch events, idle limit)
                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) c.interaction()
                if (panel != null || compose || exitAsk || c.presenceAsk) return@onPreviewKeyEvent false
                if (e.key == Key.Back) {
                    if (e.type == KeyEventType.KeyDown) backDown = true
                    else if (e.type == KeyEventType.KeyUp && backDown) { backDown = false; onBack() }
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        c.togglePlay(); show(); return@onPreviewKeyEvent true
                    }
                    Key.MediaFastForward -> { c.seekBy(30_000); seekFlash = System.currentTimeMillis(); return@onPreviewKeyEvent true }
                    Key.MediaRewind -> { c.seekBy(-30_000); seekFlash = System.currentTimeMillis(); return@onPreviewKeyEvent true }
                    Key.MediaNext -> { c.nextEpisode(); return@onPreviewKeyEvent true }
                    Key.MediaPrevious -> { c.prevEpisode(); return@onPreviewKeyEvent true }
                }
                if (c.autoNextCountdown >= 0) return@onPreviewKeyEvent false
                if (controls) {
                    interaction++
                    // the controls are up but focus sits on the root (e.g. right after they were rebuilt): pull it back in
                    if (rootFocused && e.key in setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Enter)) {
                        focusMain()
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        val s = if (c.canControl) c.activeSkip() else null
                        when {
                            s != null -> c.skip(s)
                            c.canControl -> { c.togglePlay(); show() }
                            else -> show()
                        }
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> {
                        if (c.canControl) {
                            c.seekBy(if (e.key == Key.DirectionLeft) -10_000 else 10_000)
                            seekFlash = System.currentTimeMillis()
                        } else show()
                        true
                    }
                    Key.DirectionUp, Key.DirectionDown, Key.Menu -> { show(); true }
                    else -> false
                }
            }
            .onFocusChanged { rootFocused = it.isFocused }
            .focusRequester(rootFr)
            .focusable()
    ) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                VideoArea(
                    c, controls, seekFlash, playFr, btnFrs, chat,
                    onInteract = { interaction++ },
                    onPanel = { panel = it },
                    onChat = { setChat(!chat); interaction++ },
                    onWrite = { compose = true },
                    onExit = { if (c.live) onExit() else exitAsk = true },
                )
            }
            if (chat) ChatPanel(c, chatWriteFr, onFocus = { chatFocused = it }, onWrite = { compose = true })
        }

        // notices (errors of actions, role changes, "the host controls the player")
        val n = c.notice
        LaunchedEffect(c.noticeId) {
            if (n != null) {
                delay(3600)
                c.notice = null
            }
        }
        AnimatedVisibility(
            n != null, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 26.dp).zIndex(10f),
        ) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(C.Surface3).padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Ic.Info, null, Modifier.size(18.dp), tint = C.Accent2)
                Spacer(Modifier.width(10.dp))
                Text(c.notice ?: "", style = T.bodyBold, modifier = Modifier.testTag("room:notice"))
            }
        }

        // ---------------------------------------------------------------- panels
        when (panel) {
            "eps" -> SidePanel("Серии", { panel = null }, selected = c.episodes.indexOf(c.episode)) {
                items(c.episodes) { ep ->
                    OptionItem("Серия $ep", ep == c.episode, { panel = null; if (ep != c.episode) c.loadEpisode(ep) }, requestFocus = ep == c.episode, modifier = Modifier.e2e("opt:$ep"))
                }
                if (c.episodes.isEmpty()) item { Text("Список серий загружается…", style = T.body, modifier = Modifier.padding(12.dp)) }
            }
            "voice" -> SidePanel("Озвучка", { panel = null }, selected = c.voices.indexOf(c.translation)) {
                items(c.voices) { v ->
                    OptionItem(voiceLabel(v), v == c.translation, { panel = null; if (v != c.translation) c.loadVoice(v) }, requestFocus = v == c.translation, modifier = Modifier.e2e("opt:" + v.replace(' ', '_')))
                }
                if (c.voices.isEmpty()) item { Text("Других озвучек для этой серии нет", style = T.body, modifier = Modifier.padding(12.dp)) }
            }
            "quality" -> SidePanel("Качество", { panel = null }) {
                val q = c.media?.qualities?.keys?.sortedDescending().orEmpty()
                items(q) { h ->
                    OptionItem("${h}p", h == c.quality, { panel = null; c.changeQuality(h) }, requestFocus = h == c.quality, modifier = Modifier.e2e("opt:${h}p"))
                }
                if (q.isEmpty()) item { OptionItem("Авто", true, { panel = null }, requestFocus = true) }
            }
            "members" -> MembersPanel(c, onClose = { panel = null }, onPick = { m -> memberSel = m; panel = "member" })
            "member" -> {
                val m = memberSel
                if (m == null) panel = null else MemberActions(c, m, onClose = { panel = "members" }, onDone = { panel = "members" })
            }
            "invite" -> InvitePanel(c, onClose = { panel = null })
        }
        if (compose) ComposeDialog(c, onClose = { compose = false })
        // "Вы ещё смотрите?": the room keeps playing for everybody, only this account's watch time waits for the answer
        if (c.presenceAsk && !exitAsk) PresenceDialog(
            onWatching = { c.presenceContinue(); show() },
            onLeave = { c.presenceContinue(); exitAsk = true },
        )
        if (exitAsk) ExitRoomDialog(
            c,
            // the host just disconnects (the room keeps going and they can come back); others leave the room
            onLeave = { if (!c.isHost) c.leave(close = false); onExit() },
            onClose = { c.leave(close = true); onExit() },
            onStay = { exitAsk = false; show() },
        )
    }
}

// ---------------------------------------------------------------- phases (joining / password / errors)
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PhaseScreen(c: CoController, onExit: () -> Unit, onLogin: () -> Unit) {
    val fr = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(C.Bg).semantics { testTagsAsResourceId = true }, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(520.dp)) {
            when (c.phase) {
                CoController.Phase.Joining -> {
                    Spinner(size = 52.dp)
                    Spacer(Modifier.height(18.dp))
                    Text(if (c.live) "Подключаемся к эфиру…" else "Входим в комнату…", style = T.h2, modifier = Modifier.testTag("room:joining"))
                    Spacer(Modifier.height(18.dp))
                    TvButton("Отмена", onExit, Modifier.focusRequester(fr), icon = Ic.Close)
                }
                CoController.Phase.NeedPassword -> {
                    var pw by remember { mutableStateOf("") }
                    PhaseIcon(Ic.Lock)
                    Text("Комната защищена паролем", style = T.h2)
                    if (c.failText.isNotEmpty() && c.failText != "Нужен пароль комнаты.") {
                        Spacer(Modifier.height(6.dp))
                        Text(c.failText, style = T.body.copy(color = C.Red))
                    }
                    Spacer(Modifier.height(18.dp))
                    TvTextField(
                        pw, { pw = it }, "Пароль", Modifier.width(400.dp), icon = Ic.Lock, password = true,
                        tag = "room:password", outerRequester = fr, onDone = { if (pw.isNotEmpty()) c.retryJoin(newPassword = pw) },
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("Войти", { if (pw.isNotEmpty()) c.retryJoin(newPassword = pw) }, Modifier.testTag("room:pwgo"), icon = Ic.Login, primary = true)
                        TvButton("Назад", onExit, icon = Ic.Close)
                    }
                }
                CoController.Phase.NeedLogin -> {
                    PhaseIcon(Ic.Person)
                    Text("Войдите в аккаунт", style = T.h2)
                    Spacer(Modifier.height(6.dp))
                    Text("Смотреть вместе можно только с аккаунтом AnimeOn.", style = T.body, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("Войти", onLogin, Modifier.focusRequester(fr), icon = Ic.Login, primary = true)
                        TvButton("Назад", onExit, icon = Ic.Close)
                    }
                }
                CoController.Phase.Ended -> {
                    PhaseIcon(Ic.Group)
                    Text("Комната закрыта", style = T.h2, modifier = Modifier.testTag("room:ended"))
                    Spacer(Modifier.height(6.dp))
                    Text("Хост завершил совместный просмотр.", style = T.body, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(18.dp))
                    TvButton("Выйти", onExit, Modifier.focusRequester(fr), icon = Ic.Close, primary = true)
                }
                else -> {
                    PhaseIcon(Ic.Info)
                    Text(if (c.live) "Не удалось открыть эфир" else "Не удалось войти в комнату", style = T.h2)
                    Spacer(Modifier.height(6.dp))
                    Text(c.failText, style = T.body, textAlign = TextAlign.Center, maxLines = 4, modifier = Modifier.testTag("room:fail"))
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("Повторить", { c.retryJoin() }, Modifier.focusRequester(fr), icon = Ic.Refresh, primary = true)
                        TvButton("Выйти", onExit, icon = Ic.Close)
                    }
                }
            }
        }
    }
    LaunchedEffect(c.phase) {
        delay(60)
        fr.tryFocus()
    }
}

@Composable
private fun PhaseIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Box(Modifier.size(64.dp).clip(CircleShape).background(C.Accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(30.dp), tint = C.Accent2)
    }
    Spacer(Modifier.height(16.dp))
}

// ---------------------------------------------------------------- video + controls
@Composable
private fun VideoArea(
    c: CoController,
    controls: Boolean,
    seekFlash: Long,
    playFr: FocusRequester,
    btnFrs: Map<String, FocusRequester>,
    chat: Boolean,
    onInteract: () -> Unit,
    onPanel: (String) -> Unit,
    onChat: () -> Unit,
    onWrite: () -> Unit,
    onExit: () -> Unit,
) {
    var flashTick by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    this.player = c.player
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    keepScreenOn = true
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        val err = c.mediaError
        if (err == null && (c.resolving || c.buffering || c.media == null)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spinner(size = 52.dp)
                    if (c.media == null || c.resolving) {
                        Spacer(Modifier.height(14.dp))
                        Text(if (c.live) "Подключаемся к эфиру…" else "Загружаем серию…", style = T.body)
                    }
                }
            }
        }

        val flash = flashTick >= 0 && System.currentTimeMillis() - seekFlash < 2000
        LaunchedEffect(seekFlash) {
            if (seekFlash > 0) {
                delay(2100)
                flashTick++
            }
        }
        AnimatedVisibility(controls || err != null, enter = fadeIn(), exit = fadeOut()) {
            Controls(c, playFr, btnFrs, chat, onInteract, onPanel, onChat, onWrite, onExit)
        }
        if (!controls && flash) {
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 40.dp, vertical = 28.dp)) {
                CwSeekBar(c, onSeek = {}, focusable = false)
            }
        }

        // skip OP/ED (only for those who control the room)
        val skip = if (c.canControl && c.autoNextCountdown < 0) c.activeSkip() else null
        if (skip != null) {
            val label = if (skip.type == "op") "Пропустить опенинг" else "Пропустить эндинг"
            Box(Modifier.align(Alignment.BottomEnd).padding(end = 40.dp, bottom = if (controls) 150.dp else 40.dp)) {
                TvButton(if (controls) label else "$label  ·  OK", { c.skip(skip) }, Modifier.e2e("room:skip"), icon = Ic.Skip, primary = true)
            }
        }
        // waiting for the host after the episode ended
        if (c.ended && !c.canControl && !c.live && c.autoNextCountdown < 0 && err == null) {
            Box(Modifier.align(Alignment.Center)) {
                Pill("Серия закончилась — ждём, пока хост включит следующую", bg = Color(0xCC17151F), icon = Ic.Clock)
            }
        }
        // a new message while the chat column is hidden
        if (!chat) IncomingBubble(c, Modifier.align(Alignment.BottomStart).padding(start = 40.dp, bottom = if (controls) 170.dp else 40.dp))

        if (err != null) {
            Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 520.dp).padding(horizontal = 24.dp)) {
                    Icon(Ic.Info, null, Modifier.size(42.dp), tint = C.Red)
                    Spacer(Modifier.height(12.dp))
                    Text(if (c.live && c.slot == null) "Эфир на паузе" else "Не удалось включить видео", style = T.h2)
                    Spacer(Modifier.height(6.dp))
                    Text(err, style = T.body, maxLines = 3, textAlign = TextAlign.Center, modifier = Modifier.testTag("room:error"))
                    Spacer(Modifier.height(18.dp))
                    val fr = remember { FocusRequester() }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("Повторить", { c.reloadMedia() }, Modifier.focusRequester(fr).e2e("room:retry"), icon = Ic.Refresh, primary = true)
                        if (c.canControl && c.voices.size > 1) TvButton("Другая озвучка", { onPanel("voice") }, icon = Ic.Mic)
                        TvButton("Выйти", onExit, icon = Ic.Close)
                    }
                    LaunchedEffect(err) { delay(60); fr.tryFocus() }
                }
            }
        }

        if (c.autoNextCountdown >= 0) {
            Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Следующая серия через ${c.autoNextCountdown}", style = T.h1)
                    Spacer(Modifier.height(6.dp))
                    Text("Включится у всех в комнате", style = T.body)
                    Spacer(Modifier.height(18.dp))
                    val fr = remember { FocusRequester() }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("Смотреть сейчас", { c.nextEpisode() }, Modifier.focusRequester(fr).e2e("room:nextnow"), icon = Ic.Play, primary = true)
                        TvButton("Отмена", { c.cancelAutoNext() }, icon = Ic.Close)
                    }
                    LaunchedEffect(Unit) { delay(60); fr.tryFocus() }
                }
            }
        }
    }
}

@Composable
private fun Controls(
    c: CoController,
    playFr: FocusRequester,
    btnFrs: Map<String, FocusRequester>,
    chat: Boolean,
    onInteract: () -> Unit,
    onPanel: (String) -> Unit,
    onChat: () -> Unit,
    onWrite: () -> Unit,
    onExit: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(170.dp).background(Brush.verticalGradient(listOf(Color(0xD9000000), Color.Transparent))))
        Box(
            Modifier.fillMaxWidth().height(250.dp).align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
        )
        // top: what is on + room status + room actions
        Row(Modifier.fillMaxWidth().padding(start = 40.dp, top = 26.dp, end = 32.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                val r = c.room
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (c.live) {
                        Pill("ЭФИР", bg = C.Red, fg = Color.White, icon = Ic.Live)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        if (c.live) "Прямой эфир AnimeOn" else r?.title?.ifEmpty { null } ?: "Совместный просмотр",
                        style = T.smallBold.copy(color = C.Accent2), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(c.title, style = T.h1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("room:title"))
                val sub = listOfNotNull(
                    if (c.episode > 0) "Серия ${c.episode}" else null,
                    c.translation.ifEmpty { null }?.let { voiceLabel(it) },
                    if (!c.live) r?.hostName?.ifEmpty { null }?.let { "хост $it" } else null,
                ).joinToString("  ·  ")
                Text(sub, style = T.body.copy(color = C.Text2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clipToBounds(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SyncPill(c)
                    if (c.viewers > 0) Pill("${c.viewers} ${plural(c.viewers, "смотрит", "смотрят", "смотрят")}", bg = Color(0x99000000), icon = Ic.Group)
                    if (!c.live && c.me?.role == "host") Pill("Вы хост", bg = Color(0x99000000), fg = C.Yellow, icon = Ic.Star)
                    else if (!c.live && c.me?.role == "mod") Pill("Вы модератор", bg = Color(0x99000000), fg = C.Accent2)
                    if (c.live) c.nextSlot?.let { n -> Pill("Далее: ${n.animeTitle}" + (if (n.episode > 0) ", серия ${n.episode}" else ""), bg = Color(0x99000000)) }
                }
                Spacer(Modifier.width(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton("Написать", { onWrite() }, Modifier.focusRequester(btnFrs.getValue("write")).e2e("room:write"), icon = Ic.Send, compact = true)
                TvButton(if (chat) "Скрыть чат" else "Чат", onChat, Modifier.focusRequester(btnFrs.getValue("chat")).e2e("room:chat"), icon = Ic.Chat, compact = true)
                if (!c.live) {
                    val online = c.members.count { it.online }.takeIf { it > 0 } ?: c.members.size
                    TvButton("$online", { onPanel("members") }, Modifier.focusRequester(btnFrs.getValue("members")).e2e("room:members"), icon = Ic.Group, compact = true)
                    TvButton("Пригласить", { onPanel("invite") }, Modifier.focusRequester(btnFrs.getValue("invite")).e2e("room:invite"), icon = Ic.Add, compact = true)
                }
                }
                }
            }
        }

        // bottom: timeline + remote
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 40.dp, vertical = 26.dp)) {
            CwSeekBar(c, onSeek = { c.seekBy(it); onInteract() }, focusable = c.canControl)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (c.canControl) {
                    IconBtn(if (c.state?.playing == true) Ic.Pause else Ic.Play, { c.togglePlay(); onInteract() }, Modifier.focusRequester(playFr).e2e("room:play"), size = 50.dp)
                    IconBtn(Ic.Rewind, { c.seekBy(-10_000); onInteract() }, Modifier.e2e("room:rew"), size = 42.dp)
                    IconBtn(Ic.Forward, { c.seekBy(10_000); onInteract() }, Modifier.e2e("room:fwd"), size = 42.dp)
                    val eps = c.episodes
                    if (eps.any { it < c.episode }) IconBtn(Ic.Prev, { c.prevEpisode() }, Modifier.e2e("room:prev"), size = 42.dp)
                    if (eps.any { it > c.episode }) IconBtn(Ic.Next, { c.nextEpisode() }, Modifier.e2e("room:next"), size = 42.dp)
                } else {
                    Icon(Ic.Lock, null, Modifier.size(18.dp), tint = C.Text3)
                    Spacer(Modifier.width(2.dp))
                    Text(
                        if (c.live) "Эфир идёт для всех одновременно"
                        else when (c.room?.settings?.controlPolicy) {
                            "mods" -> "Плеером управляют хост и модераторы"
                            else -> "Плеером управляет хост" + (c.room?.hostName?.ifEmpty { null }?.let { " $it" } ?: "")
                        },
                        style = T.body.copy(color = C.Text2), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (c.canControl) {
                    TvButton("Серии", { onPanel("eps") }, Modifier.focusRequester(btnFrs.getValue("eps")).e2e("room:eps"), icon = Ic.Playlist, compact = true)
                    TvButton("Озвучка", { onPanel("voice") }, Modifier.focusRequester(btnFrs.getValue("voice")).e2e("room:voice"), icon = Ic.Mic, compact = true)
                }
                TvButton(if (c.quality > 0) "${c.quality}p" else "Качество", { onPanel("quality") }, Modifier.focusRequester(btnFrs.getValue("quality")).e2e("room:quality"), icon = Ic.Hd, compact = true)
                IconBtn(Ic.Logout, onExit, Modifier.focusRequester(btnFrs.getValue("exit")).e2e("room:exit"), size = 38.dp)
            }
        }
    }
}

@Composable
private fun SyncPill(c: CoController) {
    val (text, color) = when {
        !c.connected && c.reconnecting > 0 -> "Переподключение…" to C.Orange
        !c.connected -> "Подключение…" to C.Text2
        c.mediaError != null || c.media == null -> "В комнате" to C.Green
        c.buffering -> "Загрузка…" to C.Text2
        abs(c.drift) > 1500 -> "Синхронизация…" to C.Yellow
        else -> "Синхронно" to C.Green
    }
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(7.dp))
        Text(text, style = T.smallBold.copy(color = color), modifier = Modifier.testTag("room:sync"))
    }
}

fun plural(n: Int, one: String, few: String, many: String): String {
    val m10 = n % 10
    val m100 = n % 100
    return when {
        m10 == 1 && m100 != 11 -> one
        m10 in 2..4 && m100 !in 12..14 -> few
        else -> many
    }
}

@Composable
private fun CwSeekBar(c: CoController, onSeek: (Long) -> Unit, focusable: Boolean) {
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
                .e2e("room:seek"),
            contentAlignment = Alignment.CenterStart,
        ) {
            val h = if (focused) 8.dp else 5.dp
            Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(4.dp)).background(Color(0x40FFFFFF))) {
                if (dur > 0) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((c.buffered.toFloat() / dur).coerceIn(0f, 1f)).background(Color(0x55FFFFFF)))
                    Box(Modifier.fillMaxHeight().fillMaxWidth((pos.toFloat() / dur).coerceIn(0f, 1f)).background(Brush.horizontalGradient(listOf(C.AccentDeep, C.Accent2))))
                }
            }
            if (dur > 0 && focused) {
                Box(Modifier.fillMaxWidth((pos.toFloat() / dur).coerceIn(0.005f, 1f))) {
                    Box(Modifier.align(Alignment.CenterEnd).offset(x = 8.dp).size(16.dp).clip(CircleShape).background(Color.White))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row {
            Text(fmtTime(pos / 1000), style = T.bodyBold)
            Spacer(Modifier.weight(1f))
            Text(if (dur > 0) "-" + fmtTime((dur - pos).coerceAtLeast(0) / 1000) + "  /  " + fmtTime(dur / 1000) else "", style = T.body.copy(color = C.Text2))
        }
    }
}

// ---------------------------------------------------------------- chat
@Composable
private fun ChatPanel(c: CoController, writeFr: FocusRequester, onFocus: (Boolean) -> Unit, onWrite: () -> Unit) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var listFocused by remember { mutableStateOf(false) }
    val msgs = c.messages
    LaunchedEffect(msgs.size) {
        if (!listFocused && msgs.isNotEmpty()) list.animateScrollToItem(msgs.lastIndex)
    }
    Column(
        Modifier.width(ChatW).fillMaxHeight().background(C.Bg2).padding(top = 22.dp, bottom = 18.dp)
            .onFocusChanged { onFocus(it.hasFocus) }
            .focusGroup()
    ) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Chat, null, Modifier.size(18.dp), tint = C.Accent2)
            Spacer(Modifier.width(8.dp))
            Text(if (c.live) "Чат эфира" else "Чат комнаты", style = T.h2, modifier = Modifier.weight(1f))
            if (c.viewers > 0) {
                Icon(Ic.Group, null, Modifier.size(15.dp), tint = C.Text3)
                Spacer(Modifier.width(4.dp))
                Text("${c.viewers}", style = T.smallBold.copy(color = C.Text3))
            }
        }
        c.pinned?.let { p ->
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.Surface2).padding(10.dp)
            ) {
                Icon(Ic.Pin, null, Modifier.size(14.dp), tint = C.Yellow)
                Spacer(Modifier.width(6.dp))
                Text(p.body.ifEmpty { "Стикер" }, style = T.small.copy(color = C.Text), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .onFocusChanged { listFocused = it.isFocused }
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        Key.DirectionUp -> {
                            if (!list.canScrollBackward) return@onKeyEvent false
                            scope.launch { list.animateScrollBy(-140f) }; true
                        }
                        Key.DirectionDown -> {
                            if (!list.canScrollForward) return@onKeyEvent false
                            scope.launch { list.animateScrollBy(140f) }; true
                        }
                        else -> false
                    }
                }
                .focusable()
                .then(if (listFocused) Modifier.border(BorderStroke(2.dp, C.Accent2), RoundedCornerShape(8.dp)) else Modifier)
                .e2e("room:chatlist")
        ) {
            if (msgs.isEmpty()) {
                Text(
                    "Сообщений пока нет. Напишите первым!", style = T.body.copy(color = C.Text3),
                    modifier = Modifier.align(Alignment.Center).padding(24.dp), textAlign = TextAlign.Center,
                )
            }
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                items(msgs, key = { it.id }) { m -> ChatLine(m, c) }
            }
        }
        Spacer(Modifier.height(10.dp))
        FocusSurface(
            onClick = onWrite,
            modifier = Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(44.dp).focusRequester(writeFr).e2e("room:chatwrite"),
            shape = RoundedCornerShape(50),
            scale = 1.03f,
            color = C.Surface2,
            focusedColor = Color.White,
            contentColor = C.Text2,
            focusedContentColor = C.Bg,
            border = false,
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Send, null, Modifier.size(17.dp), tint = androidx.tv.material3.LocalContentColor.current)
                Spacer(Modifier.width(10.dp))
                Text("Написать сообщение…", style = T.bodyBold, color = androidx.tv.material3.LocalContentColor.current)
            }
        }
    }
}

fun stickerUrl(id: String): String? = Stickers.url(id) // SVG packs are decoded by coil-svg (App.newImageLoader)

@Composable
private fun ChatLine(m: CwMsg, c: CoController) {
    if (m.system) {
        Text(m.body, style = T.small.copy(color = C.Text3), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        return
    }
    val mine = m.authorId.isNotEmpty() && (m.authorId == c.me?.userId || m.authorId == Session.user?.id)
    Row(Modifier.fillMaxWidth()) {
        Img(m.avatar, Modifier.size(26.dp).clip(CircleShape))
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    m.author.ifEmpty { "Гость" }, style = T.smallBold.copy(color = if (mine) C.Accent2 else roleColor(m.role)),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                val rl = CoWatch.roleLabel(m.role)
                if (rl.isNotEmpty()) {
                    Spacer(Modifier.width(5.dp))
                    Text(rl.lowercase(), style = T.small.copy(color = C.Text3))
                }
                if (m.id.startsWith("tmp-")) {
                    Spacer(Modifier.width(5.dp))
                    Icon(Ic.Clock, null, Modifier.size(11.dp), tint = C.Text3)
                }
            }
            val st = stickerUrl(m.sticker)
            when {
                st != null -> Img(st, Modifier.padding(top = 3.dp).size(72.dp), scale = androidx.compose.ui.layout.ContentScale.Fit, placeholder = Color.Transparent)
                m.sticker.isNotEmpty() && m.body.isEmpty() -> Text("Стикер", style = T.body.copy(color = C.Text2))
                m.spoiler -> Text("Спойлер: " + m.body, style = T.body.copy(color = C.Text3))
                else -> Text(m.body, style = T.body.copy(color = C.Text))
            }
            if (m.reactions.isNotEmpty()) {
                val myId = c.me?.userId ?: Session.user?.id ?: ""
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    m.reactions.entries.take(6).forEach { (emoji, users) ->
                        val my = myId.isNotEmpty() && myId in users
                        Text(
                            "$emoji ${users.size}", style = T.small.copy(color = if (my) C.Bg else C.Text),
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (my) C.Accent2 else C.Surface2)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomingBubble(c: CoController, modifier: Modifier) {
    val m = c.lastIncoming ?: return
    var visible by remember(m.id) { mutableStateOf(true) }
    LaunchedEffect(m.id) {
        delay(6500)
        visible = false
    }
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        Row(
            Modifier.widthIn(max = 460.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xE617151F)).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Img(m.avatar, Modifier.size(28.dp).clip(CircleShape))
            Spacer(Modifier.width(10.dp))
            Column {
                Text(m.author, style = T.smallBold.copy(color = roleColor(m.role)), maxLines = 1)
                val st = stickerUrl(m.sticker)
                if (st != null) Img(st, Modifier.padding(top = 2.dp).size(64.dp), scale = androidx.compose.ui.layout.ContentScale.Fit, placeholder = Color.Transparent)
                else Text(
                    if (m.body.isEmpty() && m.sticker.isNotEmpty()) "Стикер" else if (m.spoiler) "Спойлер: ${m.body}" else m.body,
                    style = T.body.copy(color = C.Text), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val QUICK = listOf("Привет! 👋", "Ахах 😂", "Вау 🔥", "Пауза, отойду", "Я тут", "Ещё серию?", "Жду всех", "❤️")

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ComposeDialog(c: CoController, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    // leaving with the keyboard up must not leave the IME attached (it would keep eating D-pad keys)
    HideImeOnDispose()
    var text by remember { mutableStateOf("") }
    val fieldFr = remember { FocusRequester() }
    fun send(s: String) {
        if (s.isBlank()) return
        c.send(s.take(500)) { ok -> if (ok) onClose() }
        text = ""
    }
    Box(
        Modifier.fillMaxSize().zIndex(15f).background(Color(0xB3000000))
            .focusProperties { exit = { FocusRequester.Cancel } }
            // the focus trap swallows BACK (Compose turns it into a focus exit); while the keyboard is up the IME
            // takes the first BACK, so this is "hide keyboard, then close".
            .backCloses(onClose)
            .focusGroup()
            .padding(top = 48.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.width(620.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface).padding(horizontal = 30.dp, vertical = 26.dp)
        ) {
            Text(if (c.live) "Сообщение в чат эфира" else "Сообщение в чат комнаты", style = T.h2)
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvTextField(
                    text, { text = it.take(500) }, "Введите сообщение", Modifier.weight(1f), icon = Ic.Chat,
                    imeAction = ImeAction.Send, tag = "room:msg", outerRequester = fieldFr, autoEdit = true,
                    onDone = { send(text) },
                )
                Spacer(Modifier.width(12.dp))
                TvButton("Отправить", { send(text) }, Modifier.e2e("room:send"), icon = Ic.Send, primary = true)
            }
            Spacer(Modifier.height(16.dp))
            Text("Быстрые ответы", style = T.small.copy(color = C.Text3))
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp)) {
                items(QUICK) { q -> TvChip(q, false, { send(q) }, Modifier.e2e("room:quick")) }
            }
            val myId = c.me?.userId ?: Session.user?.id ?: ""
            val target = c.messages.lastOrNull { !it.system && !it.id.startsWith("tmp-") }
            if (c.reactionsAllowed && target != null) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "Реакция на сообщение " + target.author.ifEmpty { "гостя" } + ": «" + target.body.ifEmpty { "стикер" }.take(40) + "»",
                    style = T.small.copy(color = C.Text3), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp)) {
                    items(Stickers.REACTIONS) { e ->
                        val users = target.reactions[e].orEmpty()
                        TvChip(
                            if (users.isNotEmpty()) "$e ${users.size}" else e, myId.isNotEmpty() && myId in users,
                            { c.react(target.id, e); onClose() }, Modifier.e2e("room:react"),
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Стикеры", style = T.small.copy(color = C.Text3))
            Spacer(Modifier.height(8.dp))
            val stickers = remember(c.stickerPacks) { c.stickerPacks.flatMap { it.ids } }
            if (stickers.isEmpty()) {
                Text(if (Session.user?.premium == true) "Загружаем стикеры…" else "Стикеры доступны с Premium", style = T.small)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp)) {
                    items(stickers) { id ->
                        FocusSurface(
                            onClick = { c.sendSticker(id) { ok -> if (ok) onClose() } },
                            modifier = Modifier.size(76.dp).e2e("room:sticker"),
                        ) {
                            Img(stickerUrl(id), Modifier.fillMaxSize().padding(8.dp), scale = androidx.compose.ui.layout.ContentScale.Fit, placeholder = Color.Transparent)
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { c.loadStickers(); delay(50); fieldFr.tryFocus() }
}

// ---------------------------------------------------------------- members / invite / exit
@Composable
private fun MembersPanel(c: CoController, onClose: () -> Unit, onPick: (CwMember) -> Unit) {
    LaunchedEffect(Unit) { c.reloadMembers() }
    val meId = c.me?.userId ?: ""
    SidePanel("Участники · ${c.members.size}", onClose, width = 420.dp) {
        if (c.isHost) item {
            Text("Выберите участника, чтобы назначить модератора или передать управление.", style = T.small, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        }
        items(c.members, key = { it.userId }) { m ->
            val sub = listOfNotNull(
                CoWatch.roleLabel(m.role).ifEmpty { null },
                when {
                    m.buffering -> "загружается"
                    m.online -> "в сети"
                    else -> "не в сети"
                },
                if (m.level > 0) "ур. ${m.level}" else null,
            ).joinToString(" · ")
            OptionItem(
                m.name + if (m.userId == meId) " (вы)" else "", false,
                { if (c.isHost && m.userId != meId) onPick(m) },
                sub = sub,
                requestFocus = m == c.members.firstOrNull(),
                modifier = Modifier.e2e("member:${m.name}"),
                leading = {
                    Box {
                        Img(m.avatar, Modifier.size(34.dp).clip(CircleShape))
                        Box(
                            Modifier.align(Alignment.BottomEnd).size(10.dp).clip(CircleShape)
                                .background(if (m.online) C.Green else C.Text3)
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun MemberActions(c: CoController, m: CwMember, onClose: () -> Unit, onDone: () -> Unit) {
    SidePanel(m.name, onClose, width = 420.dp) {
        item {
            if (m.role == "mod") OptionItem("Снять модератора", false, { c.memberAction(m, "viewer"); onDone() }, requestFocus = true, modifier = Modifier.e2e("act:viewer"))
            else OptionItem("Сделать модератором", false, { c.memberAction(m, "mod"); onDone() }, sub = "Сможет управлять плеером, если это разрешено", requestFocus = true, modifier = Modifier.e2e("act:mod"))
        }
        item { OptionItem("Передать роль хоста", false, { c.memberAction(m, "host"); onDone() }, sub = "Вы станете обычным участником", modifier = Modifier.e2e("act:host")) }
        item { OptionItem("Удалить из комнаты", false, { c.memberAction(m, "kick"); onDone() }, modifier = Modifier.e2e("act:kick")) }
    }
}

@Composable
private fun InvitePanel(c: CoController, onClose: () -> Unit) {
    val url = c.inviteUrl.ifEmpty { "${Net.origin}/together/${c.code}" }
    val inv = CwInvites.parse(url).second
    val bmp = remember(url) { qrBitmap(url, 480) }
    SidePanel("Пригласить друзей", onClose, width = 440.dp) {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Image(
                    bmp.asImageBitmap(), null,
                    Modifier.size(200.dp).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(8.dp),
                    filterQuality = FilterQuality.None,
                )
                Spacer(Modifier.height(10.dp))
                Text("Наведите камеру телефона — комната откроется на сайте", style = T.small, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Text("Код комнаты", style = T.small.copy(color = C.Text3))
                Text(c.code, style = T.h1, modifier = Modifier.testTag("room:code"))
                if (inv != null && c.room?.type == "private") {
                    Spacer(Modifier.height(8.dp))
                    Text("Код приглашения", style = T.small.copy(color = C.Text3))
                    Text(inv, style = T.h2, modifier = Modifier.testTag("room:invcode"))
                }
                Spacer(Modifier.height(10.dp))
                Text("На другом телевизоре: «Вместе» → «Войти по коду».", style = T.small, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                TvButton("Готово", onClose, Modifier.e2e("invite:done"), icon = Ic.Check, primary = true)
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PresenceDialog(onWatching: () -> Unit, onLeave: () -> Unit) {
    BackHandler(onBack = onWatching)
    val fr = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize().zIndex(20f).background(Color(0xD9000000))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .backCloses(onWatching)
            .focusGroup()
            .testTag("room:presence"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(560.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface).padding(horizontal = 34.dp, vertical = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Вы ещё смотрите?", style = T.h1)
            Spacer(Modifier.height(8.dp))
            Text(
                "Комната продолжает идти. Время просмотра в профиле засчитается снова, когда вы ответите.",
                style = T.body, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Я смотрю", onWatching, Modifier.focusRequester(fr).e2e("presence:watching"), icon = Ic.Play, primary = true)
                TvButton("Выйти из комнаты", onLeave, Modifier.e2e("presence:leave"), icon = Ic.Logout)
            }
        }
    }
    LaunchedEffect(Unit) { delay(40); fr.tryFocus() }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ExitRoomDialog(c: CoController, onLeave: () -> Unit, onClose: () -> Unit, onStay: () -> Unit) {
    BackHandler(onBack = onStay)
    val fr = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize().zIndex(20f).background(Color(0xD9000000))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .backCloses(onStay)
            .focusGroup()
            .testTag("room:exitdialog"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(540.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface).padding(horizontal = 34.dp, vertical = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Выйти из комнаты?", style = T.h1)
            Spacer(Modifier.height(8.dp))
            Text(
                if (c.isHost) "Комната останется открытой: вернуться можно из раздела «Вместе». Или завершите просмотр для всех."
                else "Вернуться можно из раздела «Вместе», пока комната открыта.",
                style = T.body, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Выйти", onLeave, Modifier.focusRequester(fr).e2e("exit:leave"), icon = Ic.Logout, primary = true)
                if (c.isHost) TvButton("Завершить для всех", onClose, Modifier.e2e("exit:close"), icon = Ic.Close)
                TvButton("Остаться", onStay, Modifier.e2e("exit:stay"))
            }
        }
    }
    LaunchedEffect(Unit) { delay(40); fr.tryFocus() }
}
