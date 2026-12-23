package app.familychat.android.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.groups.GroupAvatar
import app.familychat.core.call.CallEnd
import app.familychat.core.call.CallMember
import app.familychat.core.call.CallPhase
import app.familychat.core.call.CallState
import app.familychat.core.call.GroupCallInfo
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.VideoTrack
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.sp

/** How many tiles stand side by side when [others] people are shown. */
internal fun tileColumns(others: Int): Int = if (others <= 2) 1 else 2

/** What a group's chat offers about the call that is running in the group. */
enum class GroupCallBar { NONE, JOIN, RETURN }

/**
 * [running]: the call known to be running in the group; [current]: the call this phone is in (or was in a moment ago).
 * One's own call leads back to the call screen; another's can be joined as long as someone is in it.
 */
internal fun groupCallBar(running: GroupCallInfo?, self: String, current: CallState?): GroupCallBar {
    if (running == null) return GroupCallBar.NONE
    if (current != null && !current.over && current.callId == running.callId)
        return if (current.phase == CallPhase.RINGING_HERE) GroupCallBar.NONE else GroupCallBar.RETURN
    return if ((running.members - self).isNotEmpty()) GroupCallBar.JOIN else GroupCallBar.NONE
}

/** A group's call, as the call screen shows it. */
@Composable
fun GroupCallScreen(s: CallState, calls: Calls, onAccept: () -> Unit, onCamera: (Boolean) -> Unit, onReply: (String?) -> Unit) {
    val c = container()
    val groupId = s.groupId ?: return
    val group by remember(groupId) { c.groups.groupFlow(groupId) }.collectAsStateWithLifecycle(initialValue = null)
    val people by remember { c.contacts.byId() }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val local by calls.media.localVideo.collectAsStateWithLifecycle()
    val pictures by calls.media.remoteVideos.collectAsStateWithLifecycle()
    val front by calls.media.frontCamera.collectAsStateWithLifecycle()
    val muted by calls.media.muted.collectAsStateWithLifecycle()
    val reconnecting by calls.media.reconnecting.collectAsStateWithLifecycle()
    val speaker by calls.audio.speaker.collectAsStateWithLifecycle()
    var replying by remember(s.callId) { mutableStateOf(false) }

    GroupCallLayout(s, if (s.room) stringResource(R.string.call_link_title) else group?.name.orEmpty(), people.mapValues { it.value.displayName }, pictures, myPicture = local?.takeIf { s.camera && !s.over },
        egl = calls.media.egl, front = front, reconnecting = reconnecting, avatars = people.mapValues { it.value.avatarVersion }, groupPhoto = group?.photo) {
        when {
            s.over -> Spacer(Modifier.height(72.dp))
            s.phase == CallPhase.RINGING_HERE -> Ringing(s.video, onDecline = { calls.decline() }, onAccept = onAccept, onMessage = { replying = true })
            else -> CallControls(s, calls, speaker, muted, onCamera)
        }
    }
    // The message goes to whoever started the call, not to the whole group.
    if (replying && s.phase == CallPhase.RINGING_HERE) QuickReplies(onDismiss = { replying = false }) { text -> replying = false; onReply(text) }
}

/**
 * The picture of a group's call: the group's name, how the call stands, and a tile for each of the others — their
 * camera picture, or their photo while the camera is off. [controls] are the buttons at the bottom.
 */
