package app.familychat.android

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import app.familychat.android.ui.status.StatusComposer
import app.familychat.android.ui.status.StatusTab
import app.familychat.android.ui.status.StatusViewer
import app.familychat.android.ui.status.statusHost
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.TransferState
import app.familychat.core.story.Story
import app.familychat.core.story.StoryState
import app.familychat.core.story.StoryView
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.STORY_MS
import app.familychat.core.msg.TransferFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Status updates on screen: the Updates tab, writing one, and looking at them. The people here do not exist on the
 * server: nothing a test does reaches anyone's phone.
 */
class StatusUiTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<FamilyChatApp>().container
    private val run = System.nanoTime()
    private val anna = "status-test-anna-$run"
    private val ben = "status-test-ben-$run"
    private val made = mutableListOf<String>()
    private val files = mutableListOf<File>()
    private var dismissed = false

    private fun now() = System.currentTimeMillis()
    private fun put(story: Story): Story = runBlocking { container.ready.await(); container.stories.put(story); made += story.id; story }
    private fun stored(id: String): Story? = runBlocking { container.stories.story(id) }
    private fun theirs(id: String, by: String, words: String, minutesAgo: Long = 5, seen: Boolean = false, file: MessageAttachment? = null) =
        put(Story("$id-$run", by, false, words, 1, file, now() - minutesAgo * 60_000, seenAt = if (seen) now() - 1000 else null))
    private fun mine(id: String, words: String, state: StoryState = StoryState.SENT, views: List<StoryView> = emptyList()) =
        put(Story("$id-$run", container.selfId!!, true, words, 2, null, now() - 60_000, state = state, failure = if (state == StoryState.FAILED) "quota_exceeded" else null,
            audience = listOf(anna, ben), views = views))

    @After fun tearDown() = runBlocking {
        container.ready.await()
        // also what a test made by way of the screens
        container.stories.all().filter { it.id in made || it.authorId == anna || it.authorId == ben || (it.mine && it.audience.any { a -> a == anna || a == ben }) }.forEach { container.stories.remove(it.id) }
        container.stories.mute(anna, false); container.stories.mute(ben, false)
        container.messages.deleteChat(anna); container.messages.deleteChat(ben)
        files.forEach { it.delete() }
    }

    private fun wait(what: String, timeoutMs: Long = 8000, check: () -> Boolean) = try { compose.waitUntil(timeoutMs) { check() } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("never: $what", e) }
    private fun shows(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tagged(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun tab() { runBlocking { container.ready.await() }; compose.setContent { FamilyChatTheme { StatusTab(statusHost()) } } }
    private fun viewer(start: String?) { runBlocking { container.ready.await() }; compose.setContent { FamilyChatTheme { StatusViewer(start, onDismiss = { dismissed = true }) } } }

    // ---- the tab

    @Test fun whoHasSomethingNewStandsBeforeWhoWasLookedAt() {
        theirs("b1", ben, "seen already", minutesAgo = 2, seen = true)
        theirs("a1", anna, "one", minutesAgo = 30, seen = true); theirs("a2", anna, "two", minutesAgo = 10)
        tab()
        wait("both people") { tagged("status-row-$anna") && tagged("status-row-$ben") }
        compose.onNodeWithText("Recent updates").assertIsDisplayed()
        compose.onNodeWithText("Viewed updates").assertIsDisplayed()
        val a = compose.onNodeWithTag("status-row-$anna").getUnclippedBoundsInRoot().top
        val b = compose.onNodeWithTag("status-row-$ben").getUnclippedBoundsInRoot().top
        assertTrue(a < b, "Anna has something new and stands first, though Ben wrote last")
        compose.onNodeWithTag("status-row-$anna").assertIsDisplayed()
        assertTrue(shows("1 new update"), "the row says how much is new")
        compose.onNodeWithText("Status updates are end-to-end encrypted.").assertExists()
    }

    @Test fun myStatusSaysWhatThereIsOfIt() {
        tab()
        wait("my row") { tagged("status-mine") }
        wait("the invitation") { shows("Tap to add a status") }
        val m = mine("m1", "my words", state = StoryState.FAILED)
        wait("that it did not go out") { shows("Not sent. Tap to see it.") }
        runBlocking { container.stories.update(m.id) { it.copy(state = StoryState.SENT, failure = null) } }
        wait("when it was posted") { shows("1 minute ago") }
    }

    @Test fun onesOwnStatusesOpenEvenWhenOneOfThemDidNotGoOut() {
        mine("m0", "went out fine")
        val stuck = mine("m1", "did not go", state = StoryState.FAILED)
        tab()
        wait("that one did not go out") { shows("Not sent. Tap to see it.") }
        compose.onNodeWithTag("status-mine").performClick()
        wait("my statuses, opened") { tagged("status-viewer") }
        // Looking is not trying again: what stopped it (no room on the server) would stop it again.
        assertEquals(StoryState.FAILED, stored(stuck.id)?.state)
    }

    @Test fun whatIsOverIsNoLongerInTheList() {
        theirs("a1", anna, "old news", minutesAgo = STORY_MS / 60_000 + 1)
        theirs("b1", ben, "still here")
        tab()
        wait("Ben") { tagged("status-row-$ben") }
        assertTrue(!tagged("status-row-$anna"))
    }

    @Test fun holdingAPersonPutsTheirStatusesApartAndBackAgain() {
        theirs("a1", anna, "one")
        tab()
        wait("Anna") { tagged("status-row-$anna") }
        compose.onNodeWithTag("status-row-$anna").performTouchInput { longClick() }
        wait("the question") { shows("They will no longer appear among the others.") }
        compose.onNodeWithText("Mute").performClick()
        wait("the muted ones, closed") { shows("Muted updates") && !tagged("status-row-$anna") }
        assertEquals(setOf(anna), runBlocking { container.stories.mutedFlow().first() }.filter { it == anna }.toSet())
        compose.onNodeWithText("Muted updates").performClick()
        wait("Anna among the muted") { tagged("status-row-$anna") }
        compose.onNodeWithTag("status-row-$anna").performTouchInput { longClick() }
        wait("the way back") { shows("among the others again?") }
        compose.onNodeWithText("Unmute").performClick()
        wait("Anna among the others") { shows("Recent updates") && tagged("status-row-$anna") && !shows("Muted updates") }
    }

    // ---- writing one

    @Test fun aStatusOfWordsIsWrittenOnAColourAndPosted() {
        var posted: Pair<String, Int>? = null
        compose.setContent { FamilyChatTheme { StatusComposer(onDismiss = { dismissed = true }, onPost = { words, colour -> posted = words to colour }) } }
        compose.onNodeWithContentDescription("Post status").assertIsNotEnabled()
        compose.onNodeWithTag("status-compose-field").performTextInput("  On our way!  ")
        compose.onNodeWithContentDescription("Change the background colour").performClick().performClick()
        compose.onNodeWithContentDescription("Post status").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals("On our way!" to 2, posted)
    }

    @Test fun writingAStatusCanBeGivenUp() {
        compose.setContent { FamilyChatTheme { StatusComposer(onDismiss = { dismissed = true }, onPost = { _, _ -> throw AssertionError("nothing was to be posted") }) } }
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        assertTrue(dismissed)
    }

    // ---- looking at them

    @Test fun aStatusIsMarkedAsLookedAtAndTheNextComesByItself() {
        val first = theirs("a1", anna, "first words", minutesAgo = 20); val second = theirs("a2", anna, "second words", minutesAgo = 10)
        viewer(anna)
        wait("the first") { shows("first words") }
        wait("that it is noted as looked at") { stored(first.id)?.seenAt != null }
        assertNull(stored(second.id)?.seenAt, "what was not on screen was not looked at")
        compose.mainClock.advanceTimeBy(5_300)
        wait("the second") { shows("second words") && !shows("first words") }
        wait("that this one is noted too") { stored(second.id)?.seenAt != null }
        compose.mainClock.advanceTimeBy(5_300)
        wait("the end") { dismissed }
    }

    @Test fun aTapOnTheRightGoesOnAndOneOnTheLeftGoesBack() {
        theirs("a1", anna, "first words", minutesAgo = 20); theirs("a2", anna, "second words", minutesAgo = 10)
        viewer(anna)
        wait("the first") { shows("first words") }
        compose.onNodeWithTag("status-viewer").performTouchInput { down(Offset(width * 0.85f, height * 0.5f)); up() }
        wait("the second") { shows("second words") }
        compose.onNodeWithTag("status-viewer").performTouchInput { down(Offset(width * 0.1f, height * 0.5f)); up() }
        wait("the first again") { shows("first words") }
        assertTrue(!dismissed)
    }

    @Test fun holdingItStopsTheClock() {
        theirs("a1", anna, "first words", minutesAgo = 20); theirs("a2", anna, "second words", minutesAgo = 10)
        viewer(anna)
        wait("the first") { shows("first words") }
        compose.onNodeWithTag("status-viewer").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(30_000)
        assertTrue(shows("first words") && !dismissed, "held: it stays")
        compose.onNodeWithTag("status-viewer").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_300)
        wait("the second, once let go") { shows("second words") }
    }

    @Test fun anAnswerGoesIntoTheChatWithItsWriterAndSaysWhatItAnswers() {
        val first = theirs("a1", anna, "the lake today", minutesAgo = 20)
        viewer(anna)
        wait("the status") { shows("the lake today") }
        compose.onNodeWithTag("status-reply-field").performClick().performTextInput("lovely!")
        compose.mainClock.advanceTimeBy(30_000)
        assertTrue(shows("the lake today") && !dismissed, "while an answer is written the status stays")
        compose.onNodeWithContentDescription("Send reply").performClick()
        wait("the answer in the chat") { runBlocking { container.messages.messages(anna).first() }.any { it.outgoing && it.body == "lovely!" } }
        val quote = assertNotNull(runBlocking { container.messages.messages(anna).first() }.single { it.body == "lovely!" }.replyTo)
        assertEquals(first.id, quote.id); assertEquals(anna, quote.sender); assertEquals("the lake today", quote.text); assertTrue(quote.story)
    }

    @Test fun aLikeIsShownAndKept() {
        val first = theirs("a1", anna, "the lake today")
        viewer(anna)
        wait("the status") { shows("the lake today") }
        compose.onNodeWithContentDescription("Like").performClick()
        wait("the like, kept") { stored(first.id)?.liked == true }
        wait("the full heart") { compose.onAllNodesWithContentDescription("Unlike").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Unlike").performClick()
        wait("the like, taken back") { stored(first.id)?.liked == false }
    }

    @Test fun oneSOwnStatusShowsWhoLookedAndCanBeTakenBack() {
        val own = mine("m1", "my words", views = listOf(StoryView(ben, now() - 30_000, liked = true), StoryView(anna, now() - 10_000)))
        viewer(null)
        wait("my status") { shows("my words") }
        assertTrue(!tagged("status-reply-field"), "nobody answers themselves")
        compose.onNodeWithContentDescription("Seen by 2 people").performClick()
        wait("who looked") { tagged("status-viewed-by-$anna") && tagged("status-viewed-by-$ben") }
        compose.onNodeWithContentDescription("Liked it").assertExists()
        compose.mainClock.advanceTimeBy(30_000)
        assertTrue(!dismissed, "while the list is open the status stays")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        wait("the list closed") { !tagged("status-viewed-by-$anna") }
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText("Delete status").performClick()
        wait("the question") { shows("It is also taken from everyone it was sent to.") }
        compose.onNodeWithText("Delete").performClick()
        wait("that it is gone") { stored(own.id) == null }
        wait("the end") { dismissed }
    }

    @Test fun aPhotoIsShownWithItsWords() {
        val file = File(ctx().cacheDir, "status-test-$run.jpg").also { f ->
            f.outputStream().use { Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GREEN) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            files += f
        }
        theirs("a1", anna, "the lake", file = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", null, file.length(), 64, 96, localPath = file.path, transfer = TransferState.DONE))
        viewer(anna)
        wait("the photo") { tagged("status-photo") }
        compose.onNodeWithText("the lake").assertIsDisplayed()
    }

    @Test fun aPhotoThatIsNotHereYetIsFetchedAndTheClockWaitsForIt() {
        val asked = mutableListOf<String>()
        val s = theirs("a1", anna, "the lake", file = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", null, 10, 64, 96))
        runBlocking { container.ready.await() }
        compose.setContent { FamilyChatTheme { StatusViewer(anna, onDismiss = { dismissed = true }, load = { asked += it; CompletableDeferred(true) }) } }
        wait("that it is asked for") { asked == listOf(s.id) }
        compose.mainClock.advanceTimeBy(30_000)
        assertTrue(!dismissed, "nothing runs out while there is nothing to see")
        assertNull(stored(s.id)?.seenAt, "what was never on screen was not looked at")
    }

    @Test fun aPhotoThatDidNotArriveCanBeAskedForAgain() {
        val asked = mutableListOf<String>()
        val s = theirs("a1", anna, "the lake", file = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", null, 10, 64, 96, transfer = TransferState.FAILED))
        runBlocking { container.ready.await() }
        compose.setContent { FamilyChatTheme { StatusViewer(anna, onDismiss = { dismissed = true }, load = { asked += it; CompletableDeferred(false) }) } }
        wait("the words about it") { shows("Could not be loaded. Tap to try again.") }
        assertTrue(asked.isEmpty(), "what failed is not asked for again by itself")
        compose.onNodeWithText("Could not be loaded. Tap to try again.").performClick()
        wait("that it is asked for again") { asked == listOf(s.id) }
        assertTrue(!dismissed)
    }

    @Test fun whatTheServerNoLongerHasSaysSo() {
        val s = theirs("a1", anna, "the lake", file = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", null, 10, 64, 96, transfer = TransferState.FAILED, failure = TransferFailure.EXPIRED))
        viewer(anna)
        wait("the words about it") { shows("This status is no longer available.") }
        assertTrue(!shows("Tap to try again"))
        wait("that it does not stay new all day") { stored(s.id)?.seenAt != null }
    }

    @Test fun aPhotoThatCannotBeFetchedIsAskedForOnceAndThenOnlyWhenAsked() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val s = theirs("a1", anna, "the lake", file = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", null, 10, 64, 96))
        // What a broken connection does: on its way, then not, and nothing has come.
        val load: (String) -> kotlinx.coroutines.Deferred<Boolean> = { id ->
            asked += id
            @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
            kotlinx.coroutines.GlobalScope.async {
                container.stories.update(id) { it.copy(attachment = it.attachment!!.copy(transfer = TransferState.IN_PROGRESS)) }
                kotlinx.coroutines.delay(100)
                container.stories.update(id) { it.copy(attachment = it.attachment!!.copy(transfer = TransferState.NONE)) }
                false
            }
        }
        runBlocking { container.ready.await() }
        compose.setContent { FamilyChatTheme { StatusViewer(anna, onDismiss = { dismissed = true }, load = load) } }
        wait("the way to ask again") { shows("Could not be loaded. Tap to try again.") }
        repeat(5) { compose.mainClock.advanceTimeBy(500); Thread.sleep(150) }
        compose.waitForIdle()
        assertEquals(listOf(s.id), asked.toList(), "asked for once, not over and over")
        compose.onNodeWithText("Could not be loaded. Tap to try again.").performClick()
        wait("that it is asked for again") { asked.size == 2 }
    }

    @Test fun aVideoThatCannotBePlayedSaysSoAndDoesNotStayNew() {
        val file = File(ctx().cacheDir, "status-test-bad-$run.mp4").also { it.writeBytes(ByteArray(4000) { 3 }); files += it }
        val s = theirs("a1", anna, "", file = MessageAttachment(AttachmentKind.VIDEO, "video/mp4", null, file.length(), 320, 240, durationMs = 2_000, localPath = file.path, transfer = TransferState.DONE))
        viewer(anna)
        wait("the words about it", 20_000) { shows("This status cannot be shown.") }
        wait("that it does not stay new all day") { stored(s.id)?.seenAt != null }
    }

    @Test fun goingOnToTheNextStatusPutsTheAnswerAway() {
        theirs("a1", anna, "first words", minutesAgo = 20); theirs("a2", anna, "second words", minutesAgo = 10)
        viewer(anna)
        wait("the first") { shows("first words") }
        compose.onNodeWithTag("status-reply-field").performClick().performTextInput("almost")
        compose.onNodeWithTag("status-viewer").performTouchInput { down(Offset(width * 0.85f, height * 0.4f)); up() }
        wait("the second") { shows("second words") }
        compose.onNodeWithTag("status-reply-field").assertIsNotFocused()
        assertTrue(!shows("almost"), "an answer begun for one status is not an answer to the next")
        compose.mainClock.advanceTimeBy(5_300)
        wait("the end, in its time") { dismissed }
    }

    @Test fun aVideoPlaysAndCountsAsLookedAt() {
        val file = File(ctx().cacheDir, "status-test-$run.mp4").also { f ->
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("sample-small.mp4").use { input -> f.outputStream().use { input.copyTo(it) } }
            files += f
        }
        val s = theirs("a1", anna, "", file = MessageAttachment(AttachmentKind.VIDEO, "video/mp4", null, file.length(), 320, 240, durationMs = 2_000, localPath = file.path, transfer = TransferState.DONE))
        viewer(anna)
        wait("the video") { tagged("status-video") }
        try { compose.waitUntil(15_000) { stored(s.id)?.seenAt != null } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("the video never counted as looked at", e) }
        try { compose.waitUntil(20_000) { dismissed } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("it never went on after the video", e) }
    }

    @Test fun withNothingToShowItClosesAtOnce() {
        theirs("a1", anna, "old news", minutesAgo = STORY_MS / 60_000 + 1)
        viewer(anna)
        wait("the end") { dismissed }
    }
}
