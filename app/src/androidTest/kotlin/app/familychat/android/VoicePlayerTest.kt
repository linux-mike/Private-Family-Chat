package app.familychat.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.media.VoicePlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

/** Playing voice messages: from any place, at three speeds, and one after the other. */
@RunWith(AndroidJUnit4::class)
class VoicePlayerTest {
    private val player = VoicePlayer(ctx(), earSensor = false)   // where the phone is held is said by the tests, not by where the test phone lies
    private val made = mutableListOf<File>()
    private fun <T> main(block: () -> T): T { var r: T? = null; InstrumentationRegistry.getInstrumentation().runOnMainSync { r = block() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun waitFor(what: String, ms: Long = 8_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!main(done)) { assertTrue("waited in vain: $what", System.currentTimeMillis() < end); Thread.sleep(50) }
    }

    /** A tone of [seconds] as a WAV file: something every phone can play. */
    private fun tone(seconds: Double): File {
        val rate = 16_000
        val samples = (rate * seconds).toInt()
        val b = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(samples * 2)
        for (i in 0 until samples) b.putShort((sin(i * 2 * Math.PI * 440 / rate) * 3000).toInt().toShort())
        return File(ctx().cacheDir, "tone-${System.nanoTime()}.wav").apply { writeBytes(b.array()); made += this }
    }

    @After fun tidy() { main { player.stop() }; made.forEach { it.delete() } }

    @Test fun aMessageStartsWhereItIsToldAndSaysWhoseItIs() {
        val file = tone(3.0)
        val started = mutableListOf<VoicePlayer.Track>()
        val track = VoicePlayer.Track("bob-id", "m1", "Bob")
        main { player.onStarted = { started += it }; player.toggle(file.path, track, from = 0.5f) }
        val now = main { player.now.value }!!
        assertTrue(now.playing); assertEquals(track, now.track); assertEquals(1f, now.speed)
        assertTrue("about 3 s long: ${now.durationMs}", now.durationMs in 2800..3200)
        assertTrue("begins in the middle: ${now.positionMs}", now.positionMs in 1300..1700)
        assertEquals(listOf(track), started)
        // Tapped again it pauses, and goes on from there — without counting as started a second time.
        main { player.toggle(file.path, track) }
        assertFalse(main { player.now.value }!!.playing)
        main { player.toggle(file.path, track) }
        assertTrue(main { player.now.value }!!.playing)
        assertEquals(1, started.size)
        // Moved while it plays: it goes on from the new place.
        main { player.toggle(file.path, track, from = 0.1f) }
        val moved = main { player.tick(); player.now.value }!!
        assertTrue(moved.playing); assertTrue("near the beginning: ${moved.positionMs}", moved.positionMs < 900)
    }

    /** A real recording, as the app makes them: compressed sound, where moving about is harder for the phone than in a plain tone. */
    @Test fun aRecordedMessageGoesToThePlaceThatWasChosenPausedOrPlaying() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(ctx().packageName, android.Manifest.permission.RECORD_AUDIO)
        val files = app.familychat.android.media.MediaFiles(ctx())
        val recorder = app.familychat.android.media.VoiceRecorder(ctx(), files)
        assertTrue(recorder.start()); Thread.sleep(30200)
        val file = recorder.stop()!!.file.also { made += it }
        val track = VoicePlayer.Track("bob-id", "m1", "Bob")
        fun position(): Int { Thread.sleep(700); return main { player.tick(); player.now.value }!!.positionMs }
        val length = main { player.toggle(file.path, track, from = 0.1f); player.now.value }!!.durationMs
        assertTrue("about 30 s long: $length", length in 28000..32000)
        position().let { assertTrue("near the start: $it of $length", it in (length / 10)..(length / 10 + 1800)) }
        // paused, then moved to the middle: it plays from there
        main { player.toggle(file.path, track); player.toggle(file.path, track, from = 0.5f) }
        assertTrue(main { player.now.value }!!.playing)
        position().let { assertTrue("from the middle after a pause: $it of $length", it in (length / 2)..(length / 2 + 1800)) }
        // moved back while it plays
        main { player.toggle(file.path, track, from = 0.2f) }
        position().let { assertTrue("back while playing: $it of $length", it in (length / 5)..(length / 5 + 1800)) }
        // and forward while it plays
        main { player.toggle(file.path, track, from = 0.7f) }
        position().let { assertTrue("forward while playing: $it of $length", it in (length * 7 / 10)..(length * 7 / 10 + 1800)) }
        assertTrue(main { player.now.value }!!.playing)
    }

    /** What the phone says about the sound this app is playing right now: for the loudspeaker (media) or for the ear (a call's kind of sound). */
    private fun usage(): Int? = ctx().getSystemService(android.media.AudioManager::class.java).activePlaybackConfigurations
        .map { it.audioAttributes.usage }.firstOrNull { it == android.media.AudioAttributes.USAGE_MEDIA || it == android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION }

