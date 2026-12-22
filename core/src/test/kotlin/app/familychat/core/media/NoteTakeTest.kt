package app.familychat.core.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A round video note, from the press on the button to its file. */
class NoteTakeTest {
    private val idle = NoteTake()
    private val recording = idle.pressed().held()

    @Test fun `the camera comes on only once the press is clearly a hold`() {
        assertFalse(idle.pressed().camera)
        assertTrue(idle.pressed().showing)
        assertTrue(recording.camera)
        assertTrue(recording.showing)
    }

    @Test fun `let go and the note is sent once the camera hands over the file`() {
        val (closing, now) = recording.released(send = true)
        assertEquals(NoteEnd.NONE, now)
        assertFalse(closing.camera); assertFalse(closing.showing); assertTrue(closing.busy)
        assertEquals(NoteTake() to NoteEnd.SEND, closing.ended(hasFile = true))
    }

    @Test fun `a note slid away is thrown away, also when its file comes late`() {
        val (closing, _) = recording.released(send = false)
        assertEquals(NoteTake() to NoteEnd.DROP, closing.ended(hasFile = true))
    }

    @Test fun `nothing new starts while the last note is still being closed`() {
        val (closing, _) = recording.released(send = false)
        // pressing again changes nothing: the late file of the cancelled note can never be taken for a new one
        assertEquals(closing, closing.pressed())
        assertEquals(closing, closing.held())
        assertEquals(NoteEnd.DROP, closing.ended(hasFile = true).second)
    }

    @Test fun `a full minute is sent by itself, and lifting the finger afterwards means nothing`() {
        val (after, end) = recording.ended(hasFile = true)
        assertEquals(NoteEnd.SEND, end)
        assertEquals(NoteTake(), after)
        assertEquals(NoteTake() to NoteEnd.NONE, after.released(send = true))
    }

    @Test fun `a camera that gives nothing while the button is held has failed, one let go too early was too short`() {
        assertEquals(NoteEnd.FAILED, recording.ended(hasFile = false).second)
        assertEquals(NoteEnd.TOO_SHORT, recording.released(send = true).first.ended(hasFile = false).second)
        assertEquals(NoteEnd.DROP, recording.released(send = false).first.ended(hasFile = false).second)
    }

    @Test fun `let go before the camera was asked, nothing was recorded`() {
        assertEquals(NoteTake() to NoteEnd.TOO_SHORT, idle.pressed().released(send = true))
        assertEquals(NoteTake() to NoteEnd.NONE, idle.pressed().released(send = false))
    }

    @Test fun `leaving the chat gives up a running note but not one already let go`() {
        assertEquals(NoteEnd.DROP, recording.left().ended(hasFile = true).second)
        assertEquals(NoteTake(), idle.pressed().left())
        val (closing, _) = recording.released(send = true)
        assertEquals(NoteEnd.SEND, closing.left().ended(hasFile = true).second)
    }

    @Test fun `a file nobody waits for is thrown away`() {
        assertEquals(NoteTake() to NoteEnd.DROP, idle.ended(hasFile = true))
    }
}
