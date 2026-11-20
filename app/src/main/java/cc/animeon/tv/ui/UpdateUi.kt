package cc.animeon.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import cc.animeon.tv.BuildConfig
import cc.animeon.tv.update.Updater
import kotlinx.coroutines.delay

/** "A new version is available": download with progress, then the system installer. */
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
    Box(
        Modifier.fillMaxSize().zIndex(25f).background(Color(0xD9000000))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .testTag("update:dialog"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(640.dp).clip(RoundedCornerShape(24.dp)).background(C.Surface)
                .padding(horizontal = 36.dp, vertical = 30.dp),
        ) {
            Text("Доступно обновление ${rel.version}", style = T.h1)
            Spacer(Modifier.height(6.dp))
            Text("Установлена версия ${BuildConfig.VERSION_NAME}", style = T.body)
            if (rel.notes.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    rel.notes, style = T.body.copy(color = C.Text),
                    maxLines = 10, overflow = TextOverflow.Ellipsis,
                )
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
            Spacer(Modifier.height(24.dp))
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
}