    @Test fun heldToTheEarItGoesOnInTheEarpieceAndTakenAwayOnTheLoudspeakerAgain() {
        val file = tone(6.0)
        val started = mutableListOf<VoicePlayer.Track>()
        val track = VoicePlayer.Track("bob-id", "m1", "Bob")
        main { player.onStarted = { started += it }; player.nextSpeed(); player.toggle(file.path, track) }   // at 1.5×
        waitFor("the loudspeaker") { usage() == android.media.AudioAttributes.USAGE_MEDIA }
        assertFalse(main { player.now.value }!!.atEar)
        Thread.sleep(600)
        main { player.setAtEar(true) }
        val near = main { player.tick(); player.now.value }!!
        assertTrue(near.atEar); assertTrue(near.playing); assertEquals(track, near.track); assertEquals(1.5f, near.speed)
        assertTrue("it goes on where it was: ${near.positionMs}", near.positionMs in 500..2500)
        waitFor("the earpiece") { usage() == android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION }
        Thread.sleep(500)
        main { player.setAtEar(false) }
        val away = main { player.tick(); player.now.value }!!
        assertFalse(away.atEar); assertTrue(away.playing)
        assertTrue("and on from there: ${away.positionMs}", away.positionMs in near.positionMs..(near.positionMs + 2500))
        waitFor("the loudspeaker again") { usage() == android.media.AudioAttributes.USAGE_MEDIA }
        assertEquals("moving the phone about is not starting the message again", 1, started.size)
        main { player.nextSpeed(); player.nextSpeed() }   // back to 1× for the tests that follow
    }

    /** Several voice messages in a row, listened to at the ear: the second must not start over the loudspeaker. */
    @Test fun atTheEarTheNextMessageBeginsInTheEarpieceToo() {
        val first = tone(1.5); val second = tone(4.0)
        val ended = mutableListOf<Boolean>()
        main {
            player.onFinished = { _, atEar -> ended += atEar }
            player.toggle(first.path, VoicePlayer.Track("bob-id", "m1", "Bob")); player.setAtEar(true)
        }
        waitFor("the end of the first") { ended.isNotEmpty() }
        assertEquals(listOf(true), ended)
        main { player.toggle(second.path, VoicePlayer.Track("bob-id", "m2", "Bob"), atEar = true) }
        val now = main { player.now.value }!!
        assertTrue(now.atEar); assertTrue(now.playing)
        waitFor("the earpiece from the start") { usage() == android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION }
        main { player.setAtEar(false) }
        waitFor("the loudspeaker when it is taken away") { usage() == android.media.AudioAttributes.USAGE_MEDIA }
        waitFor("the end of the second") { ended.size == 2 }
        assertEquals(listOf(true, false), ended)
        // a recording that is only listened to before sending never begins at the ear
        main { player.toggle(second.path, atEar = true) }
        assertFalse(main { player.now.value }!!.atEar)
    }

    @Test fun onlyAMessageThatIsPlayingMovesToTheEar() {
        val file = tone(3.0)
        // nothing loaded
        main { player.setAtEar(true) }
        assertNull(main { player.now.value })
        main { player.setAtEar(false) }
        // paused
        main { player.toggle(file.path, VoicePlayer.Track("bob-id", "m1", "Bob")); player.toggle(file.path); player.setAtEar(true) }
        assertFalse(main { player.now.value }!!.atEar); assertFalse(main { player.now.value }!!.playing)
        main { player.setAtEar(false); player.stop() }
        // a recording that is listened to before it is sent
        main { player.toggle(file.path); player.setAtEar(true) }
        assertFalse(main { player.now.value }!!.atEar)
        // the next message begins on the loudspeaker, whatever the last one did
        main { player.stop(); player.setAtEar(false); player.toggle(file.path, VoicePlayer.Track("bob-id", "m1", "Bob")); player.setAtEar(true) }
        assertTrue(main { player.now.value }!!.atEar)
        main { player.stop(); player.toggle(file.path, VoicePlayer.Track("bob-id", "m2", "Bob")) }
        assertFalse(main { player.now.value }!!.atEar)
    }

    /** Music that another app plays stops for a voice message — and must get its turn back when the message is paused, not only when it ends. */
    @Test fun otherSoundMakesWayWhileAMessagePlaysAndGetsItsTurnBackWhenItPausesOrEnds() {
        val audio = ctx().getSystemService(android.media.AudioManager::class.java)
        val heard = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val music = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener({ heard += it }, android.os.Handler(android.os.Looper.getMainLooper())).build()
        assertEquals(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(music))
        try {
            val file = tone(1.5)
            val track = VoicePlayer.Track("bob-id", "m1", "Bob")
            main { player.toggle(file.path, track) }
            waitFor("the music to make way") { heard.lastOrNull() == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT }
            main { player.toggle(file.path, track) }   // paused
            waitFor("the music to come back at a pause") { heard.lastOrNull() == android.media.AudioManager.AUDIOFOCUS_GAIN }
            main { player.toggle(file.path, track) }   // and on
            waitFor("the music to make way again") { heard.lastOrNull() == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT }
            waitFor("the music to come back at the end") { heard.lastOrNull() == android.media.AudioManager.AUDIOFOCUS_GAIN }
            assertNull(main { player.now.value })
        } finally { audio.abandonAudioFocusRequest(music) }
    }

