package app.familychat.e2e

import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.core.msg.TransferState
import app.familychat.core.net.ConnState
import app.familychat.core.story.Story
import app.familychat.core.story.StoryState
import app.familychat.core.story.quote
import app.familychat.protocol.Quote
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.Content
import app.familychat.protocol.MAX_STORIES_PER_PERSON
import app.familychat.protocol.STORY_MS
import app.familychat.protocol.StoryPost
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A status: shown for a day to the people it is sent to, who can look at it, like it, and are told when it is taken back. */
class StoryEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> =
        names.map { client(it) }.onEach { c -> eventually { assertEquals(ConnState.CONNECTED, c.connection.state.value) } }
    private fun TestClient.file(bytes: ByteArray): File = File(outbox, "s-${Random.nextInt(1_000_000)}.jpg").apply { writeBytes(bytes) }
    private val photo = OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", null, 720, 1280)
    private suspend fun TestClient.shown(): List<Story> = engine.stories.current()
    private suspend fun TestClient.from(other: TestClient): Story? = shown().firstOrNull { it.authorId == other.userId && !it.mine }
    private fun change(id: String, kind: String, value: String = "", at: Long = System.currentTimeMillis()) = Content.Change(UUID.randomUUID().toString(), id, kind, value, at)

    @Test fun `a status of words reaches the people it is for, and nobody else`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        val mine = assertNotNull(a.engine.stories.post("On our way!", background = 3, audience = listOf(b.userId, c.userId)))
        assertTrue(mine.mine); assertEquals(a.userId, mine.authorId); assertEquals(listOf(b.userId, c.userId), mine.audience)
        for (p in listOf(b, c)) eventually {
            val got = assertNotNull(p.from(a))
            assertEquals(mine.id, got.id); assertEquals("On our way!", got.text); assertEquals(3, got.background)
            assertNull(got.seenAt); assertFalse(got.mine)
        }
        eventually { assertEquals(StoryState.SENT, a.shown().single().state) }
        delay(500)
        assertTrue(d.shown().isEmpty(), "who it was not sent to does not have it")
        assertTrue(b.events.any { it is EngineEvent.StoriesChanged })
        // It is no message: no chat shows anything of it, on either phone.
        assertTrue(b.store.chat(a.userId).isEmpty()); assertTrue(a.store.chat(b.userId).isEmpty())
        eventually { assertTrue(a.store.pendingOutgoing().none { it.kind == MsgKind.CHANGE }, "and nothing waits to be sent any more") }
    }

    @Test fun `a status with a photo - the file goes up once, arrives readable, and the server keeps it for a day only`() = server {
        val (a, b, c) = people("A", "B", "C")
        val bytes = Random.nextBytes(30_000)
        val mine = assertNotNull(a.engine.stories.post("the lake", file = a.file(bytes), meta = photo, audience = listOf(b.userId, c.userId)))
        for (p in listOf(b, c)) eventually {
            val got = assertNotNull(p.from(a))
            assertEquals("the lake", got.text)
            assertEquals(TransferState.DONE, got.attachment?.transfer, "a photo is fetched without asking")
            assertContentEquals(bytes, File(got.attachment!!.localPath!!).readBytes())
        }
        assertEquals(1, storedMedia().size, "one file for everybody")
        val hours = db.tx { cn -> cn.createStatement().executeQuery("SELECT extract(epoch FROM (expires_at - created_at)) / 3600, readers FROM media").run { next(); getDouble(1) to getInt(2) } }
        assertEquals(25.0, hours.first, 0.01); assertEquals(2, hours.second)
        // The writer's own copy can be looked at as well.
        val own = a.shown().single { it.id == mine.id }
        assertContentEquals(bytes, File(own.attachment!!.localPath!!).readBytes())
        // Having it does not take it from the others: nobody says "I have it" for a status.
        delay(500)
        assertEquals(1, storedMedia().size)
    }

    @Test fun `a video is fetched when it is looked for, not before`() = server {
        val (a, b) = people("A", "B")
        val bytes = Random.nextBytes(50_000)
        a.engine.stories.post("", file = a.file(bytes), meta = OutgoingAttachment(AttachmentKind.VIDEO, "video/mp4", null, 720, 1280, 20_000), audience = listOf(b.userId))
        eventually { assertNotNull(b.from(a)) }
        delay(700)
        val got = b.from(a)!!
        assertEquals(TransferState.NONE, got.attachment?.transfer); assertNull(got.attachment?.localPath)
        assertTrue(b.engine.stories.load(got.id))
        assertContentEquals(bytes, File(b.from(a)!!.attachment!!.localPath!!).readBytes())
    }

    @Test fun `looking at a status tells its writer who and when, once - and so does liking it`() = server {
        val (a, b, c) = people("A", "B", "C")
        val mine = a.engine.stories.post("hello", audience = listOf(b.userId, c.userId))!!
        eventually { assertNotNull(b.from(a)); assertNotNull(c.from(a)) }
        b.engine.stories.seen(mine.id)
        assertNotNull(b.from(a)!!.seenAt, "at once on the phone that looked")
        eventually { assertEquals(listOf(b.userId), a.shown().single().views.map { it.userId }) }
        val at = a.shown().single().views.single().at
        assertTrue(System.currentTimeMillis() - at in 0..60_000)
        b.engine.stories.seen(mine.id); b.engine.stories.seen(mine.id)
        delay(600)
        assertEquals(1, a.shown().single().views.size, "looking again is not told again")
        assertEquals(at, a.shown().single().views.single().at)
        // Someone who likes it has looked at it.
        c.engine.stories.like(mine.id, true)
        assertTrue(c.from(a)!!.liked)
        eventually { assertEquals(listOf(b.userId to false, c.userId to true), a.shown().single().views.map { it.userId to it.liked }) }
        c.engine.stories.like(mine.id, false)
        eventually { assertEquals(listOf(false, false), a.shown().single().views.map { it.liked }) }
        assertFalse(c.from(a)!!.liked)
    }

    @Test fun `a status taken back disappears from every phone, with its file`() = server {
        val (a, b) = people("A", "B")
        val mine = a.engine.stories.post("oops", file = a.file(Random.nextBytes(5_000)), meta = photo, audience = listOf(b.userId))!!
        eventually { assertEquals(TransferState.DONE, b.from(a)?.attachment?.transfer) }
        val theirs = File(b.from(a)!!.attachment!!.localPath!!); val own = File(a.shown().single().attachment!!.localPath!!)
        assertTrue(theirs.isFile && own.isFile)
        a.engine.stories.delete(mine.id)
        assertTrue(a.shown().isEmpty()); assertFalse(own.exists())
        eventually { assertNull(b.from(a)); assertFalse(theirs.exists()) }
    }

    @Test fun `a status is over after a day, with its files - and one that arrives after its day is not shown at all`() = server {
        val (a, b) = people("A", "B")
        a.engine.stories.post("today", file = a.file(Random.nextBytes(5_000)), meta = photo, audience = listOf(b.userId))!!
        eventually { assertEquals(TransferState.DONE, b.from(a)?.attachment?.transfer) }
        val theirs = File(b.from(a)!!.attachment!!.localPath!!); val own = File(a.shown().single().attachment!!.localPath!!)
        a.ahead = STORY_MS - 60_000; b.ahead = STORY_MS - 60_000
        assertEquals(1, a.shown().size); assertNotNull(b.from(a), "not yet")
        a.ahead = STORY_MS + 60_000; b.ahead = STORY_MS + 60_000
        assertTrue(a.shown().isEmpty()); assertNull(b.from(a))
        assertEquals(1, a.engine.stories.sweep()); assertEquals(1, b.engine.stories.sweep())
        assertFalse(theirs.exists()); assertFalse(own.exists())
        assertTrue(a.stories.all().isEmpty() && b.stories.all().isEmpty())
        // (back in the present) one that was on its way for more than a day
        a.ahead = 0; b.ahead = 0
        val late = UUID.randomUUID().toString()
        a.forge(b, change(late, Content.Change.STORY, StoryPost("old news").toJson(), at = System.currentTimeMillis() - STORY_MS - 60_000))
        // and one whose writer's clock runs ahead: its day begins when it arrives, not later
        val early = UUID.randomUUID().toString()
        a.forge(b, change(early, Content.Change.STORY, StoryPost("from tomorrow").toJson(), at = System.currentTimeMillis() + 10 * 3600_000L))
        eventually { assertEquals("from tomorrow", b.from(a)?.text) }
        assertTrue(b.from(a)!!.postedAt <= System.currentTimeMillis())
        assertNull(b.stories.story(late))
    }

    @Test fun `nobody but its writer can take a status back, replace it, or be counted as having seen it`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        val mine = a.engine.stories.post("mine", audience = listOf(b.userId, c.userId))!!
        eventually { assertNotNull(b.from(a)); assertNotNull(c.from(a)) }
        c.forge(b, change(mine.id, Content.Change.STORY_GONE))
        c.forge(b, change(mine.id, Content.Change.STORY, StoryPost("not mine").toJson()))
        d.forge(a, change(mine.id, Content.Change.STORY_SEEN))
        d.forge(a, change(mine.id, Content.Change.STORY_LIKE, "1"))
        b.forge(a, change(mine.id, Content.Change.STORY, StoryPost("yours now").toJson()))
        b.forge(a, change(mine.id, Content.Change.STORY_GONE))
        // something true behind all of it, so that it is known to have arrived
        c.engine.stories.seen(mine.id)
        eventually { assertEquals(listOf(c.userId), a.shown().single().views.map { it.userId }) }
        delay(500)
        assertEquals("mine", b.from(a)?.text)
        assertEquals(1, b.shown().size, "and no second one under someone else's name")
        val own = a.shown().single()
        assertEquals("mine", own.text); assertTrue(own.mine); assertEquals(listOf(c.userId), own.views.map { it.userId })
    }

    @Test fun `between people who have blocked each other no status passes, and nothing is told`() = server {
        val (a, b, c) = people("A", "B", "C")
        val first = a.engine.stories.post("before", audience = listOf(b.userId, c.userId))!!
        eventually { assertNotNull(b.from(a)); assertNotNull(c.from(a)) }
        b.block(setOf(a.userId))
        // B looks at what came before: A is not told.
        b.engine.stories.seen(first.id)
        // A's next one does not get in at B's.
        val second = a.engine.stories.post("after", audience = listOf(b.userId, c.userId))!!
        eventually { assertEquals(2, c.shown().size) }
        // And A blocks C: the one after that does not go there, though C is named.
        a.block(setOf(c.userId))
        val third = a.engine.stories.post("later", audience = listOf(b.userId, c.userId))!!
        assertEquals(listOf(b.userId), third.audience, "who is blocked is not among the people it is for")
        delay(800)
        assertEquals(listOf(first.id), b.stories.all().map { it.id }, "the one after the block never arrived")
        assertTrue(b.shown().isEmpty(), "and what someone blocked has shown is not shown")
        assertEquals(setOf(first.id, second.id), c.shown().map { it.id }.toSet())
        assertTrue(a.shown().all { it.views.isEmpty() })
    }

    @Test fun `blocking someone takes one's statuses from them`() = server {
        val (a, b, c) = people("A", "B", "C")
        val mine = a.engine.stories.post("for friends", audience = listOf(b.userId, c.userId))!!
        eventually { assertNotNull(b.from(a)); assertNotNull(c.from(a)) }
        b.engine.stories.seen(mine.id)
        eventually { assertEquals(1, a.shown().single().views.size) }
        a.block(setOf(b.userId))
        a.engine.stories.hideFrom(b.userId)
        eventually { assertNull(b.stories.story(mine.id)) }
        assertNotNull(c.from(a), "everyone else still has it")
        val own = a.shown().single()
        assertEquals(listOf(c.userId), own.audience); assertTrue(own.views.isEmpty(), "and who is blocked is no longer among those who looked")
    }

    @Test fun `a status whose file could not go up says so, and goes out on the next try`() = server {
        val (a, b) = people("A", "B")
        breakMedia()
        val mine = a.engine.stories.post("", file = a.file(Random.nextBytes(8_000)), meta = photo, audience = listOf(b.userId))!!
        eventually { assertEquals(StoryState.FAILED, a.shown().single().state) }
        delay(300)
        assertNull(b.from(a), "nothing of it went out")
        repairMedia()
        a.engine.stories.retry(mine.id)
        eventually { assertEquals(StoryState.SENT, a.shown().single().state); assertEquals(TransferState.DONE, b.from(a)?.attachment?.transfer) }
    }

    @Test fun `a status that was on its way when the app was closed goes out when it is opened again`() = server {
        val (a, b) = people("A", "B")
        // The app is closed before the file is up: every upload breaks off.
        a.beforeRequest = { line -> if (line.startsWith("POST /v1/media")) throw java.io.IOException("connection lost (test)") }
        val mine = a.engine.stories.post("still coming", file = a.file(Random.nextBytes(8_000)), meta = photo, audience = listOf(b.userId))!!
        eventually { assertEquals(StoryState.FAILED, a.shown().single().state) }
        val again = a.reopened()
        eventually { assertEquals(ConnState.CONNECTED, again.connection.state.value) }
        eventually { assertEquals(StoryState.SENT, again.engine.stories.current().single { it.id == mine.id }.state); assertEquals("still coming", b.from(a)?.text) }
    }

    @Test fun `an answer to a status is a message to its writer that shows what it answers`() = server {
        val (a, b, c) = people("A", "B", "C")
        val mine = a.engine.stories.post("the lake", file = a.file(Random.nextBytes(3_000)), meta = photo, audience = listOf(b.userId, c.userId))!!
        eventually { assertNotNull(b.from(a)); assertNotNull(c.from(a)) }
        val quote = b.from(a)!!.quote()
        assertEquals(Quote(mine.id, a.userId, "the lake", "IMAGE", story = true), quote)
        b.engine.sendText(a.userId, "lovely!", replyTo = quote)
        eventually { assertEquals(listOf("lovely!"), a.texts(b)) }
        assertEquals(quote, a.store.chat(b.userId).single().replyTo)
        assertEquals(quote, b.store.chat(a.userId).single().replyTo)
        // What the status said is taken from the status, not from whoever answers it.
        c.engine.sendText(a.userId, "really?", replyTo = quote.copy(text = "words you never wrote", media = null))
        eventually { assertEquals(listOf("really?"), a.texts(c)) }
        assertEquals(quote, a.store.chat(c.userId).single().replyTo)
        // And a status is answered to its writer: said of anyone else's, the answer comes without it.
        c.engine.sendText(a.userId, "and this?", replyTo = Quote(mine.id, b.userId, "B's, I say", story = true))
        eventually { assertEquals(listOf("really?", "and this?"), a.texts(c)) }
        assertNull(a.store.chat(c.userId).last().replyTo)
    }

    @Test fun `the file of a status stays for its whole day - only files nothing knows of are cleared away`() = server {
        val (a, b) = people("A", "B")
        val bytes = Random.nextBytes(9_000)
        val mine = assertNotNull(a.engine.stories.post("the lake", file = a.file(bytes), meta = photo, audience = listOf(b.userId)))
        eventually { assertEquals(TransferState.DONE, b.from(a)?.attachment?.transfer) }
        val own = File(a.shown().single().attachment!!.localPath!!)
        val got = File(b.from(a)!!.attachment!!.localPath!!)
        assertEquals("${mine.id}.jpg", own.name); assertEquals("${mine.id}.jpg", got.name)
        // Hours later: both phones tidy up.
        val hoursAgo = System.currentTimeMillis() - 5 * 3600_000L
        val forgotten = File(got.parentFile, "${UUID.randomUUID()}.jpg").apply { writeBytes(bytes); setLastModified(hoursAgo) }
        val justWritten = File(got.parentFile, "${UUID.randomUUID()}.jpg").apply { writeBytes(bytes) }
        assertTrue(own.setLastModified(hoursAgo)); assertTrue(got.setLastModified(hoursAgo))
        a.engine.stories.sweep(); b.engine.stories.sweep()
        assertTrue(own.isFile, "the writer's own copy"); assertTrue(got.isFile, "the copy of who it was for")
        assertContentEquals(bytes, got.readBytes())
        assertFalse(forgotten.exists(), "a file no status knows of, lying there for hours")
        assertTrue(justWritten.isFile, "a file that may just be on its way into the list")
    }

    @Test fun `a file that was on its way when the app was closed is fetched when it is opened again`() = server {
        val (a, b) = people("A", "B")
        val bytes = Random.nextBytes(9_000)
        // B's app ends while the photo comes in: the note says "on its way", and nothing is there.
        b.beforeRequest = { line -> if (line.startsWith("GET /v1/media")) throw java.io.IOException("connection lost (test)") }
        a.engine.stories.post("the lake", file = a.file(bytes), meta = photo, audience = listOf(b.userId))!!
        eventually { assertNotNull(b.from(a)); assertEquals(TransferState.NONE, b.from(a)?.attachment?.transfer) }
        val id = b.from(a)!!.id
        b.stories.update(id) { it.copy(attachment = it.attachment!!.copy(transfer = TransferState.IN_PROGRESS)) }
        b.beforeRequest = {}
        val again = b.reopened()
        eventually { assertEquals(ConnState.CONNECTED, again.connection.state.value) }
        eventually {
            val att = assertNotNull(again.engine.stories.current().single { it.id == id }.attachment)
            assertEquals(TransferState.DONE, att.transfer); assertContentEquals(bytes, File(att.localPath!!).readBytes())
        }
    }

    @Test fun `a status taken back before it arrived does not come up when it arrives after all`() = server {
        val (a, b) = people("A", "B")
        val id = UUID.randomUUID().toString()
        // The note that takes it back overtakes the status itself (the status had to wait for a key).
        a.forge(b, change(id, Content.Change.STORY_GONE))
        a.forge(b, change(id, Content.Change.STORY, StoryPost("taken back").toJson()))
        a.engine.stories.post("after it", audience = listOf(b.userId))!!
        eventually { assertEquals(listOf("after it"), b.shown().map { it.text }) }
        delay(300)
        assertEquals(listOf("after it"), b.shown().map { it.text })
    }

    @Test fun `no phone takes more statuses from one person than a day can hold`() = server {
        val (a, b, c) = people("A", "B", "C")
        repeat(MAX_STORIES_PER_PERSON + 8) { n -> a.forge(b, change(UUID.randomUUID().toString(), Content.Change.STORY, StoryPost("number $n").toJson())) }
        c.engine.stories.post("from someone else", audience = listOf(b.userId))!!
        eventually { assertNotNull(b.from(c)) }
        eventually { assertEquals(MAX_STORIES_PER_PERSON, b.shown().count { it.authorId == a.userId }) }
        delay(300)
        assertEquals(MAX_STORIES_PER_PERSON, b.shown().count { it.authorId == a.userId })
        // and nobody posts more than that themselves: the others would not take it
        repeat(MAX_STORIES_PER_PERSON) { n -> b.stories.put(Story("own-$n", b.userId, true, "mine $n", 0, null, System.currentTimeMillis(), state = StoryState.SENT, audience = listOf(a.userId))) }
        assertNull(b.engine.stories.post("one too many", audience = listOf(a.userId)))
    }

    @Test fun `nothing that is not a status can be posted as one`() = server {
        val (a, b) = people("A", "B")
        assertNull(a.engine.stories.post("   ", audience = listOf(b.userId)), "no words, no picture")
        assertNull(a.engine.stories.post("x", audience = emptyList()), "for nobody")
        assertNull(a.engine.stories.post("x", audience = listOf(a.userId)), "for oneself alone")
        assertNull(a.engine.stories.post("", file = a.file(ByteArray(10)), meta = OutgoingAttachment(AttachmentKind.FILE, "application/pdf", "a.pdf"), audience = listOf(b.userId)), "a document")
        assertNull(a.engine.stories.post("", file = a.file(ByteArray(10)), meta = OutgoingAttachment(AttachmentKind.VIDEO, "video/mp4", null, 720, 1280, 5 * 60_000), audience = listOf(b.userId)), "a film")
        assertTrue(a.shown().isEmpty())
    }
}
