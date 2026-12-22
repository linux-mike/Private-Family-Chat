@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package app.familychat.android.ui.chat

import app.familychat.android.call.groupCallBar
import app.familychat.android.call.StartGroupCallDialog
import app.familychat.android.call.GroupCallBar
import app.familychat.android.call.GroupCallBanner
import app.familychat.android.ui.calls.CallLine
import app.familychat.android.call.CallActivity
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.flowOf
import app.familychat.protocol.groupIdOf
import app.familychat.android.ui.groups.senderColor
import app.familychat.android.ui.groups.groupNoteText
import app.familychat.android.ui.groups.GroupAvatar
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.openFile
import app.familychat.android.ui.common.shareFile
import app.familychat.android.ui.media.rememberSaveAction
import app.familychat.protocol.AttachmentKind
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.brandBarColors
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.copyToClipboard
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.TimelineItem
import app.familychat.core.msg.chatTimeline
import app.familychat.core.msg.shownAt
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val dateFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val shortDateFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)

private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
fun formatTime(ms: Long): String = timeFmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
fun formatListTime(ms: Long): String = if (day(ms) == LocalDate.now()) formatTime(ms) else shortDateFmt.format(day(ms))

@Composable
fun StatusTick(status: MsgStatus, onBubble: Boolean, modifier: Modifier = Modifier) {
    val colors = FamilyChatTheme.chatColors
    val muted = if (onBubble) colors.onOutgoingBubble.copy(alpha = 0.8f) else colors.tick
    val read = if (onBubble) colors.readTick else MaterialTheme.colorScheme.tertiary
    when (status) {
        MsgStatus.PENDING -> Icon(Icons.Filled.Schedule, stringResource(R.string.status_pending), modifier, tint = muted)
        MsgStatus.SENT -> Icon(Icons.Filled.Done, stringResource(R.string.status_sent), modifier, tint = muted)
        MsgStatus.DELIVERED -> Icon(Icons.Filled.DoneAll, stringResource(R.string.status_delivered), modifier, tint = muted)
        MsgStatus.READ -> Icon(Icons.Filled.DoneAll, stringResource(R.string.status_read), modifier, tint = read)
        MsgStatus.FAILED -> Icon(Icons.Filled.ErrorOutline, stringResource(R.string.status_failed), modifier,
            tint = if (onBubble) colors.onOutgoingBubble else MaterialTheme.colorScheme.error)
        else -> Unit
    }
}