    @Test fun theSpeedGoesRoundAndStaysForTheNextMessage() {
        val file = tone(3.0)
        main { player.toggle(file.path, VoicePlayer.Track("bob-id", "m1", "Bob")) }
        assertEquals(1.5f, main { player.nextSpeed(); player.now.value }!!.speed)
        assertEquals(2f, main { player.nextSpeed(); player.now.value }!!.speed)
        assertTrue(main { player.now.value }!!.playing)
        // At double speed three seconds of sound are over in about one and a half.
        val began = System.currentTimeMillis()
        waitFor("the end of the tone") { player.now.value == null }
        val took = System.currentTimeMillis() - began
        assertTrue("took $took ms", took < 2600)
        val other = tone(1.0)
        main { player.toggle(other.path, VoicePlayer.Track("bob-id", "m2", "Bob")) }
        assertEquals(2f, main { player.now.value }!!.speed)
        assertEquals(1f, main { player.nextSpeed(); player.now.value }!!.speed)
    }

    @Test fun changingTheSpeedOfAPausedMessageDoesNotStartIt() {
        val file = tone(3.0)
        main { player.toggle(file.path, VoicePlayer.Track("bob-id", "m1", "Bob")); player.toggle(file.path) }
        assertFalse(main { player.now.value }!!.playing)
        main { player.nextSpeed() }
        Thread.sleep(300)
        val now = main { player.tick(); player.now.value }!!
        assertFalse(now.playing); assertEquals(1.5f, now.speed)
    }

    /** What the button says must be what is heard: slowed down while paused, it goes on slowly. */
    @Test fun aSpeedChosenWhilePausedIsTheSpeedItGoesOnAt() {
        val file = tone(8.0)
        val track = VoicePlayer.Track("bob-id", "m1", "Bob")
        main { player.nextSpeed(); player.nextSpeed(); player.toggle(file.path, track) }   // at 2×
        Thread.sleep(500)
        main { player.toggle(file.path, track); player.nextSpeed() }   // paused, and back to 1×
        val paused = main { player.tick(); player.now.value }!!
        assertFalse(paused.playing); assertEquals(1f, paused.speed)
        main { player.toggle(file.path, track) }
        Thread.sleep(2000)
        val after = main { player.tick(); player.now.value }!!
        val went = after.positionMs - paused.positionMs
        assertTrue("two seconds at normal speed are two seconds of sound, not four: $went ms", went in 1400..2900)
    }

    /** Someone calls while a voice message plays: the ringing takes the sound, so the message pauses (also when the phone is set not to ring). */
    @Test fun aCallThatRingsTakesTheSoundAndGivesItBack() {
        val audio = ctx().getSystemService(android.media.AudioManager::class.java)
        val heard = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val listening = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener({ heard += it }, android.os.Handler(android.os.Looper.getMainLooper())).build()
        assertEquals(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(listening))
        val call = app.familychat.android.call.CallAudio(ctx())
        try {
            main { call.ring() }
            waitFor("the ringing to take the sound") { heard.lastOrNull() == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT }
            main { call.stopRinging() }
            waitFor("the sound to come back when the ringing ends") { heard.lastOrNull() == android.media.AudioManager.AUDIOFOCUS_GAIN }
        } finally { main { call.end() }; audio.abandonAudioFocusRequest(listening) }
    }

    /** A chat is emptied or deleted while one of its voice messages plays: it stops (its file is going), others do not. */
    @Test fun aMessageStopsWhenItsChatGoesAndNoOther() {
        val file = tone(3.0)
        main { player.toggle(file.path, VoicePlayer.Track("bob-id", "m1", "Bob")); player.stopIn("carol-id") }
        assertTrue(main { player.now.value }!!.playing)
        main { player.stopIn("bob-id") }
        assertNull(main { player.now.value })
        main { player.toggle(file.path); player.stopIn("bob-id") }   // a recording that is listened to before sending belongs to no chat
        assertNotNull(main { player.now.value })
    }

    @Test fun whenAMessageEndsThePlayerSaysSoAndIsEmpty() {
        val file = tone(1.0)
        val ended = mutableListOf<VoicePlayer.Track>()
        val track = VoicePlayer.Track("g:family", "m9", "Gisele")
        main { player.onFinished = { t, _ -> ended += t }; player.toggle(file.path, track) }
        waitFor("the end of the tone") { ended.isNotEmpty() }
        assertEquals(listOf(track), ended)
        assertNull(main { player.now.value })
        // Stopped by hand it does not claim to have ended, and a recording that is only listened to before sending has nobody to tell.
        main { player.toggle(file.path, track); player.stop() }
        main { player.toggle(tone(0.5).path) }
        waitFor("the end of the short tone") { player.now.value == null }
        assertEquals(1, ended.size)
    }
}
