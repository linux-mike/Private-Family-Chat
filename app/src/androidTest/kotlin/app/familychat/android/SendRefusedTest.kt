package app.familychat.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A send the engine refuses (the group is gone, or this person is no longer in it) must not take the app down. */
class SendRefusedTest {
    @Test fun aRefusedSendIsCleanedUpAndReportedNotThrown() = runBlocking {
        var cleaned = 0
        assertFalse(sendOrRefuse({ cleaned++ }) { throw IllegalStateException("you are not in this group") })
        assertEquals(1, cleaned)
    }

    @Test fun aSendThatWorksIsLeftAlone() = runBlocking {
        var cleaned = 0
        assertTrue(sendOrRefuse({ cleaned++ }) { })
        assertEquals(0, cleaned)
    }

    @Test fun cancellationAndOtherFailuresStillGetThrough() {
        assertThrows(CancellationException::class.java) { runBlocking { sendOrRefuse { throw CancellationException("stopped") } } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { sendOrRefuse { throw IllegalArgumentException("too large") } } }
    }
}
