package cc.animeon.tv.player

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PlaybackTest {
    @Test fun russianForcedOnly() {
        assertTrue(russianSigns("ru-RU", null, true))
        assertTrue(russianSigns("rus", "Signs & Songs", false))
        assertTrue(russianSigns("und", "Русские (Forced)", false))
        assertTrue(russianSigns(null, "Форсированные", false))
        assertTrue(russianSigns("ru", "Надписи", false))
        assertFalse(russianSigns("ru", "Русские", false))
        assertFalse(russianSigns("en", "Forced", true))
        assertFalse(russianSigns("und", "Signs", false))
        assertFalse(russianSigns("ru", "Full + Signs", false))
        assertFalse(russianSigns("ja", "Надписи", true))
    }

    private fun PcmCompressor.runPcm(vararg samples: Int): List<Int> {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        val output = ByteBuffer.allocateDirect(input.capacity()).order(ByteOrder.nativeOrder())
        samples.forEach { input.putShort(it.toShort()) }
        input.flip()
        process(input, output)
        assertFalse(input.hasRemaining())
        assertEquals(input.capacity(), output.position())
        output.flip()
        return List(samples.size) { output.short.toInt() }
    }

    @Test fun stereoGainIsLinkedAndCatchesTheFirstPeak() {
        val drc = PcmCompressor(48000, 2)
        assertEquals(listOf(0, 0, -5000, 5000), drc.runPcm(0, 0, -5000, 5000))
        val out = drc.runPcm(-32768, 16384)
        assertEquals(-12542, out[0])
        assertEquals(6271, out[1])
        assertTrue(drc.runPcm(5000, 0).first() in 1900..2000)
    }

    @Test fun compressorReleasesBetweenBursts() {
        val drc = PcmCompressor(8000, 1)
        assertTrue(drc.runPcm(32767).single() < 13000)
        assertTrue(drc.runPcm(*IntArray(8000) { 4000 }).last() in 3900..4000)
    }
}