@Composable
internal fun GroupCallLayout(
    s: CallState, groupName: String, names: Map<String, String>, pictures: Map<String, VideoTrack>, myPicture: VideoTrack?, egl: EglBase?,
    front: Boolean, reconnecting: Boolean, avatars: Map<String, Int> = emptyMap(), groupPhoto: String? = null, controls: @Composable () -> Unit,
) {
    val unknown = stringResource(R.string.unknown_name)
    val now by produceState(System.currentTimeMillis(), s.connectedAt, s.over) {
        while (s.connectedAt != null && !s.over) { value = System.currentTimeMillis(); delay(500) }
    }
    val status = when (s.phase) {
        CallPhase.CALLING, CallPhase.RINGING_THERE -> stringResource(if (s.room) R.string.call_link_waiting else R.string.call_calling)
        CallPhase.RINGING_HERE -> stringResource(if (s.video) R.string.call_group_incoming_video else R.string.call_group_incoming_voice, names[s.peerUserId] ?: unknown)
        CallPhase.CONNECTING -> stringResource(R.string.call_connecting)
        CallPhase.ACTIVE -> if (reconnecting) stringResource(R.string.call_reconnecting) else callDuration((((now - (s.connectedAt ?: now)) / 1000).coerceAtLeast(0)).toInt())
        CallPhase.ENDED -> stringResource(when (s.end) {
            CallEnd.BUSY -> R.string.call_end_full
            CallEnd.NO_ANSWER -> R.string.call_end_no_answer
            CallEnd.FAILED -> R.string.call_end_failed
            else -> R.string.call_end_ended
        })
    }
    val others = if (s.over || s.phase == CallPhase.RINGING_HERE) emptyList() else s.members
    val mine = myPicture?.takeIf { egl != null }

    Box(Modifier.fillMaxSize().background(CallBackground)) {
        // Nobody else is there yet: one's own camera fills the screen, as in a mirror.
        if (others.isEmpty() && mine != null) key(mine) { VideoView(mine, egl!!, mirror = front, overlay = false, modifier = Modifier.fillMaxSize()) }

        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 12.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Lock, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.call_encrypted), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelMedium)
            }
            if (others.isEmpty() && mine == null) { Spacer(Modifier.height(56.dp)); GroupAvatar(s.groupId.orEmpty(), groupPhoto, size = 128.dp); Spacer(Modifier.height(20.dp)) }
            else Spacer(Modifier.height(10.dp))
            Text(groupName, color = Color.White, style = if (others.isEmpty()) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(status, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { if (s.phase != CallPhase.ACTIVE || reconnecting) liveRegion = LiveRegionMode.Polite })
            if (s.hand && !s.over) Text(stringResource(R.string.call_hand_yours), color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodyMedium)
            // A screen someone shows gets the room; the others stand in a row beneath it. With two screens, the one tapped.
            val showing = others.filter { it.screen && it.camera && it.connected }
            var chosen by remember(s.callId) { mutableStateOf<String?>(null) }
            val spot = showing.firstOrNull { it.userId == chosen } ?: showing.firstOrNull()
            if (spot != null) Text(stringResource(R.string.call_screen_theirs, names[spot.userId] ?: unknown), color = Color.White.copy(alpha = 0.9f),
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (s.screen && !s.over) { Spacer(Modifier.height(8.dp)); ScreenSharingBar() }

            if (others.isEmpty()) Spacer(Modifier.weight(1f))
            else if (spot != null) {
                Spacer(Modifier.height(12.dp))
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    key(spot.userId) { Tile(spot, names[spot.userId] ?: unknown, avatars[spot.userId] ?: 0, pictures[spot.userId], egl, Modifier.weight(1f).fillMaxWidth(), whole = true) }
                    val rest = others.filter { it.userId != spot.userId }
                    if (rest.isNotEmpty()) Row(Modifier.fillMaxWidth().height(116.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in rest) key(m.userId) {
                            val name = names[m.userId] ?: unknown
                            val alsoShows = m in showing
                            val say = stringResource(R.string.call_screen_show, name)
                            Tile(m, name, avatars[m.userId] ?: 0, pictures[m.userId], egl,
                                Modifier.width(96.dp).fillMaxHeight().then(if (alsoShows) Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = say, role = Role.Button) { chosen = m.userId } else Modifier))
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            else {
                Spacer(Modifier.height(12.dp))
                val columns = tileColumns(others.size)
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in others.chunked(columns)) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in row) key(m.userId) {
                            Tile(m, names[m.userId] ?: unknown, avatars[m.userId] ?: 0, pictures[m.userId], egl, Modifier.weight(1f).fillMaxHeight())
                        }
                        if (row.size < columns) Spacer(Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            controls()
        }

        // One's own picture, small in the corner, once others fill the screen.
        if (others.isNotEmpty() && mine != null) key(mine) {
            VideoView(mine, egl!!, mirror = front, overlay = true,
                modifier = Modifier.align(Alignment.BottomEnd).systemBarsPadding().padding(bottom = 124.dp, end = 20.dp).size(width = 84.dp, height = 126.dp).clip(RoundedCornerShape(12.dp)))
        }
    }
}

/** One of the others in the call. */
@Composable
private fun Tile(m: CallMember, name: String, avatarVersion: Int, picture: VideoTrack?, egl: EglBase?, modifier: Modifier,
                 /** The picture is a screen and is shown whole. */
                 whole: Boolean = false) {
    Box(modifier.testTag("tile-${m.userId}").clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
        val shown = picture?.takeIf { m.camera && m.connected && egl != null }
        if (shown != null) key(shown) { VideoView(shown, egl!!, mirror = false, overlay = false, modifier = Modifier.fillMaxSize(), fit = whole) }
        else Avatar(m.userId, name, avatarVersion, size = 72.dp)
        if (!m.connected) Text(stringResource(R.string.call_connecting), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp))
        if (m.hand) {
            val says = stringResource(R.string.call_hand_theirs, name)
            Text("✋", fontSize = 22.sp, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).padding(6.dp)
                .clearAndSetSemantics { contentDescription = says })
        }
        Text(name, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 8.dp, vertical = 3.dp))
    }
}

