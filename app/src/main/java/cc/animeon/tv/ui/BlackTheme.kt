package cc.animeon.tv.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import cc.animeon.tv.Perf
import cc.animeon.tv.R

internal val LocalBlack = staticCompositionLocalOf { false }

internal object Club {
    val ink = Color(0xFF0B080E)
    val panel = Color(0xFF1D111F)
    val tile = Color(0xFF301A2D)
    val active = Color(0xFF501434)
    val pink = Color(0xFFFF328F)
    val light = Color(0xFFFFBFDC)
    val line = Color(0xFFFFE0F2)
    val violet = Color(0xFF8951FF)
    val muted = Color(0xFFD0BACB)
    val seek = Brush.horizontalGradient(listOf(violet, pink, light))
    val rim = Brush.linearGradient(listOf(violet, light, pink))
    fun heading(style: TextStyle) = style.copy(color = Color(0xFFFFF3FA),
        shadow = if (Perf.lite) null else Shadow(pink.copy(alpha = .64f), Offset.Zero, 12f))
}

@Composable
internal fun BlackTheme(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalBlack provides true, content = content)

/** Static light on the background, independent of the dimensions and focus of the controls. */
internal fun Modifier.clubLight() = drawWithCache {
    val magenta = Brush.radialGradient(listOf(Color(0xFF64203F), Color(0x00400928)),
        Offset(size.width * .87f, size.height * .20f), size.maxDimension * .68f)
    val violet = Brush.radialGradient(listOf(Color(0xFF492347), Color(0x00382560)),
        Offset(size.width * .10f, size.height * .39f), size.maxDimension * .46f)
    val fade = Brush.verticalGradient(listOf(Color.Transparent, Club.ink), startY = size.height * .40f)
    onDrawBehind {
        drawRect(Club.ink)
        if (!Perf.lite) drawRect(violet)
        drawRect(magenta)
        drawRect(fade)
    }
}

@Composable
internal fun ClubWordmark() {
    Box(contentAlignment = Alignment.CenterStart) {
        Image(painterResource(R.drawable.neon_cat_lit), null, Modifier.offset(x = (-34).dp).size(30.dp)
            .background(Brush.radialGradient(listOf(Club.pink.copy(alpha = .4f), Color.Transparent))))
        Text("AnimeOn", style = Club.heading(T.h2))
    }
}

@Composable
internal fun ClubBadge() {
    Pill("BLACK  18+", Modifier.border(1.dp, Club.rim, RoundedCornerShape(6.dp)), bg = Club.active, fg = Club.line)
}
