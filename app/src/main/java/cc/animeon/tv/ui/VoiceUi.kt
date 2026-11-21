package cc.animeon.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import cc.animeon.tv.data.FavVoices
import cc.animeon.tv.data.Session
import cc.animeon.tv.data.Voice
import kotlinx.coroutines.launch

private val Gold = Color(0xFFFBBF24)

/** Line at the top of a voice panel explaining the favourites. */
@Composable
fun FavVoicesHint() {
    if (!Session.loggedIn) {
        Text(
            "Без входа видео идёт через плеер Kodik. Озвучки с пометкой «нужен вход» есть только в плеере AnimeOn",
            style = T.small, color = C.Text2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp),
        )
        return
    }
    val n = FavVoices.list.size
    Text(
        if (n > 0) "Любимые: $n из ${FavVoices.limit} — включается первая, у которой есть серия. ☆ справа — добавить или убрать, ↑ — сделать первой"
        else "☆ справа от озвучки — добавить в любимые: плеер будет включать их первыми",
        style = T.small, color = C.Text2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp),
    )
}

/** A voice option with the favourite star (and "make first" for favourites) to the right of it. */
@Composable
fun VoiceOptionRow(
    v: Voice,
    selected: Boolean,
    sub: String,
    onClick: () -> Unit,
    onMessage: (String) -> Unit,
    requestFocus: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val fi = FavVoices.index(v.name)
    val starFr = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    fun run(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                onMessage(block())
            } finally {
                busy = false
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        OptionItem(
            v.label, selected, onClick, modifier.weight(1f), sub = sub, requestFocus = requestFocus,
            leading = if (fi >= 0) ({ FavBadge(fi + 1) }) else null,
        )
        if (Session.loggedIn) {
            if (fi > 0) SquareIconButton(Ic.ArrowUp, "Сделать первой", null, Modifier.testTag("fav:up:" + v.name)) {
                starFr.tryFocus() // this button disappears once the voice is first
                run { FavVoices.makeFirst(v.name) }
            }
            SquareIconButton(
                if (fi >= 0) Ic.Star else Ic.StarOutline, if (fi >= 0) "Убрать из любимых" else "В любимые",
                if (fi >= 0) Gold else null, Modifier.focusRequester(starFr).testTag("fav:" + v.name),
            ) { run { FavVoices.toggle(v.name) } }
        }
    }
}

@Composable
private fun FavBadge(n: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Ic.Star, null, Modifier.size(18.dp), tint = Gold)
        Spacer(Modifier.width(6.dp))
        Box(Modifier.clip(RoundedCornerShape(6.dp)).background(C.Accent.copy(alpha = 0.35f)).padding(horizontal = 7.dp, vertical = 1.dp)) {
            Text("$n", style = T.small, color = LocalContentColor.current)
        }
    }
}

@Composable
private fun SquareIconButton(icon: ImageVector, desc: String, tint: Color?, modifier: Modifier, onClick: () -> Unit) {
    FocusSurface(
        onClick, modifier.size(48.dp), shape = RoundedCornerShape(10.dp), scale = 1.08f,
        color = Color.Transparent, focusedColor = Color.White, contentColor = C.Text2, focusedContentColor = C.Bg, border = false,
    ) {
        Icon(icon, desc, Modifier.size(22.dp).align(Alignment.Center), tint = tint ?: LocalContentColor.current)
    }
}
