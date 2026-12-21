package app.familychat.android

import app.familychat.android.ui.chat.FileState
import app.familychat.android.ui.chat.filePath
import app.familychat.android.ui.chat.fileState
import app.familychat.android.ui.common.previewText
import app.familychat.android.ui.common.saveName
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.TransferFailure
import app.familychat.core.msg.TransferState
import app.familychat.protocol.AttachmentKind
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a person is shown for a message that carries a file, in each state the file can be in. */
class AttachmentViewTest {
    private fun att(kind: AttachmentKind = AttachmentKind.IMAGE, transfer: TransferState = TransferState.NONE, localPath: String? = null,
                    mediaId: String? = null, failure: String? = null, fileName: String? = null, mime: String = "image/jpeg", durationMs: Long? = null) =
        MessageAttachment(kind, mime, fileName, 1234, durationMs = durationMs, mediaId = mediaId, localPath = localPath, transfer = transfer, failure = failure)

    private fun msg(outgoing: Boolean, a: MessageAttachment?, body: String = "", status: MsgStatus = if (outgoing) MsgStatus.PENDING else MsgStatus.RECEIVED) =
        ChatMessage("m1", "peer", outgoing, body, 1000, null, status, attachment = a)

    @Test fun aReceivedFileGoesFromWaitingToLoadingToReady() {
        assertEquals(FileState.WAITING, msg(false, att(mediaId = "x")).fileState())
        assertEquals(FileState.WORKING, msg(false, att(mediaId = "x", transfer = TransferState.IN_PROGRESS)).fileState())
        assertEquals(FileState.READY, msg(false, att(mediaId = "x", transfer = TransferState.DONE, localPath = "/a/b.jpg")).fileState())
        assertEquals(FileState.FAILED, msg(false, att(mediaId = "x", transfer = TransferState.FAILED, failure = TransferFailure.EXPIRED)).fileState())
    }

    @Test fun aReceivedFileIsOnlyShownOnceItHasFullyArrived() {
        // A path with the transfer unfinished would be a half-written or unverified file.
        assertNull(msg(false, att(transfer = TransferState.IN_PROGRESS, localPath = "/a/b.jpg")).filePath())
        assertNull(msg(false, att(transfer = TransferState.NONE, localPath = "/a/b.jpg")).filePath())
        assertEquals("/a/b.jpg", msg(false, att(transfer = TransferState.DONE, localPath = "/a/b.jpg")).filePath())
        assertEquals(FileState.WAITING, msg(false, att(transfer = TransferState.DONE, localPath = null)).fileState())
    }

    @Test fun aSentFileIsShownAtOnceAndWorksUntilItIsOnTheServer() {
        val waiting = msg(true, att(localPath = "/out/a.jpg"))
        assertEquals("/out/a.jpg", waiting.filePath())
        assertEquals(FileState.WORKING, waiting.fileState())
        assertEquals(FileState.WORKING, msg(true, att(localPath = "/out/a.jpg", transfer = TransferState.IN_PROGRESS)).fileState())
        assertEquals(FileState.READY, msg(true, att(localPath = "/out/a.jpg", mediaId = "x", transfer = TransferState.DONE)).fileState())
        assertEquals(FileState.READY, msg(true, att(localPath = "/out/a.jpg", mediaId = "x")).fileState())
        assertEquals(FileState.FAILED, msg(true, att(localPath = "/out/a.jpg", transfer = TransferState.FAILED, failure = TransferFailure.QUOTA), status = MsgStatus.FAILED).fileState())
    }

    @Test fun aPlainMessageHasNoFile() {
        assertNull(msg(false, null, "hello").filePath())
        assertEquals("hello there", previewText(ctx(), msg(false, null, "hello\nthere")))
    }

    @Test fun listAndNotificationSayWhatKindOfFileItIs() {
        val c = ctx()
        assertEquals("\uD83D\uDCF7 Photo", previewText(c, msg(false, att())))
        assertEquals("\uD83D\uDCF7 At the beach", previewText(c, msg(false, att(), "At the\nbeach ")))
        assertEquals("\uD83C\uDFA5 Video", previewText(c, msg(false, att(AttachmentKind.VIDEO, mime = "video/mp4"))))
        assertEquals("\uD83C\uDFA4 Voice message (0:07)", previewText(c, msg(false, att(AttachmentKind.VOICE, mime = "audio/mp4", durationMs = 7_300))))
        assertEquals("\uD83C\uDFA4 Voice message", previewText(c, msg(false, att(AttachmentKind.VOICE, mime = "audio/mp4"))))
        assertEquals("\uD83D\uDCC4 Invoice.pdf", previewText(c, msg(false, att(AttachmentKind.FILE, fileName = "Invoice.pdf", mime = "application/pdf"))))
        assertEquals("\uD83D\uDCC4 Document", previewText(c, msg(false, att(AttachmentKind.FILE, mime = "application/pdf"))))
    }

    @Test fun aSavedCopyGetsTheSendersNameOrADatedOne() {
        assertEquals("Invoice.pdf", saveName(att(AttachmentKind.FILE, fileName = "Invoice.pdf", mime = "application/pdf")))
        val photo = saveName(att())
        assertTrue(Regex("FamilyChat_\\d{8}_\\d{6}\\.jpg").matches(photo), photo)
        assertTrue(saveName(att(AttachmentKind.VIDEO, mime = "video/mp4")).endsWith(".mp4"))
        assertTrue(saveName(att(AttachmentKind.VOICE, mime = "audio/mp4")).endsWith(".m4a"))
        assertTrue(Regex("FamilyChat_\\d{8}_\\d{6}").matches(saveName(att(AttachmentKind.FILE, mime = "application/x-unknown"))))
    }
}
