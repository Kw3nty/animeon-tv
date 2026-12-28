package cc.animeon.tv.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.tv.material3.Icon
import cc.animeon.tv.data.FranchiseNode
import cc.animeon.tv.data.Still

// ---------------------------------------------------------------- franchise timeline
// One step of the timeline drawn above each franchise card: year (or "ВЫ ЗДЕСЬ"), a numbered marker and the line.
// The line halves reach into the gap between cards so neighbouring steps join into one continuous line.
private val StepLineY = 32.dp

@Composable
fun FranchiseStep(index: Int, total: Int, current: Int, node: FranchiseNode, width: Dp, gap: Dp) {
    val isCur = index == current
    Box(
        Modifier.width(width).height(64.dp).drawBehind {
            val cy = StepLineY.toPx()
            val cx = size.width / 2f
            val ext = gap.toPx() / 2f + 1f
            val sw = 2.dp.toPx()
            // segment i joins step i-1 and step i
            fun seg(i: Int, from: Float, to: Float) {
                if (i <= 0 || i >= total) return
                val dashed = current >= 0 && i > current
                val col = when {
                    current >= 0 && i == current -> C.Accent
                    dashed -> C.Text3.copy(alpha = 0.5f)
                    else -> C.Text3.copy(alpha = 0.6f)
                }
                drawLine(
                    col, Offset(from, cy), Offset(to, cy), sw, StrokeCap.Round,
                    if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())) else null,
                )
            }
            seg(index, -ext, cx)
            seg(index + 1, cx, size.width + ext)
        }
    ) {
        Text(
            if (isCur) "ВЫ ЗДЕСЬ" else node.anime.year.takeIf { it > 0 }?.toString() ?: "",
            style = if (isCur) T.smallBold.copy(color = C.Accent2) else T.small.copy(color = C.Text3),
            modifier = Modifier.align(Alignment.TopCenter),
        )
        val d = if (isCur) 32.dp else 26.dp
        // TV series and films are circles, everything else (specials, OVA, ONA, recaps...) a diamond, as on the site
        val diamond = !isCur && node.anime.kind.isNotEmpty() && node.anime.kind !in setOf("tv", "movie")
        Box(
            Modifier.align(Alignment.TopCenter).offset(y = StepLineY - d / 2).size(d),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isCur -> Box(
                    Modifier.fillMaxSize().clip(CircleShape).background(C.Accent)
                        .border(3.dp, C.Accent2.copy(alpha = 0.55f), CircleShape)
                )
                diamond -> Box(
                    Modifier.size(d * 0.76f).rotate(45f).clip(RoundedCornerShape(5.dp)).background(C.Surface3)
                        .border(1.dp, C.Line, RoundedCornerShape(5.dp))
                )
                else -> Box(Modifier.fillMaxSize().clip(CircleShape).background(C.Surface3).border(1.dp, C.Line, CircleShape))
            }
            Text("${index + 1}", style = T.smallBold.copy(color = if (isCur) Color.White else C.Text2))
        }
    }
}

// ---------------------------------------------------------------- trailer
@Composable
fun TrailerCard(trailerId: String, still: Still?, poster: String, modifier: Modifier, onLongClick: () -> Unit, onClick: () -> Unit) {
    FocusSurface(
        onClick = onClick, onLongClick = onLongClick, modifier = modifier.width(236.dp).height(133.dp),
        shape = RoundedCornerShape(10.dp), scale = 1.05f, color = C.Surface2, focusedColor = C.Surface2,
    ) {
        Img(still?.url, Modifier.fillMaxSize(), fallback = still?.backup ?: poster)
        Img("https://i.ytimg.com/vi/$trailerId/mqdefault.jpg", Modifier.fillMaxSize(), placeholder = Color.Transparent,
            fallback = "https://img.youtube.com/vi/$trailerId/hqdefault.jpg")
        Box(Modifier.fillMaxSize().background(Color(0x55000000)))
        Box(
            Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).background(C.Accent),
            contentAlignment = Alignment.Center,
        ) { Icon(Ic.Play, null, Modifier.size(28.dp), tint = Color.White) }
        Pill("Трейлер", Modifier.align(Alignment.BottomStart).padding(8.dp), bg = Color(0xCC000000), fg = Color.White)
    }
}

