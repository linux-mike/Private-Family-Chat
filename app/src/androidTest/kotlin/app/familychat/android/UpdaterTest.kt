package app.familychat.android

import app.familychat.android.update.UpdateState
import app.familychat.android.update.Updater
import app.familychat.protocol.AppRelease
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Finding, fetching and checking a newer app. Nothing here is installed: that is Android's part. */
class UpdaterTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(ctx().cacheDir, "update-test-${System.nanoTime()}")
    private val apk = ByteArray(200_000) { (it * 13).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val newer = AppRelease(7, "0.6.0", sha(apk), apk.size.toLong())
    private var asked = 0

    @After fun tearDown() { scope.cancel(); dir.deleteRecursively() }

    private fun updater(offer: AppRelease?, served: ByteArray? = apk, own: Int = 6, now: () -> Long = { 0L }) = Updater(
        dir, own, scope, now,
        release = { asked++; offer },
        download = { to, max, progress ->
            val b = served ?: throw IOException("no network")
            if (b.size > max) throw IOException("too large")
            to.writeBytes(b); progress(b.size.toLong())
        },
    )

    private fun settled(u: Updater) = runBlocking { withTimeout(5000) { u.state.first { it !is UpdateState.Downloading } } }

    @Test fun nothingNewerMeansNothingIsOffered() = runBlocking {
        val u = updater(offer = newer.copy(versionCode = 6))
        assertEquals(false, u.check())
        assertEquals(UpdateState.None, u.state.value)
        assertEquals(false, updater(offer = null).check())
    }

    @Test fun aNewerVersionIsOfferedThenFetchedAndChecked() = runBlocking {
        val u = updater(offer = newer)
        assertEquals(true, u.check())
        assertEquals(UpdateState.Available(newer), u.state.value)
        u.fetch()
        assertEquals(UpdateState.Ready(newer), settled(u))
        assertTrue(u.file.readBytes().contentEquals(apk))
    }

    @Test fun openingTheAppAsksTheServerEvenIfItWasAskedNotLongAgo() = runBlocking {
        var now = 0L
        var offer: AppRelease? = null
        val u = Updater(dir, 6, scope, { now }, release = { asked++; offer }, download = { _, _, _ -> })
        assertEquals(false, u.check())                      // in the background, an hour ago: nothing newer
        now += 3600_000; offer = newer                      // meanwhile a version was published
        assertEquals(false, u.check(), "the background does not ask again so soon")
        assertEquals(1, asked)
        assertEquals(true, u.check(opened = true), "whoever opens the app sees what there is")
        assertEquals(UpdateState.Available(newer), u.state.value)
        assertEquals(2, asked)
    }

    @Test fun comingBackToTheAppWithinAMomentDoesNotAskAgain() = runBlocking {
        var now = 0L
        val u = updater(offer = newer, now = { now })
        u.check(opened = true); now += 5_000; u.check(opened = true)   // back from the camera, from a photo, from a call
        assertEquals(1, asked)
        now += 60_000; u.check(opened = true)
        assertEquals(2, asked)
    }

    @Test fun aDownloadThatDoesNotMatchIsThrownAway() = runBlocking {
        val u = updater(offer = newer, served = apk.copyOf().also { it[5] = 0 })
        u.check(); u.fetch()
        assertIs<UpdateState.Failed>(settled(u))
        assertFalse(u.file.exists(), "a file that failed the check must not stay around to be installed")
    }

    @Test fun aDownloadThatFailsCanBeTriedAgain() = runBlocking {
        var served: ByteArray? = null
        val u = Updater(dir, 6, scope, { 0L }, release = { newer }, download = { to, _, _ -> to.writeBytes(served ?: throw IOException("no network")) })
        u.check(); u.fetch()
        assertIs<UpdateState.Failed>(settled(u))
        served = apk
        u.fetch()
        assertEquals(UpdateState.Ready(newer), settled(u))
    }

    @Test fun aFileFetchedEarlierIsFoundAgainAndAnOutdatedOneIsCleared() = runBlocking {
        val first = updater(offer = newer)
        first.check(); first.fetch(); settled(first)
        // the app was closed and opened again
        val again = updater(offer = newer)
        again.check()
        assertEquals(UpdateState.Ready(newer), again.state.value)
        // … and after the update was installed, the file is of no use any more
        val updated = updater(offer = newer, own = 7)
        updated.check()
        assertEquals(UpdateState.None, updated.state.value)
        assertFalse(updated.file.exists())
    }

    @Test fun theServerIsNotAskedAgainRightAway() = runBlocking {
        var time = 0L
        val u = updater(offer = null, now = { time })
        u.check(); u.check(); u.check()
        assertEquals(1, asked)
        time += 6 * 3600_000L + 1
        u.check()
        assertEquals(2, asked)
        u.check(force = true)
        assertEquals(3, asked)
    }

    @Test fun lookingAgainWhileTheFileIsOnItsWayLeavesItAlone() = runBlocking {
        // "Update" is tapped while the server is being asked once more (Settings, or the app coming to the front).
        val secondAnswer = CompletableDeferred<Unit>(); val restOfFile = CompletableDeferred<Unit>()
        var calls = 0
        val u = Updater(dir, 6, scope, { 0L },
            release = { if (++calls == 2) secondAnswer.await(); newer },
            download = { to, _, progress ->
                to.writeBytes(apk.copyOf(1000)); progress(1000)
                restOfFile.await()
                to.writeBytes(apk); progress(apk.size.toLong())
                yield()
            })
        u.check()
        val looking = scope.async { u.check(force = true) }
        withTimeout(5000) { while (calls < 2) delay(10) }
        u.fetch()
        withTimeout(5000) { u.state.first { it is UpdateState.Downloading && it.fraction > 0f } }
        secondAnswer.complete(Unit)
        assertEquals(true, withTimeout(5000) { looking.await() })
        assertIs<UpdateState.Downloading>(u.state.value, "the answer is the version already on its way")
        restOfFile.complete(Unit)
        assertEquals(UpdateState.Ready(newer), settled(u))
    }

    @Test fun aFetchThatWasOvertakenNeverWritesItsStateOrFile() = runBlocking {
        // The server offers a newer one still while the first is on its way; the first stream ends later.
        val newest = AppRelease(8, "0.6.1", sha(apk.copyOf(1000)), 1000)
        val restOfFile = CompletableDeferred<Unit>()
        var offer = newer
        val u = Updater(dir, 6, scope, { 0L }, release = { offer },
            download = { to, _, progress -> to.writeBytes(apk.copyOf(500)); progress(500); restOfFile.await(); to.writeBytes(apk); progress(apk.size.toLong()) })
        u.check(); u.fetch()
        withTimeout(5000) { u.state.first { it is UpdateState.Downloading && it.fraction > 0f } }
        offer = newest
        u.check(force = true)
        assertEquals(UpdateState.Available(newest), u.state.value)
        restOfFile.complete(Unit)
        delay(500)
        assertEquals(UpdateState.Available(newest), u.state.value, "the overtaken fetch must not say anything any more")
        assertFalse(u.file.exists())
    }

    @Test fun fetchingTakesWhatTheServerOffersNow() = runBlocking {
        // A corrected version was published after this phone last asked: "Update" and "Try again" get that one.
        val other = ByteArray(150_000) { (it * 7).toByte() }
        val newest = AppRelease(8, "0.6.1", sha(other), other.size.toLong())
        var offer = newer; var served = apk
        val u = Updater(dir, 6, scope, { 0L }, release = { offer }, download = { to, _, _ -> to.writeBytes(served) })
        u.check()
        offer = newest; served = other
        u.fetch()
        assertEquals(UpdateState.Ready(newest), settled(u))
        assertTrue(u.file.readBytes().contentEquals(other))
    }

    @Test fun aFetchFindingNothingNewerAnyMoreOffersNothing() = runBlocking {
        var offer: AppRelease? = newer
        val u = Updater(dir, 6, scope, { 0L }, release = { offer }, download = { to, _, _ -> to.writeBytes(apk) })
        u.check()
        offer = null   // the owner took the version back
        u.fetch()
        assertEquals(UpdateState.None, settled(u))
    }

    @Test fun aFetchedFileThatIsGoneIsOfferedAgain() = runBlocking {
        // Android empties the cache when the phone is full; so does "Clear cache".
        val u = updater(offer = newer)
        u.check(); u.fetch()
        assertEquals(UpdateState.Ready(newer), settled(u))
        u.file.delete()
        assertFalse(u.install(ctx()))
        assertEquals(UpdateState.Available(newer), u.state.value)
        // … and looking again notices it too
        u.fetch(); settled(u); u.file.delete()
        u.check(force = true)
        assertEquals(UpdateState.Available(newer), u.state.value)
    }

    @Test fun aServerThatCannotBeReachedChangesNothing() = runBlocking {
        val u = Updater(dir, 6, scope, { 0L }, release = { throw IOException("offline") }, download = { _, _, _ -> })
        assertNull(u.check())
        assertEquals(UpdateState.None, u.state.value)
    }
}
