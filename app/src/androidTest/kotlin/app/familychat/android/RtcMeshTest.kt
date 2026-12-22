package app.familychat.android

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.call.RtcMedia
import app.familychat.android.call.groupCapture
import app.familychat.android.call.groupRelayUrls
import app.familychat.core.call.MediaEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A group's call is a mesh: each phone holds one connection per other phone. Three real WebRTC ends on this device
 * find each other (directly — no server is needed for this), one of them leaves, and the other two go on.
 */
class RtcMeshTest {
    @Test fun threeEndsAllReachEachOtherAndOneLeavingLeavesTheRestConnected() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FamilyChatApp>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        val callId = UUID.randomUUID().toString()
        val ends = listOf("a", "b", "c").associateWith { RtcMedia(app, { null }, { false }) }
        val connected = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val failed = ConcurrentHashMap.newKeySet<String>()
        fun link(from: String, to: String) = connected.getOrPut("$from>$to") { CompletableDeferred() }
        val pumps: List<Job> = ends.map { (name, end) ->
            launch { end.events.collect { e -> when (e) {
                is MediaEvent.LocalCandidates -> ends.getValue(e.peerUserId).addCandidates(callId, name, e.candidates)
                is MediaEvent.Connected -> link(name, e.peerUserId).complete(Unit)
                is MediaEvent.Failed -> failed += "$name>${e.peerUserId}"
            } } }
        }
        suspend fun connect(x: String, y: String) {
            val offer = ends.getValue(x).createOffer(callId, y, video = false)
            ends.getValue(x).acceptAnswer(callId, y, ends.getValue(y).acceptOffer(callId, x, offer, video = false))
        }
        try {
            for (end in ends.values) end.startLocal(callId, video = false)
            connect("a", "b"); connect("a", "c"); connect("b", "c")
            for ((x, y) in listOf("a" to "b", "b" to "a", "a" to "c", "c" to "a", "b" to "c", "c" to "b"))
                assertTrue(withTimeoutOrNull(40_000) { link(x, y).await() } != null, "$x never reached $y (reached: ${connected.filterValues { it.isCompleted }.keys})")
            // One leaves: its two connections end, the third one is untouched.
            ends.getValue("c").close(callId)
            ends.getValue("a").closePeer(callId, "c"); ends.getValue("b").closePeer(callId, "c")
            delay(4000)
            assertTrue(failed.none { it == "a>b" || it == "b>a" }, "a connection that was not closed broke: $failed")
            // … and what arrives for the one who left changes nothing any more.
            ends.getValue("a").addCandidates(callId, "c", emptyList())
            assertEquals(emptyMap(), ends.getValue("c").remoteVideos.value)
        } finally {
            pumps.forEach { it.cancel() }
            for (end in ends.values) end.close(callId)
        }
        delay(600)
        for (end in ends.values) { assertNull(end.localVideo.value); assertEquals(emptyMap(), end.remoteVideos.value) }
    }

    @Test fun aGroupCallAsksTheRelayOverUdpOnly() {
        assertEquals(listOf("turn:relay.example:3479?transport=udp", "turn:relay.example:3479"),
            groupRelayUrls(listOf("turn:relay.example:3479?transport=udp", "turn:relay.example:3479?transport=tcp", "turn:relay.example:3479", "turns:relay.example:5349?transport=TCP")))
    }

    /** The camera is only restarted when the size has to change, not each time someone comes or goes. */
    @Test fun thePictureGetsSmallerFromFourConnections() {
        // Two people in a group's call see each other as sharply as in a call between two.
        assertEquals(listOf(Triple(1280, 720, 30), Triple(1280, 720, 30)), listOf(0, 1).map { groupCapture(it) })
        assertEquals(listOf(Triple(640, 360, 24), Triple(640, 360, 24), Triple(480, 270, 15), Triple(480, 270, 15)), listOf(2, 3, 4, 7).map { groupCapture(it) })
    }
}
