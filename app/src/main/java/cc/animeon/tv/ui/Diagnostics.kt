package cc.animeon.tv.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import cc.animeon.tv.data.DiagCheck
import cc.animeon.tv.data.NetDiag
import kotlinx.coroutines.launch

/** Profile → "Диагностика подключения": step-by-step check with plain-language results. */
@Composable
fun DiagnosticsPanel(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checks by remember { mutableStateOf<List<DiagCheck>>(emptyList()) }
    var running by remember { mutableStateOf(false) }
    var runs by remember { mutableStateOf(0) }
    LaunchedEffect(runs) {
        running = true
        checks = emptyList()
        try { NetDiag.run(ctx) { checks = it } } finally { running = false }
    }
    SidePanel("Диагностика подключения", onDismiss, width = 600.dp) {
        item {
            val fails = checks.count { it.state == DiagCheck.FAIL }
            val warns = checks.count { it.state == DiagCheck.WARN }
            val sub = when {
                running -> "Проверяем сеть, сервер, каталог и аккаунт…"
                fails > 0 -> "Найдены проблемы: $fails. Подсказки — ниже."
                warns > 0 -> "Работает, но есть замечания: $warns"
                else -> "Всё в порядке"
            }
            OptionItem(if (running) "Проверка…" else "Проверить снова", false, { if (!running) runs++ },
                Modifier.testTag("diag:rerun"), sub = sub, requestFocus = true)
        }
        items(checks) { c -> DiagRow(c) }
    }
}

@Composable
private fun DiagRow(c: DiagCheck) {
    val (mark, color) = when (c.state) {
        DiagCheck.OK -> "✓" to C.Green
        DiagCheck.WARN -> "!" to C.Yellow
        else -> "✕" to C.Red
    }
    // focusable so the remote can scroll through long results
    FocusSurface(
        onClick = {}, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), scale = 1.01f,
        color = Color.Transparent, focusedColor = C.Surface2, border = false,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
            Text(mark, style = T.h2, color = color, modifier = Modifier.width(28.dp))
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(c.title, style = T.bodyBold, color = C.Text)
                Text(c.detail, style = T.small, color = C.Text2, maxLines = 4)
            }
        }
    }
}
