package app.familychat.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.call.CallService
import app.familychat.android.call.Calls
import app.familychat.android.call.RtcMedia
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import app.familychat.core.call.MediaEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.VideoSink
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * The real thing: this device's screen, captured with Android's pass for it while the call service says so, sent
 * over a real connection between two ends on this device, and arriving there as pictures shaped like the screen.
 * Needs a device that hands a test the pass without a person pressing "Start" (it is skipped otherwise).
 */
class ScreenCaptureTest {
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    /** Android's pass for showing the screen, asked for the way the call screen does. */
    private fun pass(app: FamilyChatApp): Intent? {
        shell("appops set ${app.packageName} PROJECT_MEDIA allow")
        Thread.sleep(500)
        val got = CompletableDeferred<Intent?>()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { act ->
                val ask = act.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()
                act.activityResultRegistry.register("screen-pass", ActivityResultContracts.StartActivityForResult()) { r ->
                    got.complete(r.data.takeIf { r.resultCode == Activity.RESULT_OK })
                }.launch(ask)
            }
            return runBlocking { withTimeoutOrNull(8_000) { got.await() } }
        } finally { runCatching { scenario.close() } }
    }

    /** The one end ([a]) is about to show this device's screen to the other ([b]); [frames]: the pictures that arrived there. */
    private class Ends(val app: FamilyChatApp, val calls: Calls, val callId: String, val a: RtcMedia, val b: RtcMedia, val pass: Intent,
                       val frames: CopyOnWriteArrayList<Pair<Int, Int>>, val ended: AtomicInteger) {
        suspend fun show() {
            assertTrue("Android lets the call service say that the screen is shown", calls.screenService())
            a.screenGrant = pass
            assertTrue("the screen is shown", a.setScreen(callId, true))
        }
    }

    private fun connected(then: suspend Ends.() -> Unit) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        app.container.ready.await()
        val calls = app.container.calls
        assumeTrue("a call is going on", calls.state.value == null)
        val pass = pass(app)
        assumeTrue("this device gives a test no pass for its screen", pass != null)

        val callId = UUID.randomUUID().toString()
        val a = RtcMedia(app, { null }, { false })
        val b = RtcMedia(app, { null }, { false })
        val aConnected = CompletableDeferred<Unit>(); val bConnected = CompletableDeferred<Unit>()
        val pumps = listOf(
            launch { a.events.collect { e -> when (e) {
                is MediaEvent.LocalCandidates -> b.addCandidates(callId, "a", e.candidates)
                is MediaEvent.Connected -> aConnected.complete(Unit)
                is MediaEvent.Failed -> aConnected.completeExceptionally(AssertionError("the one end failed"))
            } } },
            launch { b.events.collect { e -> when (e) {
                is MediaEvent.LocalCandidates -> a.addCandidates(callId, "b", e.candidates)
                is MediaEvent.Connected -> bConnected.complete(Unit)
                is MediaEvent.Failed -> bConnected.completeExceptionally(AssertionError("the other end failed"))
            } } },
        )
        val frames = CopyOnWriteArrayList<Pair<Int, Int>>()
        val sink = VideoSink { f -> frames += f.rotatedWidth to f.rotatedHeight }
        val ended = AtomicInteger()
        a.onScreenEnded = { ended.incrementAndGet() }
        // The call service runs as long as there is a call: this stands for one.
        val now = System.currentTimeMillis()
        calls.state.value = CallState(callId, "b", outgoing = true, video = false, phase = CallPhase.ACTIVE, startedAt = now, connectedAt = now)
        try {
            CallService.start(app)
            val offer = a.createOffer(callId, "b", video = false)
            a.acceptAnswer(callId, "b", b.acceptOffer(callId, "a", offer, video = false))
            assertNotNull("the two ends did not connect", withTimeoutOrNull(30_000) { aConnected.await(); bConnected.await() })
            val theirs = withTimeoutOrNull(5_000) { b.remoteVideo.first { it != null } }
            assertNotNull("a picture was arranged from the start", theirs)
            theirs!!.addSink(sink)
            Ends(app, calls, callId, a, b, pass!!, frames, ended).then()
        } finally {
            runCatching { b.remoteVideo.value?.removeSink(sink) }
            pumps.forEach { it.cancel() }
            a.close(callId); b.close(callId)
            calls.state.value = null
            shell("cmd statusbar collapse")
            shell("appops set ${app.packageName} PROJECT_MEDIA default")
        }
    }

    @Test fun theScreenArrivesAtTheOtherEndAsLongAsItIsShown() = connected {
        assertFalse("without a pass nothing is shown", a.setScreen(callId, true))
        show()
        assertNull("one does not watch one's own screen within itself", a.localVideo.value)
        val moved = withTimeoutOrNull(20_000) {
            while (frames.size < 3) { shell("cmd statusbar expand-notifications"); delay(700); shell("cmd statusbar collapse"); delay(700) }
            true
        }
        assertNotNull("pictures of the screen arrive at the other end: ${frames.size}", moved)
        val (w, h) = frames.last()
        val screen = app.resources.displayMetrics
        val wide = maxOf(screen.widthPixels, screen.heightPixels).toFloat() / minOf(screen.widthPixels, screen.heightPixels)
        assertTrue("they are shaped like the screen (${screen.widthPixels}x${screen.heightPixels}), not like a camera picture: ${w}x$h",
            abs(maxOf(w, h).toFloat() / minOf(w, h) - wide) < 0.25f && (w > h) == (screen.widthPixels > screen.heightPixels))
        assertTrue("and big enough to read: ${w}x$h", minOf(w, h) >= 480)

        assertTrue(a.setScreen(callId, false))
        delay(1_500)
        val then = frames.size
        shell("cmd statusbar expand-notifications"); delay(800); shell("cmd statusbar collapse"); delay(1_500)
        assertTrue("nothing of the screen goes out any more: ${frames.size - then} pictures since", frames.size - then <= 1)
        assertEquals("stopping it oneself is not Android ending it", 0, ended.get())
        assertFalse("a pass is good for one showing", a.setScreen(callId, true))
    }

    /** Whoever joins a call late, or lost a picture on the way, must not look at nothing until something moves. */
    @Test fun aScreenOnWhichNothingMovesIsStillSent() = connected {
        show()
        // Nothing but one colour, without the bars at the edges (in which a clock runs): a screen that stands still.
        val still = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            still.onActivity { act ->
                act.setContentView(android.view.View(act).apply { setBackgroundColor(android.graphics.Color.DKGRAY) })
                act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                androidx.core.view.WindowCompat.getInsetsController(act.window, act.window.decorView).apply {
                    systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                }
            }
            delay(4_000)   // what showing it stirred up has settled
            val then = frames.size
            delay(6_000)
            assertTrue("pictures keep coming while the screen stands still: ${frames.size - then} in six seconds", frames.size - then >= 3)
        } finally { runCatching { still.close() } }
    }

    /** Not every Android ends the showing by itself when the screen goes dark: nothing of a locked phone is to go out. */
    @Test fun aScreenThatGoesDarkEndsTheShowing() = connected {
        show()
        delay(1_000)
        try {
            shell("input keyevent KEYCODE_SLEEP")
            assertNotNull("the call is told that the showing is over", withTimeoutOrNull(8_000) { while (ended.get() == 0) delay(100); true })
        } finally { shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard"); delay(1_000) }
    }

    @Test fun aCallThatEndsLetsGoOfTheScreenAtOnce() = connected {
        show()
        delay(500)
        assertTrue("Android knows of the showing", app.packageName in shell("dumpsys media_projection"))
        a.close(callId)
        assertNotNull("and of its end: ${shell("dumpsys media_projection")}", withTimeoutOrNull(5_000) { while (app.packageName in shell("dumpsys media_projection")) delay(200); true })
        assertEquals("ending the call is not Android ending the showing", 0, ended.get())
    }

    @Test fun aScreenThatIsTurnedIsSentTurned() = connected {
        show()
        // Something that turns with the device stands in front (the home screen does not).
        val front = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            assertNotNull("pictures arrive", withTimeoutOrNull(10_000) { while (frames.isEmpty()) delay(200); true })
            delay(1_500)
            assertTrue("upright to begin with: ${frames.lastOrNull()}", frames.last().let { it.first < it.second })
            shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1")
            assertNotNull("the pictures lie on their side like the screen: ${frames.lastOrNull()}",
                withTimeoutOrNull(12_000) { while (frames.last().let { it.first <= it.second }) delay(200); true })
            val (w, h) = frames.last()
            assertTrue("and are as big as before: ${w}x$h", minOf(w, h) >= 480)
        } finally {
            shell("settings put system user_rotation 0"); delay(1_500)
            runCatching { front.close() }
        }
    }
}
