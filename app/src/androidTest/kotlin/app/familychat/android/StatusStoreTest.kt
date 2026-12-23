package app.familychat.android

import app.familychat.android.data.RoomStoryStore
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.TransferState
import app.familychat.core.story.Story
import app.familychat.core.story.StoryState
import app.familychat.core.story.StoryView
import app.familychat.protocol.AttachmentKind
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Statuses in the phone's encrypted database. */
class StatusStoreTest {
    private val t = TestDb()
    private val db = t.open()
    private val store = RoomStoryStore(db)

    @After fun tearDown() { db.close(); t.delete() }

    private val photo = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", null, 1234, 720, 1280, null, "cHJldmlldw==", "media-1", "a2V5", "ZGlnZXN0", "/data/x.jpg", TransferState.DONE, null)
    private val mine = Story("s1", "me", true, "the lake", 0, photo, 1000, state = StoryState.SENT, audience = listOf("anna", "ben"),
        views = listOf(StoryView("ben", 1500, liked = true), StoryView("anna", 1600)))
    private val theirs = Story("s2", "anna", false, "On our way!", 3, null, 2000, seenAt = 2500, liked = true)

    @Test fun aStatusComesBackAsItWasPut() = runBlocking {
        store.put(mine); store.put(theirs)
        store.put(Story("s3", "me", true, "", 0, photo.copy(mediaId = null, key = null, digest = null, transfer = TransferState.NONE, failure = "upload_failed"), 3000,
            state = StoryState.FAILED, failure = "upload_failed", audience = listOf("anna")))
        assertEquals(mine, store.story("s1"))
        assertEquals(theirs, store.story("s2"))
        assertEquals(StoryState.FAILED, store.story("s3")!!.state); assertEquals("upload_failed", store.story("s3")!!.failure)
        assertEquals(setOf("s1", "s2", "s3"), store.all().map { it.id }.toSet())
        assertEquals(setOf("s1", "s2", "s3"), store.storiesFlow().first().map { it.id }.toSet())
        assertNull(store.story("nothing"))
    }

    @Test fun changesNeverLoseEachOtherAndTakingAwayGivesTheLastState() = runBlocking {
        store.put(mine.copy(views = emptyList()))
        (1..20).map { i -> async { store.update("s1") { it.copy(views = it.views + StoryView("u$i", i.toLong())) } } }.awaitAll()
        assertEquals(20, store.story("s1")!!.views.size)
        assertNull(store.update("nothing") { it.copy(liked = true) })
        val gone = store.remove("s1")
        assertEquals(20, gone?.views?.size)
        assertNull(store.story("s1")); assertNull(store.remove("s1"))
    }

    @Test fun whoseStatusesStandApartIsRemembered() = runBlocking {
        assertTrue(store.mutedFlow().first().isEmpty())
        store.mute("anna", true); store.mute("anna", true); store.mute("ben", true)
        assertEquals(setOf("anna", "ben"), store.mutedFlow().first())
        store.mute("anna", false)
        assertEquals(setOf("ben"), store.mutedFlow().first())
    }
}
