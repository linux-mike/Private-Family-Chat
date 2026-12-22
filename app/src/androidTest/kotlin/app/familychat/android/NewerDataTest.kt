package app.familychat.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.familychat.android.data.AppDb
import app.familychat.android.data.RoomMessageStore
import app.familychat.android.ui.onboarding.NewerDataScreen
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.android.update.Updater
import app.familychat.protocol.AppRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * An older version of the app put over a newer one's data: it happened on a real phone (two installs at the same
 * moment), and the app then ended at every start. Now it leaves the data alone and offers the newest version.
 */
class NewerDataTest {
    @get:Rule val compose = createComposeRule()
    private val t = TestDb()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(ctx().cacheDir, "newer-test-${System.nanoTime()}")

    @After fun tearDown() { scope.cancel(); t.delete(); dir.deleteRecursively() }

    /** What a newer app version leaves behind: the same file, marked with a later version. */
    private fun writtenByANewerApp() = runBlocking {
        val db = t.open()
        RoomMessageStore(db).insert(msg("m1", body = "kept"))
        db.close()
        val raw = SQLiteDatabase.openDatabase(ctx().getDatabasePath(t.name).path, t.key.copyOf(), null, SQLiteDatabase.OPEN_READWRITE, { _, _ -> }, null)
        raw.version = AppDb.VERSION + 1
        raw.close()
    }

    @Test fun aPhoneWithoutChatsHasNoVersionAndOpensAsAlways() {
        assertNull(AppDb.storedVersion(ctx(), t.name, t.key))
        assertNotNull(AppDb.openIfReadable(ctx(), t.name, t.key)).close()
    }

    @Test fun whatThisVersionSavedIsReadAgain() = runBlocking {
        val db = t.open()
        RoomMessageStore(db).insert(msg("m1", body = "kept"))
        db.close()
        assertEquals(AppDb.VERSION, AppDb.storedVersion(ctx(), t.name, t.key))
        val again = assertNotNull(AppDb.openIfReadable(ctx(), t.name, t.key))
        assertEquals("kept", RoomMessageStore(again).messages("bob-id").first().single().body)
        again.close()
    }

    @Test fun chatsSavedByANewerVersionAreNotOpened() {
        writtenByANewerApp()
        assertEquals(AppDb.VERSION + 1, AppDb.storedVersion(ctx(), t.name, t.key))
        assertNull(AppDb.openIfReadable(ctx(), t.name, t.key))
    }

    @Test fun chatsSavedByANewerVersionAreStillThereForTheVersionThatCanReadThem() = runBlocking {
        writtenByANewerApp()
        val before = ctx().getDatabasePath(t.name).readBytes()
        assertNull(AppDb.openIfReadable(ctx(), t.name, t.key))
        assertEquals(before.toList(), ctx().getDatabasePath(t.name).readBytes().toList())
        // why the question is asked first: opening it the usual way is what ended the app at every start
        val db = t.open()
        assertFails { RoomMessageStore(db).messages("bob-id").first() }
        db.close()
        // the newer version comes back (here: the mark is set back) and finds everything
        val raw = SQLiteDatabase.openDatabase(ctx().getDatabasePath(t.name).path, t.key.copyOf(), null, SQLiteDatabase.OPEN_READWRITE, { _, _ -> }, null)
        raw.version = AppDb.VERSION
        raw.close()
        val again = assertNotNull(AppDb.openIfReadable(ctx(), t.name, t.key))
        assertEquals("kept", RoomMessageStore(again).messages("bob-id").first().single().body)
        again.close()
    }

    @Test fun aFileThatCannotBeReadIsLeftAloneAndLeftToTheUsualWay() = runBlocking {
        val db = t.open()
        RoomMessageStore(db).insert(msg("m1", body = "kept"))
        db.close()
        val file = ctx().getDatabasePath(t.name)
        val before = file.readBytes()
        assertNull(AppDb.storedVersion(ctx(), t.name, ByteArray(32) { 7 }))   // the wrong key
        assertEquals(before.toList(), file.readBytes().toList())
    }

    private fun updater(offer: AppRelease?, reachable: Boolean = true) = Updater(dir, 10, scope, { 0L },
        release = { if (reachable) offer else throw IOException("no network") },
        download = { _, _, _ -> throw IOException("not in this test") })

    private fun show(u: Updater) = compose.setContent { FamilyChatTheme { NewerDataScreen(u) } }

    @Test fun theScreenSaysWhatHappenedAndOffersTheNewestVersion() {
        show(updater(AppRelease(11, "0.7.1", "00", 5)))
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Update")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Update needed").assertIsDisplayed()
        compose.onNodeWithText("Nothing has been deleted", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Family Chat 0.7.1 is ready on your server.").assertIsDisplayed()
        compose.onNodeWithText("Update").assertIsDisplayed()
    }

    @Test fun whenTheServerHasNothingNewerTheScreenSaysSoAndLooksAgainOnATap() {
        show(updater(null))
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Look again")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Your server offers no newer version right now. Ask whoever looks after it.").assertIsDisplayed()
    }

    @Test fun whenTheServerCannotBeReachedTheScreenSaysSo() {
        show(updater(null, reachable = false))
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Look again")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("The server could not be reached. Try again later.").assertIsDisplayed()
    }
}
