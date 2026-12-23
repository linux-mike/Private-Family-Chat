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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.sp
import app.familychat.core.call.CallReaction
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

internal val CallBackground = Color(0xFF0E1E4D)
internal val Accept = Color(0xFF1E8E3E)
internal val Decline = Color(0xFFD93025)

/** "2:31", "1:02:03". */
fun callDuration(seconds: Int): String {
    val h = seconds / 3600; val m = seconds % 3600 / 60; val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** How long an emoji sent into a call floats before it is gone. */
private const val REACTION_MS = 2600
internal val CALL_EMOJI = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

/** Whether the call has a picture worth keeping on screen in a small window when one leaves the call screen. */
internal fun pipEligible(s: CallState?): Boolean {
    if (s == null || s.over || s.phase == CallPhase.RINGING_HERE) return false
    return s.camera || (s.groupId == null && s.peerCamera && s.phase == CallPhase.ACTIVE) || s.members.any { it.camera && it.connected }
}

@Composable
fun CallScreen(state: CallState?, calls: Calls, starting: Boolean, onAccept: () -> Unit, onCamera: (Boolean) -> Unit, onGone: () -> Unit,
               /** Decline with a message: one of the ready ones, or null to write one in the chat. */
               onReply: (String?) -> Unit = {},
               /** The screen is a small window over something else: the picture, and nothing to press. */
               pip: Boolean = false) {
    // The screen opens before the call exists: while it is being started (Android may be asking for the microphone
    // or camera, for as long as the person takes) it waits. With no call and none on the way, it closes.
    LaunchedEffect(state == null, starting) { if (state == null && !starting) { delay(1200); onGone() } }
    val s = state ?: run { Box(Modifier.fillMaxSize().background(CallBackground)); return }

    if (pip) SmallCall(s, calls)
    else Box(Modifier.fillMaxSize()) {
        if (s.groupId != null) GroupCallScreen(s, calls, onAccept, onCamera, onReply) else PersonCall(s, calls, onAccept, onCamera, onReply)
        if (!s.over) Around(s, calls, onAccept)
    }

    // After a call ended the screen stays for a moment, saying why, and then closes.
    LaunchedEffect(s.callId, s.over) { if (s.over) { delay(if (s.end == CallEnd.BUSY) 3200 else 1700); calls.dismiss(); onGone() } }
}

/** What happens around a call that is under way: emoji floating up, and a second caller waiting. */
@Composable
private fun BoxScope.Around(s: CallState, calls: Calls, onAccept: () -> Unit) {
    val c = container()
    val people by remember { c.contacts.byId() }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val groups by remember { c.groups.groupsFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val waiting by calls.waiting.collectAsStateWithLifecycle()
    val you = stringResource(R.string.call_you)
    val unknown = stringResource(R.string.unknown_name)
    val self = c.selfId
    ReactionsOverlay(calls.reactions, s.callId, nameOf = { if (it == self) you else people[it]?.displayName ?: unknown },
        modifier = Modifier.align(Alignment.BottomStart).systemBarsPadding().padding(start = 8.dp, bottom = 132.dp))
    val k = waiting?.takeIf { s.phase != CallPhase.RINGING_HERE } ?: return
    val caller = people[k.peerUserId]?.displayName ?: unknown
    val groupName = k.groupId?.let { id -> groups.firstOrNull { it.id == id }?.name }
    WaitingCallBanner(
        name = groupName ?: caller,
        text = if (k.groupId != null) stringResource(if (k.video) R.string.call_group_incoming_video else R.string.call_group_incoming_voice, caller)
            else stringResource(if (k.video) R.string.call_incoming_video else R.string.call_incoming_voice),
        onDecline = { calls.declineWaiting() }, onAccept = onAccept,
        modifier = Modifier.align(Alignment.TopCenter).systemBarsPadding().padding(horizontal = 12.dp, vertical = 36.dp))
}

/** Someone calls while a call is running: who, and the two things to do about it. */
@Composable
fun WaitingCallBanner(name: String, text: String, onDecline: () -> Unit, onAccept: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive }, shape = RoundedCornerShape(20.dp), color = Color(0xFF101828), contentColor = Color.White, shadowElevation = 8.dp) {
        Row(Modifier.padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onDecline, Modifier.size(48.dp).testTag("waiting-decline"), shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Decline, contentColor = Color.White)) {
                Icon(Icons.Filled.CallEnd, stringResource(R.string.call_decline), Modifier.size(24.dp))
            }
            Spacer(Modifier.width(8.dp))
            val long = stringResource(R.string.call_waiting_accept_long)
            Button(onAccept, Modifier.height(48.dp).testTag("waiting-accept").semantics { contentDescription = long },
                colors = ButtonDefaults.buttonColors(containerColor = Accept, contentColor = Color.White), contentPadding = PaddingValues(horizontal = 14.dp)) {
                Text(stringResource(R.string.call_waiting_accept), maxLines = 1)
            }
        }
    }
}

