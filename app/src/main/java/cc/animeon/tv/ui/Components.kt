package cc.animeon.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import cc.animeon.tv.data.Anime
import cc.animeon.tv.data.fmtRating
import cc.animeon.tv.data.kindLabel
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest

// ---------------------------------------------------------------- focus memory
/** Remembers which element had focus on a screen so it can be restored after navigating back. */
class FocusMemory {
    private val requesters = HashMap<String, FocusRequester>()
    var last: String? = null

    fun req(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    /**
     * Restores focus to the last focused element (or [fallback]). Lazy lists compose their items a few frames
     * after the screen appears, so this retries for a short while before giving up on the remembered element.
     */
    suspend fun restore(fallback: String? = null): Boolean {
        for (attempt in 0 until 14) {
            val keys = if (last != null && attempt < 8) listOf(last!!) else listOfNotNull(last, fallback).distinct()
            for (k in keys) {
                val r = requesters[k] ?: continue
                try {
                    restoring = true
                    try {
                        r.requestFocus()
                    } finally {
                        restoring = false
                    }
                    // a focus group (row restorer) may have redirected focus to its default child: now that the
                    // group already holds focus a second request moves it to the exact element
                    if (last != k) r.requestFocus()
                    if (attempt > 0 || k != last) android.util.Log.d("AnimeOnFocus", "restored $k (try $attempt, last=$last)")
                    return true
                } catch (e: Exception) {
                    if (attempt == 0 || attempt == 13) android.util.Log.d("AnimeOnFocus", "restore $k try $attempt: ${e.message}")
                }
            }
            kotlinx.coroutines.delay(40)
        }
        android.util.Log.d("AnimeOnFocus", "restore failed last=$last fallback=$fallback")
        return false
    }

    companion object {
        /** True while a programmatic restore is running, so row restorers don't redirect focus to their entry card. */
        var restoring = false
    }
}

fun Modifier.memo(mem: FocusMemory, key: String): Modifier =
    this.focusRequester(mem.req(key)).onFocusChanged {
        if (it.hasFocus && mem.last != key) {
            mem.last = key
            if (cc.animeon.tv.BuildConfig.DEBUG) android.util.Log.v("AnimeOnFocus", "last=$key")
        }
    }

fun FocusRequester.tryFocus(): Boolean = try {
    requestFocus(); true
} catch (_: Exception) {
    false
}

// ---------------------------------------------------------------- surfaces
@Composable
fun FocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    scale: Float = 1.05f,
    color: Color = C.Surface,
    focusedColor: Color = C.Surface2,
    contentColor: Color = C.Text,
    focusedContentColor: Color = C.Text,
    border: Boolean = true,
    borderColor: Color = C.Accent2,
    glow: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val club = LocalBlack.current
    val normal = if (!club) color else when (color) {
        C.Surface, C.Surface2 -> Club.panel
        C.Accent -> Club.active
        else -> color
    }
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = normal,
            contentColor = contentColor,
            focusedContainerColor = if (club) Club.active else focusedColor,
            focusedContentColor = if (club) Color.White else focusedContentColor,
            pressedContainerColor = if (club) Club.pink else focusedColor,
            pressedContentColor = if (club) Color.White else focusedContentColor,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = scale),
        border = if (club) ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, if (color == C.Accent) Club.pink else Color(0x30FFB8DB)), shape = shape),
            focusedBorder = Border(BorderStroke(2.dp, Club.line), shape = shape),
        ) else if (border) ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(2.5.dp, borderColor), shape = shape)
        ) else ClickableSurfaceDefaults.border(),
        glow = if (club && !cc.animeon.tv.Perf.lite) ClickableSurfaceDefaults.glow(focusedGlow = Glow(Club.pink, 14.dp))
        else if (glow && !cc.animeon.tv.Perf.lite) ClickableSurfaceDefaults.glow(focusedGlow = Glow(C.Accent.copy(alpha = 0.55f), 14.dp))
        else ClickableSurfaceDefaults.glow(),
        content = content,
    )
}

