package app.familychat.core.media

import app.familychat.protocol.MAX_WAVEFORM_BYTES
import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import kotlin.math.pow

/**
 * The shape of a voice message's sound: a short row of bars, measured while recording and sent along, so that the
 * other phone can draw it before a single byte of sound is there.
 */
object Waveform {
    /** How many bars travel with a message. */
    const val BARS = 64

    /**
     * [peaks]: the loudest moment of each short stretch of the recording, in any unit that grows with loudness.
     * Gives [bars] bytes, 0 (silent) to 255 (the loudest stretch of this recording).
     */
    fun fromPeaks(peaks: IntArray, bars: Int = BARS): ByteArray {
        val out = ByteArray(bars)
        if (peaks.isEmpty() || bars == 0) return out
        val loudest = peaks.max()
        if (loudest <= 0) return out
        for (i in 0 until bars) {
            // The stretch of the recording this bar stands for; at least one reading, so a short recording is stretched.
            val from = (i.toLong() * peaks.size / bars).toInt()
            val to = (((i + 1).toLong() * peaks.size + bars - 1) / bars).toInt().coerceIn(from + 1, peaks.size)
            var peak = 0
            for (k in from until to) if (peaks[k] > peak) peak = peaks[k]
            // Speech is mostly far below its loudest moment: the curve lifts the quiet parts so that they can be seen.
            out[i] = ((peak.toDouble() / loudest).pow(0.6) * 255).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    fun encode(bars: ByteArray): String = bars.b64()

    /** The bars written in [text], or null if it holds none. */
    fun decode(text: String?): ByteArray? {
        if (text.isNullOrEmpty()) return null
        val bytes = try { text.unb64() } catch (e: IllegalArgumentException) { return null }
        return bytes.takeIf { it.isNotEmpty() && it.size <= MAX_WAVEFORM_BYTES }
    }

    /**
     * [count] heights, 0 to 1, for drawing [wave] at whatever width there is. Without bars: an even low line.
     */
    fun heights(wave: ByteArray?, count: Int): FloatArray {
        if (count <= 0) return FloatArray(0)
        if (wave == null || wave.isEmpty()) return FloatArray(count) { FLAT }
        return FloatArray(count) { i ->
            val from = (i.toLong() * wave.size / count).toInt()
            val to = (((i + 1).toLong() * wave.size + count - 1) / count).toInt().coerceIn(from + 1, wave.size)
            var peak = 0
            for (k in from until to) { val v = wave[k].toInt() and 0xFF; if (v > peak) peak = v }
            peak / 255f
        }
    }

    private const val FLAT = 0.15f
}