@Composable
fun TrailerQr(id: String, onClose: () -> Unit) {
    SidePanel("Трейлер на YouTube", onClose) {
        item {
            val code = remember(id) { qrBitmap("https://www.youtube.com/watch?v=$id").asImageBitmap() }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(code, "QR-код трейлера", Modifier.size(220.dp).background(Color.White).padding(8.dp))
                Text("Откройте камеру телефона и наведите её на QR-код.", style = T.body, modifier = Modifier.padding(12.dp))
            }
        }
        item { OptionItem("Закрыть", false, onClose, requestFocus = true) }
    }
}

/** Opens the YouTube trailer in the TV's YouTube app (or another app that handles YouTube links, e.g. SmartTube). */
fun openTrailer(ctx: Context, id: String): Boolean {
    // explicit apps first: a plain https link may be swallowed by the TV's "no browser" stub without an error
    val url = Uri.parse("https://www.youtube.com/watch?v=$id")
    val apps = listOf(
        "org.smarttube.beta", "org.smarttube.stable", "com.teamsmart.videomanager.tv",
        "com.liskovsoft.smarttubetv.beta", "com.liskovsoft.smarttubetv", "com.google.android.youtube.tv",
    )
    val tries = apps.map { Intent(Intent.ACTION_VIEW, url).setPackage(it) } + Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id"))
    for (i in tries) {
        try {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    return false
}

// ---------------------------------------------------------------- full-screen screenshots
@Composable
fun ShotViewer(shots: List<Still>, start: Int, poster: String, onClose: () -> Unit) {
    var i by remember { mutableIntStateOf(start.coerceIn(0, maxOf(0, shots.lastIndex))) }
    // OK closes the viewer, but only after a fresh press (the press that opened it must not close it)
    var okArmed by remember { mutableStateOf(false) }
    val fr = remember { FocusRequester() }
    BackHandler(onBack = onClose)
    Box(
        Modifier.fillMaxSize().background(Color(0xF5050408)).testTag("shots:viewer")
            .focusRequester(fr)
            .onPreviewKeyEvent { e ->
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    Key.DirectionLeft -> { if (down && i > 0) i--; true }
                    Key.DirectionRight -> { if (down && i < shots.lastIndex) i++; true }
                    Key.DirectionUp, Key.DirectionDown -> true
                    Key.Back -> { if (!down) onClose(); true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (down) okArmed = true else if (okArmed) onClose()
                        true
                    }
                    else -> false
                }
            }
            .focusable()
    ) {
        if (shots.isNotEmpty()) {
            Img(
                shots[i].url, Modifier.fillMaxSize().padding(start = 72.dp, end = 72.dp, top = 40.dp, bottom = 64.dp),
                scale = ContentScale.Fit, placeholder = Color.Transparent, fallback = shots[i].backup ?: poster,
            )
        }
        if (i > 0) Arrow("‹", Modifier.align(Alignment.CenterStart).padding(start = 18.dp))
        if (i < shots.lastIndex) Arrow("›", Modifier.align(Alignment.CenterEnd).padding(end = 18.dp))
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${i + 1} / ${shots.size}", style = T.bodyBold)
            Text("◀ ▶ — листать  ·  ОК или Назад — закрыть", style = T.small.copy(color = C.Text3))
        }
    }
    LaunchedEffect(Unit) { fr.tryFocus() }
}

@Composable
private fun Arrow(s: String, modifier: Modifier) {
    Box(modifier.size(46.dp).clip(CircleShape).background(Color(0x66000000)), contentAlignment = Alignment.Center) {
        Text(s, style = T.h1.copy(color = C.Text))
    }
}