@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = false,
    compact: Boolean = false,
) {
    val club = LocalBlack.current
    val shape = RoundedCornerShape(50)
    FocusSurface(
        onClick = onClick,
        modifier = modifier,
        shape = shape,
        scale = 1.06f,
        color = if (primary) C.Accent else if (club) Club.panel else Color(0x26FFFFFF),
        focusedColor = if (primary) C.Accent2 else Color.White,
        contentColor = Color.White,
        focusedContentColor = if (primary) Color.White else C.Bg,
        border = false,
        glow = primary,
    ) {
        Row(
            Modifier.padding(horizontal = if (compact) 14.dp else 22.dp, vertical = if (compact) 8.dp else 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(if (compact) 16.dp else 20.dp), tint = LocalContentColor.current)
                if (text.isNotEmpty()) Spacer(Modifier.width(8.dp))
            }
            if (text.isNotEmpty()) Text(text, style = if (compact) T.smallBold.copy(color = LocalContentColor.current) else T.button, color = LocalContentColor.current, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun IconBtn(icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 46.dp) {
    FocusSurface(
        onClick = onClick,
        modifier = modifier.size(size),
        shape = CircleShape,
        scale = 1.1f,
        color = Color(0x26FFFFFF),
        focusedColor = Color.White,
        contentColor = Color.White,
        focusedContentColor = C.Bg,
        border = false,
    ) {
        Icon(icon, null, Modifier.align(Alignment.Center).size(size * 0.5f), tint = LocalContentColor.current)
    }
}

@Composable
fun TvChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val club = LocalBlack.current
    FocusSurface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        scale = 1.05f,
        color = if (selected && club) Club.violet.copy(alpha = .34f) else if (selected) C.Accent.copy(alpha = 0.28f) else C.Surface2,
        focusedColor = Color.White,
        contentColor = if (club) Club.line else if (selected) C.Accent2 else C.Text2,
        focusedContentColor = C.Bg,
        border = false,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(15.dp), tint = LocalContentColor.current)
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = T.smallBold.copy(fontSize = T.bodyBold.fontSize), color = LocalContentColor.current, maxLines = 1)
        }
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, bg: Color = Color(0xCC0B0A10), fg: Color = C.Text, icon: ImageVector? = null, iconTint: Color = fg) {
    Row(
        modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(11.dp), tint = iconTint)
            Spacer(Modifier.width(3.dp))
        }
        Text(text, style = T.smallBold, color = fg, maxLines = 1)
    }
}

@Composable
fun RatingPill(r: Double, modifier: Modifier = Modifier) {
    if (LocalBlack.current) {
        Pill(fmtRating(r), modifier, bg = Color(0xDD130A18), icon = Ic.Star, iconTint = C.Yellow)
        return
    }
    val col = when {
        r >= 7.5 -> C.Green
        r >= 6 -> C.Yellow
        else -> C.Orange
    }
    Pill(fmtRating(r), modifier, icon = Ic.Star, iconTint = col, fg = col)
}

internal val LocalPrivateImages = androidx.compose.runtime.staticCompositionLocalOf<coil.ImageLoader?> { null }

@Composable
fun Img(
    url: String?, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop,
    placeholder: Color = C.Surface2, fallback: String? = null,
) {
    val ctx = LocalContext.current
    val tint = if (LocalBlack.current && placeholder == C.Surface2) Club.tile else placeholder
    var failed by remember(url, fallback) { mutableStateOf(false) }
    val source = if (failed || url.isNullOrBlank()) fallback else url
    AsyncImage(
        imageLoader = LocalPrivateImages.current ?: ctx.imageLoader,
        model = remember(source) { ImageRequest.Builder(ctx).data(source).crossfade(!cc.animeon.tv.Perf.lite).build() },
        onError = { if (!fallback.isNullOrBlank() && fallback != source) failed = true },
        contentDescription = null,
        contentScale = scale,
        placeholder = ColorPainter(tint),
        error = ColorPainter(tint),
        modifier = modifier,
    )
}