/** Emoji that people send into the call: each floats up for a moment with the name of who sent it. */
@Composable
fun ReactionsOverlay(reactions: SharedFlow<CallReaction>, callId: String, nameOf: (String) -> String, modifier: Modifier = Modifier) {
    class Floating(val key: Long, val reaction: CallReaction, val lane: Int)
    val shown = remember(callId) { mutableStateListOf<Floating>() }
    LaunchedEffect(callId) {
        var count = 0L
        reactions.collect { r ->
            if (r.callId != callId) return@collect
            val f = Floating(count, r, (count % 4).toInt()); count++
            if (shown.size >= 8) shown.removeAt(0)
            shown += f
            launch { delay(REACTION_MS.toLong()); shown.remove(f) }
        }
    }
    Box(modifier) {
        for (f in shown) key(f.key) {
            val t = remember { Animatable(0f) }
            LaunchedEffect(Unit) { t.animateTo(1f, tween(REACTION_MS, easing = LinearOutSlowInEasing)) }
            Column(Modifier.padding(start = (8 + f.lane * 52).dp).graphicsLayer { translationY = -t.value * 220.dp.toPx(); alpha = 1f - t.value * t.value * t.value },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(f.reaction.emoji, fontSize = 40.sp, maxLines = 1, softWrap = false)
                Text(nameOf(f.reaction.userId), color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
    }
}

/**
 * Asks to show this phone's screen in the call (true) or stops showing it (false). The call screen's activity sees
 * to it: Android wants to ask the owner first, each time.
 */
val LocalScreenShare = androidx.compose.runtime.staticCompositionLocalOf<((Boolean) -> Unit)?> { null }

/** What the "more" button of a call opens: emoji to send, and — in a group's call — the hand. */
@Composable
fun CallMore(group: Boolean, hand: Boolean, onReact: (String) -> Unit, onHand: (Boolean) -> Unit, modifier: Modifier = Modifier,
             /** This phone shows its screen in the call; null: showing the screen is not on offer here. */
             screen: Boolean? = null, onScreen: (Boolean) -> Unit = {}) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            for (e in CALL_EMOJI) {
                val say = stringResource(R.string.call_react_send, e)
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { onReact(e) }.clearAndSetSemantics { contentDescription = say; role = Role.Button; onClick { onReact(e); true } },
                    contentAlignment = Alignment.Center) { Text(e, fontSize = 26.sp) }
            }
        }
        if (group) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { onHand(!hand) }.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("✋", fontSize = 22.sp, modifier = Modifier.clearAndSetSemantics { })
            Spacer(Modifier.width(12.dp))
            Text(stringResource(if (hand) R.string.call_hand_lower else R.string.call_hand_raise), color = Color.White, style = MaterialTheme.typography.bodyLarge)
        }
        if (screen != null) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { onScreen(!screen) }.testTag("call-screen-share")
            .padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (screen) Icons.AutoMirrored.Filled.StopScreenShare else Icons.AutoMirrored.Filled.ScreenShare, null, tint = Color.White, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(if (screen) R.string.call_screen_stop else R.string.call_screen_share), color = Color.White, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Says that this phone's screen is being shown in the call, with the way to stop it right beside. */
@Composable
internal fun ScreenSharingBar(modifier: Modifier = Modifier) {
    val share = LocalScreenShare.current
    Row(modifier.clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.14f)).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.ScreenShare, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.call_screen_yours), color = Color.White, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
        if (share != null) {
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = { share(false) }, modifier = Modifier.testTag("screen-stop"), colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                Text(stringResource(R.string.call_screen_stop), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
        }
    }
}

