package app.familychat.core.media

import kotlin.math.max
import kotlin.math.min

/**
 * How good a photo or video is sent. The default keeps files small — they are kept on every phone of the chat;
 * HD is chosen for one sending at a time.
 * [photoSide]: the longer side of a photo in pixels. [videoShortSide]: the shorter side of a video.
 * [videoBitrate]: what a converted video gets. [lightEnough]: a video up to this is sent as it is.
 */
enum class SendQuality(val photoSide: Int, val jpegQuality: Int, val videoShortSide: Int, val videoBitrate: Int, val lightEnough: Int) {
    STANDARD(1600, 80, 720, 1_500_000, 2_500_000),
    HD(3200, 86, 1080, 4_000_000, 6_000_000),
}

/** What is done to a video before sending: [shortSide] null leaves its size alone. */
data class VideoPlan(val convert: Boolean, val shortSide: Int?, val bitrate: Int)

fun videoPlan(width: Int, height: Int, bitrate: Int?, quality: SendQuality): VideoPlan {
    val shrink = min(width, height) > quality.videoShortSide
    val heavy = bitrate == null || bitrate > quality.lightEnough
    return VideoPlan(shrink || heavy, quality.videoShortSide.takeIf { shrink }, quality.videoBitrate)
}

/** Whether choosing HD would change anything for a picture or video of this size. */
fun hdMatters(width: Int, height: Int, photo: Boolean = false): Boolean =
    if (photo) max(width, height) > SendQuality.STANDARD.photoSide else min(width, height) > SendQuality.STANDARD.videoShortSide

/** Sound of a converted video, and how far a phone's encoder may overshoot what it was asked for. */
private const val AUDIO_BITRATE = 128_000
private const val ENCODER_MARGIN = 1.15

/**
 * The quality a video of [durationMs] is really sent in: HD only if the converted file can be expected to stay
 * under [maxBytes]; otherwise it would be converted for minutes and then be refused as too large.
 */
fun qualityThatFits(wanted: SendQuality, durationMs: Long?, maxBytes: Long): SendQuality {
    if (wanted != SendQuality.HD || durationMs == null) return wanted
    val expected = (wanted.videoBitrate + AUDIO_BITRATE) / 8.0 * (durationMs / 1000.0) * ENCODER_MARGIN
    return if (expected <= maxBytes) wanted else SendQuality.STANDARD
}
