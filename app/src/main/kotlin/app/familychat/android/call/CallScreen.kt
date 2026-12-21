package app.familychat.android.call

import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.clickable
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.Dialog
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.container
import app.familychat.core.call.CallEnd
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

internal val CallBackground = Color(0xFF0E1E4D)
internal val Accept = Color(0xFF1E8E3E)
internal val Decline = Color(0xFFD93025)

/** "2:31", "1:02:03". */
fun callDuration(seconds: Int): String {
    val h = seconds / 3600; val m = seconds % 3600 / 60; val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

@Composable
fun CallScreen(state: CallState?, calls: Calls, starting: Boolean, onAccept: () -> Unit, onCamera: (Boolean) -> Unit, onGone: () -> Unit,
               /** Decline with a message: one of the ready ones, or null to write one in the chat. */
               onReply: (String?) -> Unit = {}) {
    // The screen opens before the call exists: while it is being started (Android may be asking for the microphone
    // or camera, for as long as the person takes) it waits. With no call and none on the way, it closes.
    LaunchedEffect(state == null, starting) { if (state == null && !starting) { delay(1200); onGone() } }
    val s = state ?: run { Box(Modifier.fillMaxSize().background(CallBackground)); return }

    if (s.groupId != null) GroupCallScreen(s, calls, onAccept, onCamera, onReply) else PersonCall(s, calls, onAccept, onCamera, onReply)

    // After a call ended the screen stays for a moment, saying why, and then closes.
    LaunchedEffect(s.callId, s.over) { if (s.over) { delay(if (s.end == CallEnd.BUSY) 3200 else 1700); calls.dismiss(); onGone() } }
}

/** A call with one person. */
@Composable
private fun PersonCall(s: CallState, calls: Calls, onAccept: () -> Unit, onCamera: (Boolean) -> Unit, onReply: (String?) -> Unit) {
    var replying by remember(s.callId) { mutableStateOf(false) }
    val c = container()
    val contact by c.contacts.flow(s.peerUserId).collectAsStateWithLifecycle(initialValue = null)
    val name = contact?.displayName ?: stringResource(R.string.unknown_name)
    val local by calls.media.localVideo.collectAsStateWithLifecycle()
    val remote by calls.media.remoteVideo.collectAsStateWithLifecycle()
    val front by calls.media.frontCamera.collectAsStateWithLifecycle()
    val muted by calls.media.muted.collectAsStateWithLifecycle()
    val reconnecting by calls.media.reconnecting.collectAsStateWithLifecycle()
    val speaker by calls.audio.speaker.collectAsStateWithLifecycle()

    val theirPicture = remote?.takeIf { s.phase == CallPhase.ACTIVE && s.peerCamera }
    val myPicture = local?.takeIf { s.camera && !s.over }
    val now by produceState(System.currentTimeMillis(), s.connectedAt, s.over) {
        while (s.connectedAt != null && !s.over) { value = System.currentTimeMillis(); delay(500) }
    }
    val status = when (s.phase) {
        CallPhase.CALLING -> stringResource(R.string.call_calling)
        CallPhase.RINGING_THERE -> stringResource(R.string.call_ringing)
        CallPhase.RINGING_HERE -> stringResource(if (s.video) R.string.call_incoming_video else R.string.call_incoming_voice)
        CallPhase.CONNECTING -> stringResource(R.string.call_connecting)
        CallPhase.ACTIVE -> if (reconnecting) stringResource(R.string.call_reconnecting) else callDuration((((now - (s.connectedAt ?: now)) / 1000).coerceAtLeast(0)).toInt())
        CallPhase.ENDED -> stringResource(when (s.end) {
            CallEnd.BUSY -> R.string.call_end_busy
            CallEnd.DECLINED -> if (s.outgoing) R.string.call_end_declined else R.string.call_end_ended
            CallEnd.NO_ANSWER -> R.string.call_end_no_answer
            CallEnd.FAILED -> R.string.call_end_failed
            else -> R.string.call_end_ended
        })
    }

    Box(Modifier.fillMaxSize().background(CallBackground)) {
        // The big picture: the other person once they are there, until then one's own camera (as in a mirror).
        val big = theirPicture ?: myPicture
        if (big != null) key(big) { VideoView(big, calls.media.egl, mirror = big === myPicture && front, overlay = false, modifier = Modifier.fillMaxSize()) }

        if (big != null) {
            // Whatever the camera shows, the name and the buttons stay readable: the picture fades to dark behind them.
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(260.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(220.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)))))
        }

        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Lock, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.call_encrypted), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelMedium)
            }
            Spacer(Modifier.height(if (big == null) 56.dp else 12.dp))
            if (big == null) { Avatar(s.peerUserId, name, contact?.avatarVersion ?: 0, size = 128.dp); Spacer(Modifier.height(20.dp)) }
            Text(name, color = Color.White, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(status, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { if (s.phase != CallPhase.ACTIVE || reconnecting) liveRegion = LiveRegionMode.Polite })
            if (s.phase == CallPhase.ACTIVE && s.peerCamera.not() && theirPicture == null && myPicture != null)
                Text(stringResource(R.string.call_their_camera_off), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium)

            Spacer(Modifier.weight(1f))

            when {
                s.over -> Spacer(Modifier.height(72.dp))
                s.phase == CallPhase.RINGING_HERE -> Ringing(s.video, onDecline = { calls.decline() }, onAccept = onAccept, onMessage = { replying = true })
                else -> CallControls(s, calls, speaker, muted, onCamera)
            }
        }

        // One's own picture, small in the corner, once the other person fills the screen.
        if (theirPicture != null && myPicture != null) key(myPicture) {
            VideoView(myPicture, calls.media.egl, mirror = front, overlay = true,
                modifier = Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(top = 96.dp, end = 16.dp).size(width = 104.dp, height = 156.dp).clip(RoundedCornerShape(12.dp)))
        }
    }

    if (replying && s.phase == CallPhase.RINGING_HERE) QuickReplies(onDismiss = { replying = false }) { text -> replying = false; onReply(text) }
}