/** Where the sound of the call goes, when there is more to choose from than ear and loudspeaker. */
@Composable
fun AudioRouteDialog(routes: List<AudioRoute>, current: AudioRoute?, onPick: (AudioRoute) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(stringResource(R.string.call_audio_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                for (r in routes) Row(Modifier.fillMaxWidth().selectable(selected = r.kind == current?.kind, role = Role.RadioButton) { onPick(r) }.padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = r.kind == current?.kind, onClick = null)
                    Spacer(Modifier.width(16.dp))
                    Icon(routeIcon(r.kind), null, Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(routeName(r), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun routeIcon(kind: RouteKind?): ImageVector = when (kind) {
    RouteKind.BLUETOOTH -> Icons.Filled.Bluetooth
    RouteKind.WIRED -> Icons.Filled.Headset
    RouteKind.EARPIECE -> Icons.Filled.PhoneInTalk
    else -> Icons.AutoMirrored.Filled.VolumeUp
}

@Composable
private fun routeName(r: AudioRoute): String = when (r.kind) {
    RouteKind.EARPIECE -> stringResource(R.string.call_audio_phone)
    RouteKind.SPEAKER -> stringResource(R.string.call_audio_speaker)
    RouteKind.WIRED -> stringResource(R.string.call_audio_headset)
    RouteKind.BLUETOOTH -> r.name.ifBlank { stringResource(R.string.call_audio_bluetooth) }
}

/** The call as a small window: the picture — theirs if there is one, else one's own — and nothing else. */
@Composable
private fun SmallCall(s: CallState, calls: Calls) {
    val local by calls.media.localVideo.collectAsStateWithLifecycle()
    val remote by calls.media.remoteVideo.collectAsStateWithLifecycle()
    val pictures by calls.media.remoteVideos.collectAsStateWithLifecycle()
    val front by calls.media.frontCamera.collectAsStateWithLifecycle()
    val mine = local?.takeIf { s.camera && !s.over }
    // A screen someone shows comes before a face.
    val member = s.members.firstOrNull { it.screen && it.camera && it.connected } ?: s.members.firstOrNull { it.camera && it.connected }
    val theirs = if (s.groupId == null) remote?.takeIf { s.phase == CallPhase.ACTIVE && s.peerCamera } else member?.let { pictures[it.userId] }
    val whole = theirs != null && (if (s.groupId == null) s.peerScreen else member?.screen == true)
    val shown = theirs ?: mine
    Box(Modifier.fillMaxSize().background(CallBackground), contentAlignment = Alignment.Center) {
        if (shown != null) key(shown) { VideoView(shown, calls.media.egl, mirror = shown === mine && front, overlay = false, modifier = Modifier.fillMaxSize(), fit = whole) }
        else Icon(Icons.Filled.Call, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(40.dp))
    }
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
        // A screen the other person shows is not a face: it is shown whole, and nothing is laid over it — what
        // stands at its edges matters as much as its middle. It gets the room between the name and the buttons.
        val watching = theirPicture != null && s.peerScreen
        // The big picture: the other person once they are there, until then one's own camera (as in a mirror).
        val big = (theirPicture ?: myPicture).takeUnless { watching }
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
            Spacer(Modifier.height(if (big == null && !watching) 56.dp else 12.dp))
            if (big == null && !watching) { Avatar(s.peerUserId, name, contact?.avatarVersion ?: 0, size = 128.dp); Spacer(Modifier.height(20.dp)) }
            Text(name, color = Color.White, style = if (watching) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Spacer(Modifier.height(if (watching) 2.dp else 6.dp))
            Text(status, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { if (s.phase != CallPhase.ACTIVE || reconnecting) liveRegion = LiveRegionMode.Polite })
            if (s.phase == CallPhase.ACTIVE && s.peerCamera.not() && theirPicture == null && myPicture != null)
                Text(stringResource(R.string.call_their_camera_off), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium)
            if (s.phase == CallPhase.ACTIVE && s.peerScreen)
                Text(stringResource(R.string.call_screen_theirs, name), color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (s.screen && !s.over) { Spacer(Modifier.height(10.dp)); ScreenSharingBar() }

            val theirScreen = theirPicture?.takeIf { watching }
            if (theirScreen != null) {
                Spacer(Modifier.height(10.dp))
                key(theirScreen) {
                    VideoView(theirScreen, calls.media.egl, mirror = false, overlay = false, fit = true,
                        modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).testTag("their-screen"))
                }
                Spacer(Modifier.height(12.dp))
            } else Spacer(Modifier.weight(1f))

            when {
                s.over -> Spacer(Modifier.height(72.dp))
                s.phase == CallPhase.RINGING_HERE -> Ringing(s.video, onDecline = { calls.decline() }, onAccept = onAccept, onMessage = { replying = true })
                else -> CallControls(s, calls, speaker, muted, onCamera)
            }
        }

        // One's own picture, small in the corner, once the other person fills the screen. (Not over a screen they show.)
        if (theirPicture != null && myPicture != null && !watching) key(myPicture) {
            VideoView(myPicture, calls.media.egl, mirror = front, overlay = true,
                modifier = Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(top = 96.dp, end = 16.dp).size(width = 104.dp, height = 156.dp).clip(RoundedCornerShape(12.dp)))
        }
    }

    if (replying && s.phase == CallPhase.RINGING_HERE) QuickReplies(onDismiss = { replying = false }) { text -> replying = false; onReply(text) }
}

/**
 * The buttons of a call that is under way: where the sound goes, camera, microphone, more (emoji, and the hand in a
 * group's call), hang up.
 */
@Composable
internal fun CallControls(s: CallState, calls: Calls, speaker: Boolean, muted: Boolean, onCamera: (Boolean) -> Unit) {
    val routes by calls.audio.routes.collectAsStateWithLifecycle()
    val route by calls.audio.route.collectAsStateWithLifecycle()
    var choosing by remember(s.callId) { mutableStateOf(false) }
    var more by remember(s.callId) { mutableStateOf(false) }
    val share = LocalScreenShare.current
    // Emoji and hands are for a call in which someone is there to see them.
    val extras = s.phase == CallPhase.ACTIVE
    val choice = routes.size > 2
    // Six buttons in a row only fit a narrow phone a little smaller.
    val small = s.camera && extras
    Column(Modifier.fillMaxWidth()) {
        if (more && extras) {
            CallMore(group = s.groupId != null, hand = s.hand, onReact = { calls.react(it); more = false }, onHand = { calls.setHand(it); more = false },
                screen = if (share != null) s.screen else null, onScreen = { share?.invoke(it); more = false })
            Spacer(Modifier.height(8.dp))
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color.Black.copy(alpha = 0.35f)).padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            if (choice) Toggle(routeIcon(route?.kind), stringResource(R.string.call_audio_title), on = route?.kind != RouteKind.EARPIECE, small = small) { choosing = true }
            else Toggle(Icons.AutoMirrored.Filled.VolumeUp, stringResource(if (speaker) R.string.call_speaker_off else R.string.call_speaker_on), on = speaker, small = small) { calls.audio.setSpeaker(!speaker) }
            Toggle(if (s.camera) Icons.Filled.Videocam else Icons.Filled.VideocamOff, stringResource(if (s.camera) R.string.call_camera_off else R.string.call_camera_on), on = s.camera, small = small) { onCamera(!s.camera) }
            if (s.camera) Toggle(Icons.Filled.Cameraswitch, stringResource(R.string.call_switch_camera), on = false, small = small) { calls.media.switchCamera() }
            Toggle(if (muted) Icons.Filled.MicOff else Icons.Filled.Mic, stringResource(if (muted) R.string.call_unmute else R.string.call_mute), on = muted, small = small) { calls.media.setMuted(!muted) }
            if (extras) Box(Modifier.testTag("call-more")) { Toggle(Icons.Filled.MoreHoriz, stringResource(R.string.call_more), on = more || s.hand, small = small) { more = !more } }
            Round(Icons.Filled.CallEnd, stringResource(R.string.call_hang_up), Decline, Color.White, small = small) { calls.hangUp() }
        }
    }
    if (choosing && choice) AudioRouteDialog(routes, route, onPick = { calls.audio.choose(it); choosing = false }, onDismiss = { choosing = false })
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
internal fun Round(icon: ImageVector, description: String, fill: Color, tint: Color, big: Boolean = false, small: Boolean = false, onClick: () -> Unit) {
    FilledIconButton(onClick, Modifier.size(if (big) 72.dp else if (small) 48.dp else 56.dp), shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = fill, contentColor = tint)) {
        Icon(icon, description, Modifier.size(if (big) 34.dp else if (small) 24.dp else 28.dp))
    }
}

/** A control that is either on (light, filled) or off. */
@Composable
internal fun Toggle(icon: ImageVector, description: String, on: Boolean, small: Boolean = false, onClick: () -> Unit) =
    Round(icon, description, if (on) Color.White else Color.White.copy(alpha = 0.16f), if (on) CallBackground else Color.White, small = small, onClick = onClick)

/** A moving picture from the camera or from the other phone. */
@Composable
internal fun VideoView(track: VideoTrack, egl: EglBase, mirror: Boolean, overlay: Boolean, modifier: Modifier,
                       /** Shown whole, with dark at the sides if need be, where a camera picture fills its place and loses its edges. */
                       fit: Boolean = false) {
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
        update = { it.setMirror(mirror); it.setScalingType(if (fit) RendererCommon.ScalingType.SCALE_ASPECT_FIT else RendererCommon.ScalingType.SCALE_ASPECT_FILL) },
        onRelease = { view -> runCatching { track.removeSink(view) }; view.release() },   // the track may be gone already
        modifier = modifier,
    )
}
