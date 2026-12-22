package app.familychat.core.media

/** What the in-app camera is set to. */
enum class CameraMode { PHOTO, VIDEO }

enum class ShutterDo { NOTHING, TAKE_PHOTO, START_VIDEO, STOP_VIDEO }

/** A recording shorter than this was a slip of the finger. */
const val MIN_RECORDING_MS = 700L
/** The in-app camera stops a video by itself after this long. */
const val MAX_RECORDING_MS = 3 * 60_000L
/** A round video note is at most this long. */
const val MAX_NOTE_MS = 60_000L

/** The button was tapped. */
fun shutterTap(mode: CameraMode, recording: Boolean): ShutterDo = when {
    recording -> ShutterDo.STOP_VIDEO
    mode == CameraMode.PHOTO -> ShutterDo.TAKE_PHOTO
    else -> ShutterDo.START_VIDEO
}

/** The button has been held for a moment. */
fun shutterHold(mode: CameraMode, recording: Boolean): ShutterDo =
    if (!recording && mode == CameraMode.PHOTO) ShutterDo.START_VIDEO else ShutterDo.NOTHING

/** The finger left the button. [heldToRecord]: this video was started by holding the button. */
fun shutterRelease(heldToRecord: Boolean, recording: Boolean): ShutterDo =
    if (heldToRecord && recording) ShutterDo.STOP_VIDEO else ShutterDo.NOTHING

/** Whether what the camera recorded is worth keeping. */
fun recordingUsable(failed: Boolean, bytes: Long, durationMs: Long): Boolean = !failed && bytes > 0 && durationMs >= MIN_RECORDING_MS

/** What holding the round button in a chat records. */
enum class RecordMode { VOICE, VIDEO_NOTE }

/** A press on the record button shorter than this is a tap: it records nothing and switches what the button does. */
const val TAP_MS = 350L

fun wasTap(heldMs: Long): Boolean = heldMs < TAP_MS

/** What the record button does after a press of [heldMs]. */
fun afterPress(mode: RecordMode, heldMs: Long): RecordMode =
    if (!wasTap(heldMs)) mode else if (mode == RecordMode.VOICE) RecordMode.VIDEO_NOTE else RecordMode.VOICE

/**
 * A video shown in a frame of another shape is first stretched to it; this is how much wider and taller it must then
 * be made (around the middle) so that it fills the frame unsqueezed and only its edges fall away.
 */
fun fillScale(viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int): Pair<Float, Float> {
    if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return 1f to 1f
    val r = (videoWidth.toFloat() / videoHeight) / (viewWidth.toFloat() / viewHeight)
    return if (r >= 1f) r to 1f else 1f to 1f / r
}
