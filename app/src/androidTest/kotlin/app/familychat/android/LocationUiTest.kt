package app.familychat.android

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.familychat.android.ui.chat.ShareAction
import app.familychat.android.ui.chat.ShareBody
import app.familychat.android.ui.chat.drawn
import app.familychat.android.ui.chat.selectionActions
import app.familychat.android.ui.map.LiveDurationDialog
import app.familychat.android.ui.map.jpegWithin
import app.familychat.android.ui.map.mapUserAgent
import app.familychat.android.ui.map.tileRequest
import app.familychat.android.ui.map.TileSource
import app.familychat.android.ui.map.providersFor
import app.familychat.android.ui.map.positionProblem
import app.familychat.android.ui.map.liveNoticeAllowed
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.geo.TileId
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.MAX_MAP_BYTES
import app.familychat.protocol.Share
import app.familychat.protocol.SharedLocation
import app.familychat.protocol.b64
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A place in a chat: what its card shows, and how the map pictures are asked for. */
class LocationUiTest {
    @get:Rule val compose = createComposeRule()
    private val NOW = 1_798_135_200_000   // 24 Dec 2026, 18:00 UTC
    private fun picture(): String {
        val b = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray().b64()
    }

    private fun show(m: ChatMessage): MutableList<ShareAction> {
        val done = mutableListOf<ShareAction>()
        compose.setContent {
            FamilyChatTheme {
                ShareBody(m, "me-id", { it }, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant, { false },
                    onAction = { done += it }, zone = ZoneOffset.UTC, locale = Locale.US, now = NOW)
            }
        }
        return done
    }
    private fun none(text: String) = assertEquals(0, compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size, text)

