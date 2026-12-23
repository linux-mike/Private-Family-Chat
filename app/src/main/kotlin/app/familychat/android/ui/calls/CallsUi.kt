package app.familychat.android.ui.calls

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Button
import app.familychat.protocol.groupIdOf
import app.familychat.protocol.isGroupChat
import app.familychat.android.ui.groups.GroupAvatar
import app.familychat.android.call.groupCallBar
import app.familychat.android.call.StartGroupCall
import app.familychat.android.call.GroupCallBar
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Link
import app.familychat.protocol.CallLink
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.call.CallActivity
import app.familychat.android.call.callDuration
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.core.call.CallOutcome
import app.familychat.core.call.CallRecord
import app.familychat.core.msg.ChatMessage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import app.familychat.android.ui.common.inLanguage
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private fun missed(r: CallRecord, outgoing: Boolean) = !outgoing && r.outcome == CallOutcome.MISSED

/** "Voice call", "Missed video call"; in a group's chat ([group]) "Group voice call", "Missed group video call". */
fun callTitle(context: Context, r: CallRecord, outgoing: Boolean, group: Boolean = false): String = context.getString(when {
    r.link -> if (r.video) R.string.call_link_video else R.string.call_link_voice
    missed(r, outgoing) -> if (group) { if (r.video) R.string.call_group_missed_video else R.string.call_group_missed_voice }
        else if (r.video) R.string.call_missed_video else R.string.call_missed_voice
    group -> if (r.video) R.string.call_group_video else R.string.call_group_voice
    else -> if (r.video) R.string.call_video else R.string.call_voice
})

/** What became of it: how long it lasted, or why it did not take place. */
fun callDetail(context: Context, r: CallRecord, outgoing: Boolean): String = when (r.outcome) {
    CallOutcome.ANSWERED -> callDuration(r.seconds)
    CallOutcome.MISSED -> context.getString(R.string.call_detail_missed)
    CallOutcome.DECLINED -> context.getString(R.string.call_detail_declined)
    CallOutcome.NO_ANSWER -> context.getString(R.string.call_detail_no_answer)
    CallOutcome.BUSY -> context.getString(R.string.call_detail_busy)
    CallOutcome.CANCELLED -> context.getString(R.string.call_detail_cancelled)
    CallOutcome.FAILED -> context.getString(R.string.call_detail_failed)
}

/** The line under a chat's name when a call is the last thing in it. */
fun callPreview(context: Context, m: ChatMessage): String {
    val r = CallRecord.parse(m.body) ?: return context.getString(R.string.call_voice)
    val title = (if (r.video) "\uD83C\uDFA5 " else "\uD83D\uDCDE ") + callTitle(context, r, m.outgoing, isGroupChat(m.peerUserId))
    return if (r.outcome == CallOutcome.ANSWERED) "$title (${callDuration(r.seconds)})" else title
}

