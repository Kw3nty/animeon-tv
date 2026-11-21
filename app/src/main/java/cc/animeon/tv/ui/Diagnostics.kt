package cc.animeon.tv.ui

import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import cc.animeon.tv.data.DiagCheck
import cc.animeon.tv.data.NetDiag

/**
 * Profile → "Диагностика подключения": step-by-step check with plain-language results. All the steps are on
 * screen from the start: the finished ones with their mark, the current one with a spinner, the rest waiting;
 * the bar at the top shows how far the check is.
 */
@Composable
fun DiagnosticsPanel(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var checks by remember { mutableStateOf<List<DiagCheck>>(emptyList()) }
    var running by remember { mutableStateOf(false) }
    var runs by remember { mutableStateOf(0) }
    LaunchedEffect(runs) {
        running = true
        checks = emptyList()
        try {
            // machine-readable lines for tools/e2e.py (the spinner keeps the UI busy, so it cannot be dumped meanwhile)
            NetDiag.run(ctx) { list ->
                checks = list
                list.firstOrNull { it.state == DiagCheck.RUN }?.let { Log.i("AnimeOnE2E", "diag run ${list.count { c -> c.done }}/${list.size} ${it.title}") }
            }
        } finally {
            running = false
            val l = checks
            Log.i(
                "AnimeOnE2E",
                "diag done total=${l.size} ok=${l.count { it.state == DiagCheck.OK }} warn=${l.count { it.state == DiagCheck.WARN }} " +
                    "fail=${l.count { it.state == DiagCheck.FAIL }} info=${l.count { it.state == DiagCheck.INFO }} " +
                    "pending=${l.count { !it.done }}",
            )
        }
    }
    val done = checks.count { it.done }
    val fails = checks.count { it.state == DiagCheck.FAIL }
    val warns = checks.count { it.state == DiagCheck.WARN }
    SidePanel("Диагностика подключения", onDismiss, width = 600.dp) {
        item(key = "head") {
            val now = checks.firstOrNull { it.state == DiagCheck.RUN }?.title
            DiagHeader(
                running = running,
                title = if (running) "Проверка… $done из ${checks.size.coerceAtLeast(1)}" else "Проверить снова",
                sub = when {
                    running -> if (now != null) "Сейчас: $now" else "Проверяем сеть, сервер, каталог, плееры и аккаунт…"
                    fails > 0 -> "Найдены проблемы: $fails. Подсказки — ниже."
                    warns > 0 -> "Работает, но есть замечания: $warns"
                    else -> "Всё в порядке"
                },
                progress = if (checks.isEmpty()) 0f else done.toFloat() / checks.size,
                color = when {
                    running -> null
                    fails > 0 -> C.Red
                    warns > 0 -> C.Yellow
                    else -> C.Green
                },
                onClick = { if (!running) runs++ },
            )
        }
        items(checks, key = { it.title }) { c -> DiagRow(c) }
    }
}

/** "Check again" button with the progress of the running check: a spinner, "3 из 7" and a bar. */
@Composable
private fun DiagHeader(running: Boolean, title: String, sub: String, progress: Float, color: Color?, onClick: () -> Unit) {
    val fr = remember { FocusRequester() }
    val shown by animateFloatAsState(progress.coerceIn(0f, 1f), tween(300), label = "diag")
    FocusSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().focusRequester(fr).testTag("diag:rerun"),
        shape = RoundedCornerShape(10.dp), scale = 1.02f,
        color = C.Surface2, focusedColor = Color.White, contentColor = C.Text, focusedContentColor = C.Bg, border = false,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                    if (running) Spinner(size = 24.dp)
                    else Icon(Ic.Refresh, null, Modifier.size(22.dp), tint = LocalContentColor.current)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = T.bodyBold, color = LocalContentColor.current, maxLines = 1, modifier = Modifier.testTag("diag:title"))
                    Text(sub, style = T.small, color = LocalContentColor.current.copy(alpha = 0.7f), maxLines = 1)
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
                    .background(LocalContentColor.current.copy(alpha = 0.16f)).testTag("diag:bar"),
            ) {
                Box(
                    Modifier.fillMaxHeight().fillMaxWidth(shown).clip(RoundedCornerShape(3.dp))
                        .background(if (color != null) SolidColor(color) else Brush.horizontalGradient(listOf(C.AccentDeep, C.Accent2, C.Pink))),
                )
            }
        }
    }
    LaunchedEffect(Unit) { fr.tryFocus() }
}

@Composable
private fun DiagRow(c: DiagCheck) {
    val (icon, color) = when (c.state) {
        DiagCheck.OK -> Ic.OkCircle to C.Green
        DiagCheck.WARN -> Ic.Warn to C.Yellow
        DiagCheck.FAIL -> Ic.ErrorCircle to C.Red
        else -> Ic.Info to C.Accent2
    }
    val waiting = c.state == DiagCheck.WAIT
    // focusable so the remote can scroll through long results
    FocusSurface(
        onClick = {}, modifier = Modifier.fillMaxWidth().testTag("diag:row"), shape = RoundedCornerShape(10.dp), scale = 1.01f,
        color = Color.Transparent, focusedColor = C.Surface2, border = false,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                when (c.state) {
                    DiagCheck.RUN -> Spinner(size = 22.dp)
                    // waiting for its turn: an empty ring where the mark will be
                    DiagCheck.WAIT -> Box(Modifier.size(16.dp).border(2.dp, C.Text3.copy(alpha = 0.7f), CircleShape))
                    else -> Box(
                        Modifier.size(30.dp).clip(CircleShape).background(color.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(icon, null, Modifier.size(18.dp), tint = color) }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(top = if (c.detail.isEmpty()) 6.dp else 0.dp)) {
                Text(c.title, style = T.bodyBold, color = if (waiting) C.Text3 else C.Text)
                if (c.detail.isNotEmpty()) Text(c.detail, style = T.small, color = C.Text2, maxLines = 4)
            }
        }
    }
}