/** The buttons of a call that is under way: loudspeaker, camera, microphone, hang up. */
@Composable
internal fun CallControls(s: CallState, calls: Calls, speaker: Boolean, muted: Boolean, onCamera: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color.Black.copy(alpha = 0.35f)).padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        Toggle(Icons.AutoMirrored.Filled.VolumeUp, stringResource(if (speaker) R.string.call_speaker_off else R.string.call_speaker_on), on = speaker) { calls.audio.setSpeaker(!speaker) }
        Toggle(if (s.camera) Icons.Filled.Videocam else Icons.Filled.VideocamOff, stringResource(if (s.camera) R.string.call_camera_off else R.string.call_camera_on), on = s.camera) { onCamera(!s.camera) }
        if (s.camera) Toggle(Icons.Filled.Cameraswitch, stringResource(R.string.call_switch_camera), on = false) { calls.media.switchCamera() }
        Toggle(if (muted) Icons.Filled.MicOff else Icons.Filled.Mic, stringResource(if (muted) R.string.call_unmute else R.string.call_mute), on = muted) { calls.media.setMuted(!muted) }
        Round(Icons.Filled.CallEnd, stringResource(R.string.call_hang_up), Decline, Color.White) { calls.hangUp() }
    }
}

/**
 * A call is ringing here. As on WhatsApp the three choices are swiped upwards, so that picking the phone up or
 * pulling it out of a pocket answers nothing.
 */
@Composable
internal fun Ringing(video: Boolean, onDecline: () -> Unit, onAccept: () -> Unit, onMessage: () -> Unit) {
    var nudge by remember { mutableIntStateOf(0) }
    val hint = stringResource(R.string.call_swipe_hint)
    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // Said aloud when a button was only tapped.
        Text(hint, color = Color.White.copy(alpha = if (nudge > 0) 1f else 0.75f), style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.semantics { if (nudge > 0) liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(4.dp))
        Icon(Icons.Filled.KeyboardArrowUp, null, tint = Color.White.copy(alpha = 0.75f), modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Bottom) {
            Labelled(stringResource(R.string.call_decline)) {
                SwipeUpButton(Icons.Filled.CallEnd, stringResource(R.string.call_decline), Decline, size = 64.dp, onTap = { nudge++ }, onFire = onDecline)
            }
            Labelled(stringResource(R.string.call_accept)) {
                SwipeUpButton(if (video) Icons.Filled.Videocam else Icons.Filled.Call, stringResource(R.string.call_accept), Accept, size = 76.dp, beckon = true, onTap = { nudge++ }, onFire = onAccept)
            }
            Labelled(stringResource(R.string.call_message)) {
                SwipeUpButton(Icons.AutoMirrored.Filled.Message, stringResource(R.string.call_message_long), Color.White.copy(alpha = 0.2f), size = 64.dp, onTap = { nudge++ }, onFire = onMessage)
            }
        }
    }
}

/** Declining with a word: a few ready messages, or the chat to write one. */
@Composable
internal fun QuickReplies(onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val ready = listOf(R.string.call_reply_1, R.string.call_reply_2, R.string.call_reply_3, R.string.call_reply_4).map { stringResource(it) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(stringResource(R.string.call_reply_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                for (text in ready) Text(text, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(text) }.padding(horizontal = 24.dp, vertical = 14.dp))
                Text(stringResource(R.string.call_reply_custom), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(null) }.padding(horizontal = 24.dp, vertical = 14.dp))
            }
        }
    }
}

@Composable
private fun Labelled(label: String, content: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        content()
        Spacer(Modifier.height(8.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun Round(icon: ImageVector, description: String, fill: Color, tint: Color, big: Boolean = false, onClick: () -> Unit) {
    FilledIconButton(onClick, Modifier.size(if (big) 72.dp else 56.dp), shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = fill, contentColor = tint)) {
        Icon(icon, description, Modifier.size(if (big) 34.dp else 28.dp))
    }
}

/** A control that is either on (light, filled) or off. */
@Composable
internal fun Toggle(icon: ImageVector, description: String, on: Boolean, onClick: () -> Unit) =
    Round(icon, description, if (on) Color.White else Color.White.copy(alpha = 0.16f), if (on) CallBackground else Color.White, onClick = onClick)

/** A moving picture from the camera or from the other phone. */
@Composable
internal fun VideoView(track: VideoTrack, egl: EglBase, mirror: Boolean, overlay: Boolean, modifier: Modifier) {
    AndroidView(
        factory = { context ->
            SurfaceViewRenderer(context).apply {
                init(egl.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setEnableHardwareScaler(true)
                setZOrderMediaOverlay(overlay)
                runCatching { track.addSink(this) }
            }
        },
        update = { it.setMirror(mirror) },
        onRelease = { view -> runCatching { track.removeSink(view) }; view.release() },   // the track may be gone already
        modifier = modifier,
    )
}