    @Test fun aPlaceIsDrawnAsItsMapAndATapOpensTheMap() {
        val m = msg("l1").copy(share = Share(location = SharedLocation(48.8584, 2.2945, name = "Eiffel Tower", map = picture())))
        assertTrue(drawn(m.share))
        val done = show(m)
        compose.onNodeWithText("Eiffel Tower").assertIsDisplayed()
        compose.onNodeWithText("© OpenStreetMap contributors").assertIsDisplayed()   // whose map it is stands on every picture of it
        compose.onNodeWithContentDescription("Show on the map").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.OpenMap), done)
        none("Stop sharing")
    }

    @Test fun aPlaceWithoutAPictureCanStillBeOpened() {
        val done = show(msg("l1").copy(share = Share(location = SharedLocation(48.8584, 2.2945))))
        compose.onNodeWithText("Location").assertIsDisplayed()
        none("© OpenStreetMap contributors")
        compose.onNodeWithContentDescription("Show on the map").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.OpenMap), done)
    }

    @Test fun onesOwnLivePlaceSaysHowLongItRunsAndCanBeStopped() {
        val m = msg("l1", outgoing = true).copy(share = Share(location = SharedLocation(48.0, 11.0, liveUntil = NOW + 30 * 60_000, map = picture())))
        val done = show(m)
        compose.onNodeWithText("Live until 6:30 PM").assertIsDisplayed()
        compose.onNodeWithText("Stop sharing").performClick()
        assertEquals(listOf<ShareAction>(ShareAction.StopLive), done)
    }

    @Test fun someoneElsesLivePlaceCannotBeStoppedFromHere() {
        show(msg("l1").copy(share = Share(location = SharedLocation(48.0, 11.0, liveUntil = NOW + 30 * 60_000, at = NOW - 120_000))))
        compose.onNodeWithText("Live until 6:30 PM").assertIsDisplayed()
        compose.onNodeWithText("Updated 5:58 PM").assertIsDisplayed()
        none("Stop sharing")
    }

    @Test fun aLivePlaceThatIsOverSaysSo() {
        show(msg("l1", outgoing = true).copy(share = Share(location = SharedLocation(48.0, 11.0, liveUntil = NOW - 1))))
        compose.onNodeWithText("Live location ended").assertIsDisplayed()
        none("Stop sharing")
    }

    @Test fun howLongToShareIsChosenFromThreeTimes() {
        val picked = mutableListOf<Long>()
        compose.setContent { FamilyChatTheme { LiveDurationDialog(onDismiss = {}) { picked += it } } }
        compose.onNodeWithText("15 minutes").performClick()
        compose.onNodeWithText("1 hour").performClick()
        compose.onNodeWithText("8 hours").performClick()
        assertEquals(listOf(15 * 60_000L, 3_600_000L, 8 * 3_600_000L), picked)
    }

    @Test fun mapPicturesAreAskedForUnderTheAppsOwnNameAndMayComeFromTheCache() {
        // the map service's rules: its address as given, an own name that says who is asking, and never "skip the cache"
        val r = tileRequest("https://tile.example.org/{z}/{x}/{y}.png", TileId(15, 17602, 10748), "FamilyChat/0.9.1 (app.familychat.android)")
        assertEquals("https://tile.example.org/15/17602/10748.png", r.url.toString())
        assertEquals("FamilyChat/0.9.1 (app.familychat.android)", r.header("User-Agent"))
        assertNull(r.header("Cache-Control")); assertNull(r.header("Pragma")); assertNull(r.header("Referer"))
        assertTrue(Regex("FamilyChat/[0-9][0-9.]* \\(.+\\)").matches(mapUserAgent()), mapUserAgent())
    }

    @Test fun thePictureOfAMapIsMadeSmallEnoughToTravelInAMessage() {
        // the hardest case for a picture: nothing but noise
        val noise = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
        val rnd = java.util.Random(7)
        for (y in 0 until 240) for (x in 0 until 480) noise.setPixel(x, y, rnd.nextInt() or (0xFF shl 24))
        val bytes = jpegWithin(noise, MAX_MAP_BYTES)
        assertTrue(bytes != null && bytes.size in 1..MAX_MAP_BYTES, "${bytes?.size}")
        assertTrue(Share(location = SharedLocation(1.0, 2.0, map = bytes!!.b64())).sanitized()!!.location!!.map != null)
    }

    @Test fun aPlaceCanBePassedOnButNotEdited() {
        val place = msg("l", outgoing = true).copy(share = Share(location = SharedLocation(1.0, 2.0)))
        val a = selectionActions(listOf(place), now = 0, editWindowMs = 10_000_000, deleteWindowMs = 10_000_000, canSend = true)
        assertTrue(a.forward); assertFalse(a.edit); assertTrue(a.deleteForEveryone)
    }

    @Test fun aLivePlaceThatIsStoppedSaysSoAtOnce() {
        // as it happens in the app: the card is on screen, then the sharing is stopped — its end becomes "now"
        val m = androidx.compose.runtime.mutableStateOf(
            msg("l1", outgoing = true).copy(share = Share(location = SharedLocation(48.0, 11.0, liveUntil = System.currentTimeMillis() + 600_000))))
        compose.setContent {
            FamilyChatTheme {
                ShareBody(m.value, "me-id", { it }, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant, { false }, onAction = {})
            }
        }
        compose.onNodeWithText("Stop sharing").assertIsDisplayed()
        Thread.sleep(2_500)   // the card has been on screen for a while: what it knew as "now" is old
        compose.runOnIdle { m.value = m.value.copy(share = Share(location = SharedLocation(48.0, 11.0, liveUntil = System.currentTimeMillis()))) }
        compose.waitUntil(1_000) { compose.onAllNodes(hasText("Live location ended")).fetchSemanticsNodes().isNotEmpty() }
        none("Stop sharing")
    }

    @Test fun mapPicturesAreFetchedFewAtATimeAndWhatIsNoLongerLookedAtIsNotFetched() {
        val running = java.util.concurrent.atomic.AtomicInteger(); val most = java.util.concurrent.atomic.AtomicInteger()
        val fetched = java.util.Collections.synchronizedList(mutableListOf<TileId>())
        val source = TileSource(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext, fetcher = { id ->
            most.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
            Thread.sleep(150); fetched += id; running.decrementAndGet()
            Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565)
        })
        val first = (0 until 20).map { TileId(10, it, 0) }
        val then = (0 until 6).map { TileId(11, it, 0) }
        source.show(first)      // a map on screen …
        Thread.sleep(50)
        source.show(then)       // … zoomed before its pictures were there
        val deadline = System.currentTimeMillis() + 5_000
        while (!fetched.containsAll(then) && System.currentTimeMillis() < deadline) Thread.sleep(50)
        Thread.sleep(400)
        assertTrue(fetched.containsAll(then), "what is on screen is fetched")
        assertTrue(most.get() <= 4, "never more than four requests at a time, as the map service asks: ${most.get()}")
        assertTrue(fetched.count { it.z == 10 } <= 4, "what is no longer on screen is not fetched: ${fetched.count { it.z == 10 }}")
    }

    @Test fun aRunningLivePlaceDoesNotPretendItsPictureShowsWhereThePersonIsNow() {
        // the picture was made when the sharing began; where the person is now is on the map behind it
        show(msg("l1").copy(share = Share(location = SharedLocation(48.0, 11.0, liveUntil = NOW + 30 * 60_000, at = NOW - 60_000, map = picture()))))
        compose.onNodeWithText("View live location").assertIsDisplayed()
    }

    @Test fun thePhonesOwnWaysOfFindingItsPositionAreAllAsked() {
        // switched-off ones too: they report once they are switched on. Satellites only with the precise permission.
        assertEquals(listOf("gps", "network", "fused"), providersFor(listOf("passive", "network", "fused", "gps"), fine = true))
        assertEquals(listOf("network", "fused"), providersFor(listOf("passive", "network", "fused", "gps"), fine = false))
        assertEquals(listOf("gps"), providersFor(listOf("gps", "passive"), fine = true))
        assertEquals(emptyList(), providersFor(listOf("gps", "passive"), fine = false))
    }

    @Test fun whyNoPositionComesIsSaid() {
        assertEquals(R.string.location_no_permission, positionProblem(granted = false, locationOn = true, anyProvider = true))
        assertEquals(R.string.location_switched_off, positionProblem(granted = true, locationOn = false, anyProvider = true))
        assertEquals(R.string.location_no_source, positionProblem(granted = true, locationOn = true, anyProvider = false))
        assertNull(positionProblem(granted = true, locationOn = true, anyProvider = true))
    }

    @Test fun liveSharingNeedsItsNotice() {
        // whoever shares where they are must be able to see that they do: no notification, no live sharing
        assertTrue(liveNoticeAllowed(notificationsOn = true, channelImportance = null))
        assertTrue(liveNoticeAllowed(notificationsOn = true, channelImportance = android.app.NotificationManager.IMPORTANCE_LOW))
        assertFalse(liveNoticeAllowed(notificationsOn = false, channelImportance = null))
        assertFalse(liveNoticeAllowed(notificationsOn = true, channelImportance = android.app.NotificationManager.IMPORTANCE_NONE))
    }
}
