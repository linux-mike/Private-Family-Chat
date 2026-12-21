package app.familychat.core.util

import kotlin.test.Test
import kotlin.test.assertEquals

class FormatTest {
    @Test fun `sizes read the way people say them`() {
        assertEquals("0 B", formatBytes(0)); assertEquals("999 B", formatBytes(999))
        assertEquals("1 KB", formatBytes(1024)); assertEquals("12 KB", formatBytes(12_800)); assertEquals("999 KB", formatBytes(1_023_999))
        assertEquals("1.0 MB", formatBytes(1024 * 1024)); assertEquals("3.4 MB", formatBytes(3_565_158)); assertEquals("100 MB", formatBytes(100L * 1024 * 1024))
        assertEquals("1.5 GB", formatBytes(1_610_612_736)); assertEquals("0 B", formatBytes(-5))
    }

    @Test fun `durations read like a clock`() {
        assertEquals("0:00", formatDuration(0)); assertEquals("0:07", formatDuration(7_400)); assertEquals("0:59", formatDuration(59_999))
        assertEquals("1:00", formatDuration(60_000)); assertEquals("12:05", formatDuration(725_000)); assertEquals("1:02:03", formatDuration(3_723_000))
        assertEquals("0:00", formatDuration(-1))
    }
}