// ---------------------------------------------------------------- cards
/** How a list looks on a poster: short name, colour (white text reads on it) and icon. */
class MarkStyle(val label: String, val color: Color, val icon: ImageVector)

private val markStyles = mapOf(
    "watching" to MarkStyle("Смотрю", Color(0xFF15803D), Ic.Play),
    "planned" to MarkStyle("В планах", Color(0xFF2563EB), Ic.Bookmark),
    "completed" to MarkStyle("Просмотрено", Color(0xFF7C3AED), Ic.Check),
    "on_hold" to MarkStyle("Отложено", Color(0xFFB45309), Ic.Pause),
    "dropped" to MarkStyle("Брошено", Color(0xFFDC2626), Ic.Close),
)

fun markStyle(status: String?): MarkStyle? = markStyles[status]

/** The mark of the user's list on a poster. */
@Composable
fun WatchMark(status: String, modifier: Modifier = Modifier) {
    val s = markStyle(status) ?: return
    Row(
        modifier.testTag("mark:$status").clip(RoundedCornerShape(6.dp)).background(s.color)
            .padding(start = 5.dp, end = 7.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(s.icon, null, Modifier.size(11.dp), tint = Color.White)
        Spacer(Modifier.width(3.dp))
        Text(s.label, style = T.smallBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun PosterCard(
    a: Anime,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 132.dp,
    badge: String? = null,
    subtitle: String? = null,
    onLongClick: (() -> Unit)? = null,
    /** the mark of the user's list (off where the whole screen is one list) */
    mark: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    Column(if (width == Dp.Unspecified) modifier.fillMaxWidth() else modifier.width(width)) {
        FocusSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).onFocusChanged { focused = it.isFocused }
                .testTag("card:${a.key}"),
            shape = RoundedCornerShape(10.dp),
            scale = 1.08f,
            glow = true,
            color = C.Surface2,
            focusedColor = C.Surface2,
        ) {
            Img(a.poster, Modifier.fillMaxSize())
            Box(
                Modifier.fillMaxWidth().height(60.dp).align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000))))
            )
            if (a.rating > 0) RatingPill(a.rating, Modifier.align(Alignment.TopStart).padding(6.dp))
            if (badge != null) Pill(badge, Modifier.align(Alignment.TopEnd).padding(6.dp), bg = C.Accent, fg = Color.White)
            val st = if (mark) cc.animeon.tv.data.WatchMarks.status(a) else null
            if (st != null) WatchMark(st, Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            a.title, style = T.bodyBold, color = if (focused) C.Text else C.Text2,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        val sub = subtitle ?: listOfNotNull(
            a.year.takeIf { it > 0 }?.toString(),
            a.kind.takeIf { it.isNotEmpty() }?.let { kindLabel(it) },
        ).joinToString(" · ")
        if (sub.isNotEmpty()) Text(sub, style = T.small, color = if (LocalBlack.current) Club.muted else C.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun WideCard(
    image: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 236.dp,
    progress: Float? = null,
    badge: String? = null,
    watched: Boolean = false,
    current: Boolean = false,
    fallback: String? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Column(if (width == Dp.Unspecified) modifier.fillMaxWidth() else modifier.width(width)) {
        FocusSurface(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).onFocusChanged { focused = it.isFocused },
            shape = RoundedCornerShape(10.dp),
            scale = 1.07f,
            glow = true,
            color = C.Surface2,
            focusedColor = C.Surface2,
        ) {
            Img(image, Modifier.fillMaxSize(), fallback = fallback)
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)), startY = 40f))
            )
            if (badge != null) Pill(badge, Modifier.align(Alignment.TopStart).padding(6.dp), bg = C.Accent, fg = Color.White)
            if (watched) Pill("Просмотрена", Modifier.align(Alignment.TopEnd).padding(6.dp), bg = Color(0xCC065F46), fg = C.Green, icon = Ic.Check)
            if (current) Pill("Сейчас", Modifier.align(Alignment.TopEnd).padding(6.dp), bg = if (LocalBlack.current) Club.active else C.Accent, fg = Color.White, icon = Ic.Play)
            if (focused) Icon(Ic.Play, null, Modifier.align(Alignment.Center).size(38.dp), tint = Color.White)
            if (progress != null && progress > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(C.Accent))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = T.bodyBold, color = if (focused) C.Text else C.Text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotEmpty()) Text(subtitle, style = T.small, color = if (LocalBlack.current) Club.muted else C.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- rows
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, extra: String? = null) {
    Row(modifier.padding(start = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = T.h2)
        if (extra != null) {
            Spacer(Modifier.width(10.dp))
            Text(extra, style = T.small, color = if (LocalBlack.current) Club.muted else C.Text3)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun <T> CardRow(
    title: String,
    items: List<T>,
    modifier: Modifier = Modifier,
    extra: String? = null,
    startPadding: Dp = 48.dp,
    spacing: Dp = 16.dp,
    rowState: LazyListState? = null,
    key: ((T) -> Any)? = null,
    trailing: (@Composable () -> Unit)? = null,
    entryIndex: Int = 0,
    itemContent: @Composable (index: Int, item: T) -> Unit,
) {
    val entryFr = remember { FocusRequester() }
    val listState = rowState ?: rememberLazyListState()
    Column(modifier.fillMaxWidth()) {
        SectionHeader(title, Modifier.padding(start = startPadding), extra)
        ProvideStartAlign(startPadding) {
            LazyRow(
                state = listState,
                // entering the row lands on [entryIndex] - but only while that card is composed: a FocusRequester of a
                // card scrolled out of the row is detached and focusing it throws ("FocusRequester is not initialized")
                modifier = Modifier.fillMaxWidth().focusRestorer {
                    when {
                        FocusMemory.restoring -> FocusRequester.Default
                        listState.layoutInfo.visibleItemsInfo.any { it.index == entryIndex } -> entryFr
                        else -> FocusRequester.Default
                    }
                },
                contentPadding = PaddingValues(start = startPadding, end = 48.dp, top = 6.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                itemsIndexed(items, key = if (key != null) { i, it -> "${key(it)}#$i" } else null) { i, it ->
                    var m: Modifier = Modifier
                    if (i == entryIndex) m = m.focusRequester(entryFr)
                    // the last card must not leak focus to whatever lies to the right (e.g. hero buttons above)
                    if (trailing == null && i == items.lastIndex) m = m.focusProperties { right = FocusRequester.Cancel }
                    if (m === Modifier) itemContent(i, it) else Box(m) { itemContent(i, it) }
                }
                if (trailing != null) item(key = "__trailing") {
                    Box(Modifier.focusProperties { right = FocusRequester.Cancel }) { trailing() }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- states
@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 42.dp) {
    val accent = if (LocalBlack.current) Club.light else C.Accent
    val tr = rememberInfiniteTransition(label = "spin")
    val angle by tr.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "a")
    Canvas(modifier.size(size)) {
        val sw = size.toPx() / 9f
        drawArc(
            color = C.Surface3, startAngle = 0f, sweepAngle = 360f, useCenter = false,
            topLeft = Offset(sw / 2, sw / 2), size = Size(this.size.width - sw, this.size.height - sw), style = Stroke(sw),
        )
        drawArc(
            brush = Brush.sweepGradient(listOf(accent, C.Pink, accent)), startAngle = angle, sweepAngle = 100f, useCenter = false,
            topLeft = Offset(sw / 2, sw / 2), size = Size(this.size.width - sw, this.size.height - sw), style = Stroke(sw, cap = StrokeCap.Round),
        )
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner() }
}

@Composable
fun MessageBox(
    title: String,
    text: String = "",
    modifier: Modifier = Modifier,
    action: String? = null,
    icon: ImageVector = Ic.Info,
    onAction: (() -> Unit)? = null,
) {
    val fr = remember { FocusRequester() }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(420.dp)) {
            Box(
                Modifier.size(64.dp).clip(CircleShape).background((if (LocalBlack.current) Club.pink else C.Accent).copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(30.dp), tint = if (LocalBlack.current) Club.light else C.Accent2) }
            Spacer(Modifier.height(16.dp))
            Text(title, style = T.h2, maxLines = 2)
            if (text.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(text, style = T.body, maxLines = 4)
            }
            if (action != null && onAction != null) {
                Spacer(Modifier.height(20.dp))
                TvButton(action, onAction, Modifier.focusRequester(fr), primary = true)
                LaunchedEffect(Unit) { fr.tryFocus() }
            }
        }
    }
}

// ---------------------------------------------------------------- side panel (options)
/**
 * Right-hand option panel. [selected] = index of the current option: the list starts scrolled to it, so a long
 * list (e.g. 30 voices) composes that option and it can take focus. Focus is trapped inside the panel.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SidePanel(
    title: String,
    onDismiss: () -> Unit,
    width: Dp = 400.dp,
    selected: Int = -1,
    content: LazyListScope.() -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val groupFr = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    // panels opened by a long press of OK: the key is still held when the panel appears, and its
    // release must not "click" the option that just got focus. OK works only after a fresh press.
    var okArmed by remember { mutableStateOf(false) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (selected - 3).coerceAtLeast(0))
    Box(Modifier.fillMaxSize().background(Color(0x99000000))) {
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(width)
                .then(if (LocalBlack.current) Modifier.clubLight() else Modifier.background(Brush.horizontalGradient(listOf(C.Surface, C.Bg2))))
                .padding(top = 36.dp, start = 28.dp, end = 28.dp)
                .focusRequester(groupFr)
                .onFocusChanged { inside = it.hasFocus }
                // LEFT/UP at the edges must not move focus to the screen behind the panel
                .focusProperties { exit = { FocusRequester.Cancel } }
                // Compose turns BACK into a focus "exit", which the trap above cancels (= BACK swallowed):
                // close on key-up here, consuming both events so the screen below never sees this BACK
                .onPreviewKeyEvent { e ->
                    if (e.key == Key.Back) {
                        if (e.type == KeyEventType.KeyUp) onDismiss()
                        true
                    } else if (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter) {
                        when {
                            okArmed -> false
                            e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 -> { okArmed = true; false }
                            else -> true // held-over repeats / release of the press that opened the panel
                        }
                    } else false
                }
                .focusGroup()
        ) {
            Text(title, style = if (LocalBlack.current) Club.heading(T.h2) else T.h2)
            Spacer(Modifier.height(16.dp))
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 36.dp, top = 4.dp, start = 4.dp, end = 4.dp),
                content = content,
            )
        }
    }
    // nothing took focus (no current option / not composed yet): focus the first visible option
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(250)
        if (!inside) {
            groupFr.tryFocus()
            android.util.Log.i("AnimeOnFocus", "panel '$title': fallback focus")
        }
    }
}

@Composable
fun OptionItem(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sub: String? = null,
    requestFocus: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val fr = remember { FocusRequester() }
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().focusRequester(fr),
        shape = RoundedCornerShape(10.dp),
        scale = 1.02f,
        color = if (selected) C.Accent.copy(alpha = 0.18f) else Color.Transparent,
        focusedColor = Color.White,
        contentColor = C.Text,
        focusedContentColor = C.Bg,
        border = false,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(text, style = T.bodyBold, color = LocalContentColor.current, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!sub.isNullOrEmpty()) Text(sub, style = T.small, color = LocalContentColor.current.copy(alpha = 0.7f), maxLines = 1)
            }
            if (selected) Icon(Ic.Check, null, Modifier.size(20.dp), tint = if (LocalContentColor.current == C.Bg) C.AccentDeep else C.Accent2)
        }
    }
    if (requestFocus) LaunchedEffect(Unit) { fr.tryFocus() }
}

@Composable
fun RowScope.MetaDot() {
    Text("  ·  ", style = T.body, color = C.Text3)
}