/** Who is in a call, for one line: the first few by name, the rest counted. */
internal fun inCallNames(names: List<String>): String =
    names.take(3).joinToString(", ") + if (names.size > 3) " +${names.size - 3}" else ""

/** The bar atop a group's chat while a call runs in the group: join it, or go back to it. [people]: the names of those in it. */
@Composable
fun GroupCallBanner(bar: GroupCallBar, video: Boolean, people: List<String>, onJoin: () -> Unit, onOpen: () -> Unit) {
    if (bar == GroupCallBar.NONE) return
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (video) Icons.Filled.Videocam else Icons.Filled.Call, null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                if (bar == GroupCallBar.RETURN) stringResource(R.string.call_group_in_it)
                else if (people.isEmpty()) stringResource(if (video) R.string.call_video else R.string.call_voice)
                else stringResource(R.string.call_group_running, stringResource(if (video) R.string.call_video else R.string.call_voice), inCallNames(people)),
                Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (bar == GroupCallBar.RETURN) TextButton(onClick = onOpen) { Text(stringResource(R.string.call_group_open)) }
            else Button(onClick = onJoin) { Text(stringResource(R.string.call_group_join)) }
        }
    }
}

/**
 * Calling a group makes its members' phones ring: asked first, as WhatsApp does. With more than one other member
 * ([members]: id and name) one can untick those who should not ring. [onStart] gets who rings — null: everyone.
 */
@Composable
fun StartGroupCallDialog(groupName: String, video: Boolean, members: List<Pair<String, String>> = emptyList(), onDismiss: () -> Unit, onStart: (Set<String>?) -> Unit) {
    val choose = members.size > 1
    // Kept by who is NOT to ring: the list may change under the dialog (a name arrives, someone joins the group), and
    // nobody who was unticked may ring because of that.
    val unticked = remember { mutableStateListOf<String>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column {
                Text(stringResource(when {
                    choose -> if (video) R.string.call_group_ask_some_video else R.string.call_group_ask_some_voice
                    else -> if (video) R.string.call_group_ask_video else R.string.call_group_ask_voice
                }, groupName))
                if (choose) {
                    Spacer(Modifier.height(12.dp))
                    Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                        for ((id, name) in members) Row(
                            Modifier.fillMaxWidth().toggleable(value = id !in unticked, role = Role.Checkbox) { on -> if (on) unticked -= id else if (id !in unticked) unticked += id }
                                .testTag("ring-$id").padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = id !in unticked, onCheckedChange = null)
                            Spacer(Modifier.width(12.dp))
                            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            val ring = members.map { it.first }.filter { it !in unticked }
            TextButton(enabled = !choose || ring.isNotEmpty(), onClick = { onStart(if (!choose || ring.size == members.size) null else ring.toSet()) }) {
                Text(stringResource(R.string.call_group_start))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Asks, then calls the group [groupId] — everyone in it, or those left ticked. */
@Composable
fun StartGroupCall(groupId: String, groupName: String, video: Boolean, onDismiss: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val group by remember(groupId) { c.groups.groupFlow(groupId) }.collectAsStateWithLifecycle(initialValue = null)
    val people by remember { c.contacts.byId() }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val unknown = stringResource(R.string.unknown_name)
    val self = c.selfId
    val members = group?.members.orEmpty().map { it.userId }.filter { it != self }.map { it to (people[it]?.displayName ?: unknown) }.sortedBy { it.second.lowercase() }
    StartGroupCallDialog(groupName, video, members, onDismiss) { ring -> onDismiss(); CallActivity.callGroup(context, groupId, video, ring) }
}
