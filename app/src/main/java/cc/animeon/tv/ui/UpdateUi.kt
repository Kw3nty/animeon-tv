package cc.animeon.tv.ui

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import cc.animeon.tv.BuildConfig
import cc.animeon.tv.update.Updater
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A line of the release notes: plain text, a list item or the heading of a list. */
private class NoteLine(val text: String, val bullet: Boolean, val heading: Boolean)

private fun noteLines(notes: String): List<NoteLine> {
    val ls = notes.lines().map { it.trim() }.filter { it.isNotEmpty() }
    return ls.mapIndexed { i, l ->
        if (l.startsWith("• ")) NoteLine(l.removePrefix("• ").trim(), bullet = true, heading = false)
        // "Добавлено" / "Изменено": a line right above a list
        else NoteLine(l, bullet = false, heading = ls.getOrNull(i + 1)?.startsWith("• ") == true)
    }
}

/** "A new version is available": what changed, download with progress, then the system installer. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun UpdateDialog(onClose: () -> Unit) {
    val rel = Updater.available ?: return
    val ctx = LocalContext.current
    val progress = Updater.progress
    val ready = Updater.ready
    val downloading = progress != null
    fun later() {
        Updater.dismiss()
        onClose()
    }
    BackHandler(onBack = { if (downloading) Updater.cancelDownload() else later() })
    val fr = remember { FocusRequester() }
    val stage = when {
        downloading -> 1
        ready != null -> 2
        else -> 0
    }
    val notes = remember(rel.notes) { noteLines(rel.notes) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 110.dp.toPx() }
    // the list of changes is longer than the window (maxValue is Int.MAX_VALUE until the first layout)
    val scrollable = scroll.maxValue in 1 until Int.MAX_VALUE
    Box(
        Modifier.fillMaxSize().zIndex(25f).background(Color(0xD9000000))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            // the buttons are one row, so up / down are free: they scroll the list of changes while the focus stays on the buttons
            .onPreviewKeyEvent { e ->
                val dir = when (e.key) {
                    Key.DirectionDown -> 1
                    Key.DirectionUp -> -1
                    else -> 0
                }
                if (dir == 0 || !scrollable) false
                else {
                    if (e.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(dir * step) }
                    true
                }
            }
            .padding(vertical = 22.dp)
            .testTag("update:dialog"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(720.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface)
                .padding(horizontal = 36.dp, vertical = 26.dp),
        ) {
            Text("Доступно обновление ${rel.version}", style = T.h1)
            Spacer(Modifier.height(6.dp))
            Text("Установлена версия ${BuildConfig.VERSION_NAME}", style = T.body)
            if (notes.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                // takes the height that is left in the window: the title, the progress and the buttons always stay on screen
                Box(
                    Modifier.weight(1f, fill = false).fillMaxWidth().drawWithContent {
                        drawContent()
                        if (scrollable) {
                            val w = 4.dp.toPx()
                            val r = CornerRadius(w / 2)
                            val thumb = (size.height * size.height / (size.height + scroll.maxValue)).coerceAtLeast(24.dp.toPx())
                            val y = (size.height - thumb) * scroll.value / scroll.maxValue
                            drawRoundRect(C.Surface3, Offset(size.width - w, 0f), Size(w, size.height), r)
                            drawRoundRect(C.Accent2, Offset(size.width - w, y), Size(w, thumb), r)
                        }
                    },
                ) {
                    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(end = 18.dp).testTag("update:notes")) {
                        notes.forEachIndexed { i, n ->
                            when {
                                n.heading -> Text(
                                    n.text, style = T.bodyBold,
                                    modifier = Modifier.padding(top = if (i == 0) 0.dp else 10.dp, bottom = 4.dp),
                                )
                                n.bullet -> Row(Modifier.padding(bottom = 4.dp)) {
                                    Text("•", style = T.body.copy(color = C.Accent2), modifier = Modifier.width(14.dp))
                                    Text(n.text, style = T.body.copy(color = C.Text))
                                }
                                else -> Text(n.text, style = T.body.copy(color = C.Text), modifier = Modifier.padding(bottom = 4.dp))
                            }
                        }
                    }
                }
                if (scrollable) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            scroll.value == 0 -> "▼ — листать список изменений"
                            scroll.value >= scroll.maxValue -> "▲ — к началу списка"
                            else -> "▲ ▼ — листать список изменений"
                        },
                        style = T.small.copy(color = C.Text3), modifier = Modifier.testTag("update:hint"),
                    )
                }
            }
            Updater.error?.let {
                Spacer(Modifier.height(14.dp))
                Text(it, style = T.bodyBold.copy(color = C.Red))
            }
            if (downloading) {
                Spacer(Modifier.height(20.dp))
                val p = progress ?: -1f
                Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(C.Surface3)) {
                    Box(
                        Modifier.fillMaxHeight().fillMaxWidth(if (p < 0f) 0.08f else p.coerceAtLeast(0.02f))
                            .clip(RoundedCornerShape(50)).background(C.accentBrush)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(if (p < 0f) "Скачивание…" else "Скачивание… ${(p * 100).toInt()}%", style = T.small)
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                when (stage) {
                    1 -> TvButton("Отмена", { Updater.cancelDownload() }, Modifier.focusRequester(fr).testTag("update:cancel"), icon = Ic.Close)
                    2 -> {
                        TvButton("Установить", { Updater.install(ctx) }, Modifier.focusRequester(fr).testTag("update:install"), icon = Ic.Check, primary = true)
                        TvButton("Позже", { later() }, Modifier.testTag("update:later"))
                    }
                    else -> {
                        TvButton(
                            if (Updater.error != null) "Повторить" else "Обновить", { Updater.startDownload(ctx) },
                            Modifier.focusRequester(fr).testTag("update:go"), icon = Ic.ArrowUp, primary = true,
                        )
                        TvButton("Позже", { later() }, Modifier.testTag("update:later"))
                        TvButton("Пропустить версию", { Updater.skipCurrent(); onClose() }, Modifier.testTag("update:skip"))
                    }
                }
            }
        }
    }
    LaunchedEffect(stage) { delay(60); fr.tryFocus() }
    // for tools/e2e.py: where the list of changes stands once it stops moving
    LaunchedEffect(scroll.isScrollInProgress, scroll.maxValue) {
        if (!scroll.isScrollInProgress && scroll.maxValue != Int.MAX_VALUE) Log.i("AnimeOnE2E", "update notes scroll=${scroll.value}/${scroll.maxValue}")
    }
}