private val timeFmt by inLanguage { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }
private val dateFmt by inLanguage { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
private fun time(ms: Long) = timeFmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/** A call in the chat it belongs to. Tapping calls again, the same way. */
@Composable
fun CallLine(m: ChatMessage, onCall: (video: Boolean) -> Unit) {
    val context = LocalContext.current
    val r = remember(m.body) { CallRecord.parse(m.body) } ?: return
    val wasMissed = missed(r, m.outgoing)
    Box(Modifier.fillMaxWidth().padding(vertical = 3.dp), contentAlignment = if (m.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(color = app.familychat.android.ui.theme.FamilyChatTheme.chatColors.incomingBubble, shape = RoundedCornerShape(18.dp), shadowElevation = 1.dp,
            modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp))
                .clickable(onClickLabel = stringResource(R.string.call_again), role = Role.Button) { onCall(r.video) }) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(if (wasMissed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(if (r.video) Icons.Filled.Videocam else Icons.Filled.Call, null,
                        tint = if (wasMissed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(callTitle(context, r, m.outgoing, isGroupChat(m.peerUserId)), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(callDetail(context, r, m.outgoing) + " · " + time(m.sentAt), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** How many calls were missed since the list of calls was last looked at ([seenAt]: the newest call it showed then). */
fun missedSince(calls: List<ChatMessage>, seenAt: Long): Int =
    calls.count { m -> !m.outgoing && m.sentAt > seenAt && CallRecord.parse(m.body)?.outcome == CallOutcome.MISSED }

/** Every call made, taken or missed, newest first. */
@Composable
fun CallsList(modifier: Modifier = Modifier, onOpenChat: (String) -> Unit, onNewLink: () -> Unit = {}) {
    val c = container()
    val context = LocalContext.current
    val calls by c.messages.calls().collectAsStateWithLifecycle(initialValue = null)
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val groups by remember { c.groups.groupsFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val ongoing by c.calls.ongoing.collectAsStateWithLifecycle()
    val current by c.calls.state.collectAsStateWithLifecycle()
    val selfId = c.selfId.orEmpty()
    var askGroup by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }   // group, its name, with video
    askGroup?.let { (groupId, groupName, video) ->
        StartGroupCall(groupId, groupName, video) { askGroup = null }
    }
    val list = calls
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {   // room for the round button
        item(key = "new-link") {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onNewLink).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                LinkBadge()
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.call_link_new), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(stringResource(R.string.call_link_new_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (list != null && list.isEmpty()) item(key = "empty") {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.calls_empty), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(list.orEmpty(), key = { "${it.peerUserId}/${it.outgoing}/${it.id}" }) { m ->
            val r = CallRecord.parse(m.body) ?: return@items
            if (r.link) {
                // A call by link: its line stands for the link, and takes this phone back into its room.
                val link = groupIdOf(m.peerUserId)?.let { CallLink(it, r.video) } ?: return@items
                val inIt = current?.takeIf { !it.over && it.groupId == link.roomId } != null
                val enter = { if (inIt) CallActivity.show(context) else { c.callLink.value = link } }
                Row(Modifier.fillMaxWidth().clickable(onClick = enter).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    LinkBadge()
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.call_link_title), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface)
                        Text(whenOf(m.sentAt) + if (r.outcome == CallOutcome.ANSWERED) " · " + callDuration(r.seconds) else "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = enter) {
                        Icon(if (r.video) Icons.Filled.Videocam else Icons.Filled.Call, stringResource(R.string.call_link_join), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                return@items
            }
            val person = people[m.peerUserId]
            val groupId = groupIdOf(m.peerUserId)
            val group = groupId?.let { id -> groups.firstOrNull { it.id == id } }
            val name = (if (groupId != null) group?.name?.takeIf { it.isNotBlank() } else person?.displayName) ?: stringResource(R.string.unknown_name)
            val wasMissed = missed(r, m.outgoing)
            val whenText = whenOf(m.sentAt)
            val direction = stringResource(if (wasMissed) R.string.calls_missed else if (m.outgoing) R.string.calls_outgoing else R.string.calls_incoming)
            Row(Modifier.fillMaxWidth().clickable { onOpenChat(m.peerUserId) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (groupId != null) GroupAvatar(groupId, group?.photo) else Avatar(m.peerUserId, name, person?.avatarVersion ?: 0)
                Column(Modifier.weight(1f)) {
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                        color = if (wasMissed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (wasMissed) Icons.AutoMirrored.Filled.CallMissed else if (m.outgoing) Icons.AutoMirrored.Filled.CallMade else Icons.AutoMirrored.Filled.CallReceived,
                            direction, tint = if (wasMissed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(whenText + if (r.outcome == CallOutcome.ANSWERED) " · " + callDuration(r.seconds) else "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (groupId != null) {
                    // A group's call: the one that is still running can be joined from its own line.
                    if (group != null && group.has(selfId) && group.members.size >= 2) {
                        val running = ongoing[groupId]
                        val bar = groupCallBar(running, selfId, current)
                        if (bar == GroupCallBar.JOIN && running?.callId == m.id) Button(onClick = { CallActivity.joinGroup(context, groupId, running.video) }) { Text(stringResource(R.string.call_group_join)) }
                        else IconButton(onClick = {
                            when (bar) {
                                GroupCallBar.RETURN -> CallActivity.show(context)
                                GroupCallBar.JOIN -> CallActivity.joinGroup(context, groupId, r.video)
                                GroupCallBar.NONE -> askGroup = Triple(groupId, name, r.video)
                            }
                        }) {
                            Icon(if (r.video) Icons.Filled.Videocam else Icons.Filled.Call, stringResource(if (r.video) R.string.call_group_video else R.string.call_group_voice), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                } else if (person != null && !person.removed) IconButton(onClick = { CallActivity.call(context, m.peerUserId, r.video) }) {
                    Icon(if (r.video) Icons.Filled.Videocam else Icons.Filled.Call, stringResource(if (r.video) R.string.call_video else R.string.call_voice), tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** "Today, 14:05" */
@Composable
private fun whenOf(at: Long): String {
    val day = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (day) {
        LocalDate.now() -> stringResource(R.string.today)
        LocalDate.now().minusDays(1) -> stringResource(R.string.yesterday)
        else -> dateFmt.format(day)
    } + ", " + time(at)
}

/** The round sign of a call link, where a person's or a group's picture would be. */
@Composable
private fun LinkBadge() {
    Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Link, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(24.dp))
    }
}

/** Whom to call: everyone on the server, with a button for a voice call and one for a video call. */
@Composable
fun NewCallScreen(onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val members by c.contacts.contacts().collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(Unit) { c.refreshMembers() }
    Scaffold(topBar = { BackTopBar(stringResource(R.string.new_call), onBack) }) { pad ->
        val list = members
        if (list != null && list.isEmpty()) {
            Text(stringResource(R.string.members_empty), Modifier.fillMaxSize().padding(pad).padding(32.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(list.orEmpty(), key = { it.userId }) { m ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(m.userId, m.displayName, m.avatarVersion)
                    Spacer(Modifier.width(12.dp))
                    Text(m.displayName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { CallActivity.call(context, m.userId, false); onBack() }) {
                        Icon(Icons.Filled.Call, stringResource(R.string.call_voice_person, m.displayName), tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = { CallActivity.call(context, m.userId, true); onBack() }) {
                        Icon(Icons.Filled.Videocam, stringResource(R.string.call_video_person, m.displayName), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
