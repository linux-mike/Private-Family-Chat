package app.familychat.core.media

import kotlin.test.Test
import kotlin.test.assertEquals

class ShutterTest {
    @Test fun `in photo mode a tap takes a photo and holding records for as long as the finger stays`() {
        assertEquals(ShutterDo.TAKE_PHOTO, shutterTap(CameraMode.PHOTO, recording = false))
        assertEquals(ShutterDo.START_VIDEO, shutterHold(CameraMode.PHOTO, recording = false))
        assertEquals(ShutterDo.STOP_VIDEO, shutterRelease(heldToRecord = true, recording = true))
    }

    @Test fun `in video mode a tap starts and the next tap stops`() {
        assertEquals(ShutterDo.START_VIDEO, shutterTap(CameraMode.VIDEO, recording = false))
        assertEquals(ShutterDo.STOP_VIDEO, shutterTap(CameraMode.VIDEO, recording = true))
        // lifting the finger after such a tap does not stop it
        assertEquals(ShutterDo.NOTHING, shutterRelease(heldToRecord = false, recording = true))
    }

    @Test fun `while a video runs nothing else can be started`() {
        assertEquals(ShutterDo.STOP_VIDEO, shutterTap(CameraMode.PHOTO, recording = true))
        assertEquals(ShutterDo.NOTHING, shutterHold(CameraMode.PHOTO, recording = true))
        assertEquals(ShutterDo.NOTHING, shutterHold(CameraMode.VIDEO, recording = false), "in video mode holding is a tap, handled when the finger lifts")
        assertEquals(ShutterDo.NOTHING, shutterRelease(heldToRecord = true, recording = false))
    }

    @Test fun `a recording is kept only if there is something in it`() {
        assertEquals(true, recordingUsable(failed = false, bytes = 40_000, durationMs = 1500))
        assertEquals(false, recordingUsable(failed = true, bytes = 40_000, durationMs = 1500))
        assertEquals(false, recordingUsable(failed = false, bytes = 0, durationMs = 1500))
        assertEquals(false, recordingUsable(failed = false, bytes = 40_000, durationMs = 300), "a slip of the finger is not a video")
    }
}

class RecordButtonTest {
    @Test fun `a short tap switches between voice and video note, a hold records`() {
        assertEquals(RecordMode.VIDEO_NOTE, afterPress(RecordMode.VOICE, heldMs = 120))
        assertEquals(RecordMode.VOICE, afterPress(RecordMode.VIDEO_NOTE, heldMs = 250))
        assertEquals(RecordMode.VOICE, afterPress(RecordMode.VOICE, heldMs = 900), "held: it stays what it was")
        assertEquals(true, wasTap(120)); assertEquals(false, wasTap(TAP_MS)); assertEquals(false, wasTap(5_000))
    }
}

class FillTest {
    @Test fun `a video fills its frame from the middle without being squeezed`() {
        // a square frame showing a wide video: widened so that its height fits, the sides fall away
        assertEquals(4f / 3 to 1f, fillScale(viewWidth = 300, viewHeight = 300, videoWidth = 640, videoHeight = 480))
        // a tall video: lengthened, top and bottom fall away
        assertEquals(1f to 4f / 3, fillScale(300, 300, 480, 640))
        assertEquals(1f to 1f, fillScale(300, 300, 480, 480))
        assertEquals(1f to 1f, fillScale(0, 300, 480, 0), "nothing known yet: left alone")
    }
}
