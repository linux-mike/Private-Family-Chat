package app.familychat.core.media

import kotlin.test.Test
import kotlin.test.assertEquals

class SendQualityTest {
    @Test fun `photos are sent smaller by default and larger in HD`() {
        assertEquals(1600, SendQuality.STANDARD.photoSide); assertEquals(3200, SendQuality.HD.photoSide)
        assert(SendQuality.HD.jpegQuality > SendQuality.STANDARD.jpegQuality)
    }

    @Test fun `a video is made smaller only when it is larger or heavier than its quality allows`() {
        // a phone's full-HD recording, by default: down to 720p at a modest rate
        assertEquals(VideoPlan(convert = true, shortSide = 720, bitrate = 1_500_000), videoPlan(1920, 1080, 8_000_000, SendQuality.STANDARD))
        // already small and light: sent as it is
        assertEquals(VideoPlan(convert = false, shortSide = null, bitrate = 1_500_000), videoPlan(640, 360, 1_000_000, SendQuality.STANDARD))
        // small picture but heavy: converted without changing its size
        assertEquals(VideoPlan(convert = true, shortSide = null, bitrate = 1_500_000), videoPlan(640, 360, 6_000_000, SendQuality.STANDARD))
        // nothing known about how heavy it is: converted, to be safe
        assertEquals(VideoPlan(convert = true, shortSide = null, bitrate = 1_500_000), videoPlan(640, 360, null, SendQuality.STANDARD))
    }

    @Test fun `in HD a video keeps full-HD size and a higher rate`() {
        assertEquals(VideoPlan(convert = true, shortSide = null, bitrate = 4_000_000), videoPlan(1920, 1080, 12_000_000, SendQuality.HD))
        assertEquals(VideoPlan(convert = true, shortSide = 1080, bitrate = 4_000_000), videoPlan(3840, 2160, 40_000_000, SendQuality.HD))
        assertEquals(VideoPlan(convert = false, shortSide = null, bitrate = 4_000_000), videoPlan(1080, 1920, 5_000_000, SendQuality.HD))
        // a video that standard would shrink is offered HD; one that is small anyway gains nothing from it
        assertEquals(true, hdMatters(1920, 1080)); assertEquals(false, hdMatters(1280, 720)); assertEquals(false, hdMatters(640, 360))
        assertEquals(true, hdMatters(4000, 3000, photo = true)); assertEquals(false, hdMatters(1600, 1200, photo = true))
    }
}

class HdFitsTest {
    private val limit = 100L * 1024 * 1024

    @kotlin.test.Test fun `HD is kept only for a video that will fit into one file`() {
        kotlin.test.assertEquals(SendQuality.HD, qualityThatFits(SendQuality.HD, durationMs = 60_000, maxBytes = limit))
        kotlin.test.assertEquals(SendQuality.HD, qualityThatFits(SendQuality.HD, durationMs = 150_000, maxBytes = limit))
        // three minutes in HD come too close to the limit, five would be converted for minutes and then refused
        kotlin.test.assertEquals(SendQuality.STANDARD, qualityThatFits(SendQuality.HD, durationMs = 180_000, maxBytes = limit))
        kotlin.test.assertEquals(SendQuality.STANDARD, qualityThatFits(SendQuality.HD, durationMs = 300_000, maxBytes = limit))
        kotlin.test.assertEquals(SendQuality.HD, qualityThatFits(SendQuality.HD, durationMs = null, maxBytes = limit), "length unknown: as asked")
        kotlin.test.assertEquals(SendQuality.STANDARD, qualityThatFits(SendQuality.STANDARD, durationMs = 3_600_000, maxBytes = limit))
    }
}
