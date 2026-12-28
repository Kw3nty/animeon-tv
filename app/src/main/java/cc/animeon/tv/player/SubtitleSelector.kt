package cc.animeon.tv.player

import android.content.Context
import android.util.Pair
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import cc.animeon.tv.data.Prefs

private val ruLabel = Regex("""\b(ru|rus|russian|рус|русск\p{L}*)\b""")
private val ruSigns = Regex("""\b(форс(?:ы|ированн\p{L}*)?|надписи|вывески)\b""")
private val signs = Regex("""\b(forced|signs?)\b""")
private val fullText = Regex("""\b(full|sdh|dialogue|полн\p{L}*|диалоги|не форс\p{L}*)\b""")

internal fun russianSigns(language: String?, label: String?, forced: Boolean): Boolean {
    val name = label.orEmpty().lowercase().replace('_', ' ')
    val russian = when (language.orEmpty().lowercase().substringBefore('-').substringBefore('_')) {
        "ru", "rus" -> true
        "", "und" -> ruLabel.containsMatchIn(name) || ruSigns.containsMatchIn(name)
        else -> false
    }
    return russian && !fullText.containsMatchIn(name) &&
        (forced || ruSigns.containsMatchIn(name) || signs.containsMatchIn(name))
}

internal fun Format.isRussianSigns() = russianSigns(language, label, selectionFlags and C.SELECTION_FLAG_FORCED != 0)

/** Filter before the renderer sees cues. Media3's language preference alone allows a full/default track. */
internal class SubtitleSelector(context: Context, private val mode: String = Prefs.subtitles) : DefaultTrackSelector(context) {
    init {
        setParameters(buildUponParameters()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, mode.isEmpty())
            .setPreferredTextLanguage(mode.takeIf { it == "ru" || it == "en" }))
    }

    override fun selectTextTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        params: Parameters,
        selectedAudioLanguage: String?,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        if (mode != Prefs.RU_FORCED) return super.selectTextTrack(mappedTrackInfo, rendererFormatSupports, params, selectedAudioLanguage)
        // Explicit track overrides from the player menu are applied by Media3 after this automatic selection.
        for (renderer in 0 until mappedTrackInfo.rendererCount) {
            if (mappedTrackInfo.getRendererType(renderer) != C.TRACK_TYPE_TEXT) continue
            val groups = mappedTrackInfo.getTrackGroups(renderer)
            for (g in 0 until groups.length) {
                val group = groups[g]
                for (i in 0 until group.length) {
                    if (mappedTrackInfo.getTrackSupport(renderer, g, i) == C.FORMAT_HANDLED && group.getFormat(i).isRussianSigns()) {
                        return Pair(ExoTrackSelection.Definition(group, i), renderer)
                    }
                }
            }
        }
        return null
    }
}
