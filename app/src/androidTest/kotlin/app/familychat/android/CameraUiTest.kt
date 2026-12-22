package app.familychat.android

import android.view.OrientationEventListener
import android.view.Surface
import app.familychat.android.ui.media.rotationFor
import org.junit.Test
import kotlin.test.assertEquals

/** The camera inside the app. */
class CameraUiTest {
    @Test fun photosAndVideosComeOutUprightHoweverThePhoneIsHeld() {
        assertEquals(Surface.ROTATION_0, rotationFor(0)); assertEquals(Surface.ROTATION_0, rotationFor(350)); assertEquals(Surface.ROTATION_0, rotationFor(44))
        // turned a quarter to the right, the picture must be turned a quarter to the left, and the other way round
        assertEquals(Surface.ROTATION_270, rotationFor(90)); assertEquals(Surface.ROTATION_90, rotationFor(270))
        assertEquals(Surface.ROTATION_180, rotationFor(180))
        assertEquals(null, rotationFor(OrientationEventListener.ORIENTATION_UNKNOWN), "lying flat: stays as it was")
    }
}

/** A round video note in a chat. */
class NoteUiTest {
    @get:org.junit.Rule val compose = androidx.compose.ui.test.junit4.createComposeRule()

    private fun show(round: Boolean) {
        val note = app.familychat.core.msg.MessageAttachment(app.familychat.protocol.AttachmentKind.VIDEO, "video/mp4", size = 400_000, width = 480, height = 480,
            durationMs = 9_000, mediaId = "m1", key = "k", digest = "d", round = round)
        compose.setContent {
            app.familychat.android.ui.theme.FamilyChatTheme {
                app.familychat.android.ui.chat.AttachmentBody(msg("n1", body = "").copy(attachment = note), androidx.compose.ui.graphics.Color.White)
            }
        }
    }

    @Test fun aVideoNoteIsShownAsOneWithItsLength() {
        show(round = true)
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Video note", substring = true)).assertExists()
        compose.onNode(androidx.compose.ui.test.hasText("0:09")).assertExists()
    }

    @Test fun anOrdinaryVideoIsNot() {
        show(round = false)
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Video note", substring = true)).assertDoesNotExist()
    }
}

class ScratchTest {
    @Test fun whatWasLeftHalfDoneIsThrownAwayButNothingThatWasSentOrReceived() {
        val files = app.familychat.android.media.MediaFiles(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext)
        val left = files.newScratch(".mp4").apply { writeText("half a video") }
        val sent = files.newOutgoing(".jpg").apply { writeText("a photo") }
        try {
            files.clearScratch()
            org.junit.Assert.assertFalse(left.exists())
            org.junit.Assert.assertTrue(sent.exists())
            org.junit.Assert.assertTrue("a new one can be made right away", files.newScratch(".jpg").apply { writeText("x") }.delete())
        } finally { left.delete(); sent.delete() }
    }
}