@Composable
fun ChatScreen(peerUserId: String, onBack: () -> Unit, onContact: () -> Unit, onMedia: () -> Unit, onView: (ChatMessage) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val contact by c.contacts.contact(peerUserId).collectAsStateWithLifecycle(initialValue = null)
    val messages by c.messages.messages(peerUserId).collectAsStateWithLifecycle(initialValue = emptyList())
    val typingSet by c.typing.collectAsStateWithLifecycle()
    // A group chat: [peerUserId] is the group's chat id, and the people in it are looked up by id.
    val groupId = remember(peerUserId) { groupIdOf(peerUserId) }
    val isGroup = groupId != null
    val groupFlow = remember(groupId) { if (groupId != null) c.groups.groupFlow(groupId) else flowOf(null) }
    val group by groupFlow.collectAsStateWithLifecycle(initialValue = null)
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val selfId = c.selfId.orEmpty()
    val unknown = stringResource(R.string.unknown_name)
    val you = stringResource(R.string.you)
    fun nameOf(id: String) = if (id == selfId) you else people[id]?.displayName ?: unknown
    val name = group?.name ?: contact?.displayName ?: (if (isGroup) "" else unknown)
    val removed = contact?.removed == true
    val inGroup = group?.has(selfId) == true
    val memberLine = remember(group, people) {
        group?.let { g ->
            val others = g.members.filter { it.userId != selfId }.map { people[it.userId]?.displayName ?: unknown }.sortedWith(String.CASE_INSENSITIVE_ORDER)
            (if (g.has(selfId)) others + you else others).joinToString(", ")
        }
    }
    var confirmExit by remember { mutableStateOf(false) }
    var draft by rememberSaveable(peerUserId) { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var lastTypingSent by remember { mutableLongStateOf(0L) }
    val listState = rememberLazyListState()
    val save = rememberSaveAction()
    LaunchedEffect(Unit) { c.notices.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }

    fun tap(m: ChatMessage) {
        val a = m.attachment
        val path = m.filePath()
        when {
            m.outgoing && m.status == MsgStatus.FAILED -> scope.launch { c.retry(m.id) }
            a == null -> Unit
            path == null -> if (m.fileState() == FileState.WAITING) c.download(peerUserId, m.id)
            a.kind == AttachmentKind.VOICE -> c.voicePlayer.toggle(path)
            a.kind == AttachmentKind.FILE -> if (!openFile(context, path, a.mime)) Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show()
            else -> onView(m)
        }
    }

    LifecycleResumeEffect(peerUserId) {
        c.openChat.value = peerUserId; resumed = true
        onPauseOrDispose { if (c.openChat.value == peerUserId) c.openChat.value = null; resumed = false; c.setTyping(peerUserId, false); c.voicePlayer.stop() }
    }
    val newestKey = messages.lastOrNull()?.let { it.id + it.outgoing }
    LaunchedEffect(newestKey, resumed) { if (resumed) c.markRead(peerUserId) }
    LaunchedEffect(newestKey) { if (listState.firstVisibleItemIndex <= 3) listState.animateScrollToItem(0) }

    val items = remember(messages) { chatTimeline(messages, ZoneId.systemDefault()).asReversed() }
    // In a group, the first message of each run of one person's messages carries their name and picture.
    val runStarts = remember(messages, isGroup) {
        if (!isGroup) emptySet() else buildSet {
            var prev: ChatMessage? = null
            for (m in messages) {
                if (!m.outgoing && m.kind == MsgKind.TEXT && (prev == null || prev.outgoing || prev.kind != MsgKind.TEXT || prev.senderUserId != m.senderUserId)) add(m.id)
                prev = m
            }
        }
    }

    // The call that is running in this group, if any: it can be joined, and one's own leads back to the call screen.
    val ongoingCalls by c.calls.ongoing.collectAsStateWithLifecycle()
    val currentCall by c.calls.state.collectAsStateWithLifecycle()
    val running = groupId?.let { ongoingCalls[it] }
    val callBar = groupCallBar(running, selfId, currentCall)
    var askGroupCall by remember { mutableStateOf<Boolean?>(null) }   // the video flag of the call asked about
    val groupCall: (Boolean) -> Unit = { video ->
        when (callBar) {
            GroupCallBar.RETURN -> CallActivity.show(context)
            GroupCallBar.JOIN -> groupId?.let { CallActivity.joinGroup(context, it, video) }
            GroupCallBar.NONE -> askGroupCall = video
        }
    }
    askGroupCall?.let { video ->
        StartGroupCallDialog(name, video, onDismiss = { askGroupCall = null }) { askGroupCall = null; groupId?.let { CallActivity.callGroup(context, it, video) } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onContact).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (groupId != null) GroupAvatar(groupId, group?.photo, size = 36.dp) else Avatar(peerUserId, name, contact?.avatarVersion ?: 0, size = 36.dp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            if (isGroup) memberLine?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium) }
                            else if (peerUserId in typingSet) Text(stringResource(R.string.typing), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (!isGroup && !removed) {
                        IconButton(onClick = { CallActivity.call(context, peerUserId, video = true) }) { Icon(Icons.Filled.Videocam, stringResource(R.string.call_video)) }
                        IconButton(onClick = { CallActivity.call(context, peerUserId, video = false) }) { Icon(Icons.Filled.Call, stringResource(R.string.call_voice)) }
                    }
                    // A group can be called while this phone is in it and it is not alone there.
                    if (isGroup && inGroup && (group?.members?.size ?: 0) >= 2) {
                        IconButton(onClick = { groupCall(true) }) { Icon(Icons.Filled.Videocam, stringResource(if (callBar == GroupCallBar.JOIN) R.string.call_group_join_video else R.string.call_group_video)) }
                        IconButton(onClick = { groupCall(false) }) { Icon(Icons.Filled.Call, stringResource(if (callBar == GroupCallBar.JOIN) R.string.call_group_join_voice else R.string.call_group_voice)) }
                    }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.menu)) }
                    DropdownMenu(menu, { menu = false }) {
                        if (isGroup) {
                            DropdownMenuItem({ Text(stringResource(R.string.group_info)) }, { menu = false; onContact() })
                            DropdownMenuItem({ Text(stringResource(R.string.view_media)) }, { menu = false; onMedia() })
                            // as in WhatsApp: leave first, and only then can the group be deleted from this phone
                            if (inGroup) DropdownMenuItem({ Text(stringResource(R.string.group_exit)) }, { menu = false; confirmExit = true })
                            else if (group != null) DropdownMenuItem({ Text(stringResource(R.string.group_delete)) }, { menu = false; confirmDelete = true })
                        } else {
                            DropdownMenuItem({ Text(stringResource(R.string.contact_info)) }, { menu = false; onContact() })
                            DropdownMenuItem({ Text(stringResource(R.string.delete_chat)) }, { menu = false; confirmDelete = true })
                        }
                    }
                },
                colors = brandBarColors(),
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            if (isGroup && inGroup) GroupCallBanner(callBar, video = running?.video == true, people = ((running?.members ?: emptySet()) - selfId).map { people[it]?.displayName ?: unknown },
                onJoin = { groupCall(running?.video == true) }, onOpen = { CallActivity.show(context) })
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, reverseLayout = true,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(items, key = { it.key }) { item ->
                    when (item) {
                        is TimelineItem.Day -> Notice(when (item.date) {
                            LocalDate.now() -> stringResource(R.string.today)
                            LocalDate.now().minusDays(1) -> stringResource(R.string.yesterday)
                            else -> dateFmt.format(item.date)
                        })
                        is TimelineItem.Msg -> when (item.message.kind) {
                            MsgKind.GROUP_NOTE -> groupNoteText(context, item.message, selfId, ::nameOf)?.let { Notice(it) }
                            MsgKind.TEXT -> Bubble(item.message,
                                inGroupChat = isGroup,
                                sender = item.message.senderUserId?.takeIf { item.message.id in runStarts }?.let { id -> Sender(id, nameOf(id), people[id]?.avatarVersion ?: 0) },
                                onTap = { tap(item.message) },
                                onCopy = { copyToClipboard(context, item.message.body); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show() },
                                onSave = { item.message.attachment?.let(save) },
                                onShare = { val m = item.message; val path = m.filePath(); if (path != null) shareFile(context, path, m.attachment!!.mime) })
                            MsgKind.UNDECRYPTABLE -> Notice(stringResource(R.string.notice_undecryptable))
                            MsgKind.UNSUPPORTED -> Notice(stringResource(R.string.notice_unsupported))
                            MsgKind.CALL -> CallLine(item.message) { video ->
                                if (isGroup) { if (inGroup && (group?.members?.size ?: 0) >= 2) groupCall(video) }
                                else if (!removed) CallActivity.call(context, peerUserId, video)
                            }
                            MsgKind.SECURITY_CODE_CHANGED -> Notice(stringResource(R.string.notice_security_changed, name))
                        }
                    }
                }
            }
            if (isGroup && group == null) {
                // not known yet (still loading): neither the input bar nor a notice
            } else if (isGroup && !inGroup) {
                Text(stringResource(R.string.group_not_member), Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (removed) {
                Text(stringResource(R.string.contact_removed_notice, name), Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Composer(peerUserId, draft,
                    onDraftChange = {
                        draft = it.take(16_000)
                        val now = System.currentTimeMillis()
                        if (it.isEmpty()) { c.setTyping(peerUserId, false); lastTypingSent = 0 }
                        else if (now - lastTypingSent > 3_000) { c.setTyping(peerUserId, true); lastTypingSent = now }
                    },
                    onSend = {
                        val text = draft.trim()
                        if (text.isNotEmpty()) {
                            draft = ""; lastTypingSent = 0
                            c.setTyping(peerUserId, false)
                            scope.launch { c.sendText(peerUserId, text); listState.animateScrollToItem(0) }
                        }
                    },
                    takeCaption = { draft.trim().also { if (it.isNotEmpty()) { draft = ""; lastTypingSent = 0; c.setTyping(peerUserId, false) } } })
            }
        }
    }
    if (confirmExit && groupId != null) {
        AlertDialog(onDismissRequest = { confirmExit = false },
            text = { Text(stringResource(R.string.group_exit_confirm, name)) },
            confirmButton = {
                TextButton({
                    confirmExit = false
                    scope.launch { try { c.leaveGroup(groupId) } catch (e: IllegalStateException) { } catch (e: IllegalArgumentException) { } }
                }) { Text(stringResource(R.string.group_exit_action)) }
            },
            dismissButton = { TextButton({ confirmExit = false }) { Text(stringResource(R.string.cancel)) } })
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            text = { Text(if (isGroup) stringResource(R.string.group_delete_confirm, name) else stringResource(R.string.delete_chat_confirm)) },
            confirmButton = { TextButton({ confirmDelete = false; scope.launch { c.deleteChat(peerUserId) }; onBack() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

/** Who wrote a message in a group chat, shown with the first message of a run. */
private class Sender(val userId: String, val name: String, val avatarVersion: Int)

@Composable
private fun Notice(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp)) {
            Text(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Bubble(m: ChatMessage, inGroupChat: Boolean = false, sender: Sender? = null, onTap: () -> Unit, onCopy: () -> Unit, onSave: () -> Unit, onShare: () -> Unit) {
    val colors = FamilyChatTheme.chatColors
    val failed = m.outgoing && m.status == MsgStatus.FAILED
    val att = m.attachment
    val picture = att != null && (att.kind == AttachmentKind.IMAGE || att.kind == AttachmentKind.VIDEO)
    val bg = when { failed -> MaterialTheme.colorScheme.error; m.outgoing -> colors.outgoingBubble; else -> colors.incomingBubble }
    val fg = when { failed -> MaterialTheme.colorScheme.onError; m.outgoing -> colors.onOutgoingBubble; else -> colors.onIncomingBubble }
    val shape = if (m.outgoing) RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp) else RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)
    var menu by remember { mutableStateOf(false) }
    val hasFile = m.filePath() != null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.outgoing) Arrangement.End else Arrangement.Start) {
        if (inGroupChat && !m.outgoing) {
            // the writer's picture beside the first message of their run; the rest line up under it
            if (sender != null) Avatar(sender.userId, sender.name, sender.avatarVersion, size = 28.dp) else Spacer(Modifier.width(28.dp))
            Spacer(Modifier.width(6.dp))
        }
        Box {
            Column(
                Modifier.widthIn(max = 320.dp).clip(shape).background(bg)
                    .combinedClickable(onClick = onTap, onLongClick = { if (hasFile) menu = true else if (m.body.isNotEmpty()) onCopy() })
                    .padding(horizontal = if (picture) 4.dp else 12.dp, vertical = if (picture) 4.dp else 7.dp),
                horizontalAlignment = Alignment.End,
            ) {
                if (sender != null) Text(sender.name, color = senderColor(sender.userId), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Start).padding(start = if (picture) 8.dp else 0.dp, end = if (picture) 8.dp else 0.dp, bottom = 2.dp))
                if (att != null) AttachmentBody(m, fg, Modifier.align(Alignment.Start))
                if (m.body.isNotEmpty()) {
                    Text(m.body, color = fg, style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.align(Alignment.Start).then(if (picture) Modifier.widthIn(max = 248.dp).padding(start = 8.dp, end = 8.dp, top = 6.dp) else Modifier))
                }
                Row(Modifier.padding(horizontal = if (picture) 8.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (failed) (if (att?.failure != null) failureText(att) else stringResource(R.string.status_failed)) else formatTime(m.shownAt()),
                        color = fg.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
                    if (m.outgoing) { Spacer(Modifier.width(4.dp)); StatusTick(m.status, onBubble = true, Modifier.size(16.dp)) }
                }
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.save)) }, { menu = false; onSave() })
                DropdownMenuItem({ Text(stringResource(R.string.share)) }, { menu = false; onShare() })
                if (m.body.isNotEmpty()) DropdownMenuItem({ Text(stringResource(R.string.copy)) }, { menu = false; onCopy() })
            }
        }
    }
}
