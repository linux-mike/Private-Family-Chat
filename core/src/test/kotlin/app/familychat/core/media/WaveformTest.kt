package app.familychat.core.media

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WaveformTest {
    private fun ByteArray.levels() = map { it.toInt() and 0xFF }

    @Test fun `a recording becomes a fixed number of bars, the loudest as high as it goes`() {
        val peaks = IntArray(1000) { if (it in 400..599) 20_000 else 2_000 }
        val bars = Waveform.fromPeaks(peaks).levels()
        assertEquals(Waveform.BARS, bars.size)
        assertEquals(255, bars.max())
        assertTrue(bars[Waveform.BARS / 2] > bars[2] * 2, "loud in the middle, quiet at the ends: $bars")
        assertTrue(bars[2] > 0, "quiet is not nothing")
    }

    @Test fun `a short recording is stretched over all bars`() {
        val bars = Waveform.fromPeaks(intArrayOf(100, 30_000, 100)).levels()
        assertEquals(Waveform.BARS, bars.size)
        assertEquals(255, bars[Waveform.BARS / 2])
        assertTrue(bars.first() < 255 && bars.last() < 255)
    }

    @Test fun `silence and nothing at all give flat bars and no trouble`() {
        assertTrue(Waveform.fromPeaks(IntArray(500)).levels().all { it == 0 })
        assertTrue(Waveform.fromPeaks(IntArray(0)).levels().all { it == 0 })
        assertEquals(Waveform.BARS, Waveform.fromPeaks(IntArray(0)).size)
        assertTrue(Waveform.fromPeaks(intArrayOf(-5, -900)).levels().all { it == 0 }, "a broken reading counts as silence")
    }

    @Test fun `bars are written as text and read back`() {
        val bars = Waveform.fromPeaks(IntArray(300) { it * 100 })
        assertContentEquals(bars, Waveform.decode(Waveform.encode(bars)))
        assertNull(Waveform.decode(null)); assertNull(Waveform.decode("")); assertNull(Waveform.decode("no base64 ***"))
        assertNull(Waveform.decode(Waveform.encode(ByteArray(5000))), "far too long to be bars")
    }

    @Test fun `bars are drawn at whatever number fits the bubble`() {
        val wave = ByteArray(64) { if (it < 32) 255.toByte() else 51 }
        val few = Waveform.heights(wave, 16)
        assertEquals(16, few.size)
        assertEquals(1f, few.first()); assertEquals(0.2f, few.last(), 0.01f)
        val many = Waveform.heights(wave, 200)
        assertEquals(200, many.size)
        assertEquals(1f, many[10]); assertEquals(0.2f, many[190], 0.01f)
        // Nothing known about the sound: an even low line, so that there is still something to see and to drag.
        val none = Waveform.heights(null, 30)
        assertEquals(30, none.size)
        assertTrue(none.all { it == none[0] && it > 0f && it < 0.5f })
        assertEquals(0, Waveform.heights(wave, 0).size)
    }
}
