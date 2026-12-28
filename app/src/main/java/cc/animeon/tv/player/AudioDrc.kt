package cc.animeon.tv.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import cc.animeon.tv.data.Prefs
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp

/** Peak compressor: 4:1 above -15 dBFS. Link channels so a loud effect cannot shift the stereo image. */
internal class PcmCompressor(sampleRate: Int, private val channels: Int) {
    private val release = (1 - exp(-1.0 / (sampleRate * 0.25))).toFloat()
    private var gain = 1f

    fun process(input: ByteBuffer, out: ByteBuffer) {
        val frameBytes = channels * 2
        while (input.remaining() >= frameBytes) {
            var peak = 0
            for (ch in 0 until channels) {
                peak = maxOf(peak, abs(input.getShort(input.position() + ch * 2).toInt()))
            }
            // Instant attack catches even the first transient. Return to unity gradually without boosting silence.
            val target = if (peak <= 5800) 1f else 0.25f + 4350f / peak
            gain = if (target < gain) target else gain + (target - gain) * release
            for (ch in 0 until channels) out.putShort((input.short * gain).toInt().toShort())
        }
    }
}

private class DrcProcessor : BaseAudioProcessor() {
    private var compressor: PcmCompressor? = null

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun onFlush() {
        compressor = if (isActive) PcmCompressor(inputAudioFormat.sampleRate, inputAudioFormat.channelCount) else null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val output = replaceOutputBuffer(inputBuffer.remaining())
        checkNotNull(compressor).process(inputBuffer, output)
        output.flip()
    }
}

internal fun playbackRenderers(context: Context): DefaultRenderersFactory {
    if (!Prefs.audioDrc) return DefaultRenderersFactory(context)
    return object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
            val sink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(DrcProcessor()))
                .build()
            // Encoded HDMI passthrough and audio offload skip PCM processors. Require decoding in DRC mode.
            return object : ForwardingAudioSink(sink) {
                override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)
                override fun getFormatSupport(format: Format) = if (format.sampleMimeType == MimeTypes.AUDIO_RAW) {
                    super.getFormatSupport(format)
                } else AudioSink.SINK_FORMAT_UNSUPPORTED
                override fun getFormatOffloadSupport(format: Format) = AudioOffloadSupport.DEFAULT_UNSUPPORTED
            }
        }
    }
}
