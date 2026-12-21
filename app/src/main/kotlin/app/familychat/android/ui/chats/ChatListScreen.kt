@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.chats

import app.familychat.android.ui.calls.callPreview
import androidx.compose.material.icons.filled.Call
import app.familychat.protocol.groupIdOf
import app.familychat.android.ui.groups.groupNoteText
import app.familychat.android.ui.groups.GroupAvatar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.data.ChatSummary
import app.familychat.android.ui.chat.StatusTick
import app.familychat.android.ui.chat.formatListTime
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.previewText
import app.familychat.android.ui.common.brandBarColors
import app.familychat.android.ui.common.container
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.MsgKind
import app.familychat.core.net.ConnState

@Composable
fun ChatListScreen(isAdmin: Boolean, onOpenChat: (String) -> Unit, onNewChat: () -> Unit, onNewGroup: () -> Unit, onProfile: () -> Unit, onInvite: () -> Unit, onSettings: () -> Unit, onCalls: () -> Unit) {
    val c = container()
    val chats by c.messages.chats().collectAsStateWithLifecycle(initialValue = null)
    val conn by c.connState.collectAsStateWithLifecycle()
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val names = remember(people) { people.mapValues { it.value.displayName } }
    var menu by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.app_name))
                        if (conn != ConnState.CONNECTED) Text(stringResource(R.string.state_connecting), style = MaterialTheme.typography.labelMedium)
                    }
                },
                actions = {
                    IconButton(onClick = onCalls) { Icon(Icons.Filled.Call, stringResource(R.string.calls_title)) }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.menu)) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.new_group)) }, { menu = false; onNewGroup() })
                        DropdownMenuItem({ Text(stringResource(R.string.menu_profile)) }, { menu = false; onProfile() })
                        if (isAdmin) DropdownMenuItem({ Text(stringResource(R.string.menu_invite)) }, { menu = false; onInvite() })
                        DropdownMenuItem({ Text(stringResource(R.string.menu_settings)) }, { menu = false; onSettings() })
                    }
                },
                colors = brandBarColors(),
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onNewChat, containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary) {
                Icon(Icons.AutoMirrored.Filled.Chat, stringResource(R.string.new_chat))
            }
        },
    ) { pad ->
        val list = chats
        if (list != null && list.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(pad).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.chats_empty_title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.chats_empty_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(pad)) {
                items(list.orEmpty(), key = { it.peerUserId }) { chat ->
                    ChatRow(chat, c.selfId.orEmpty(), names) { onOpenChat(chat.peerUserId) }
                    HorizontalDivider(Modifier.padding(start = 76.dp), color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun ChatRow(chat: ChatSummary, selfId: String, names: Map<String, String>, onClick: () -> Unit) {
    val colors = FamilyChatTheme.chatColors
    val last = chat.lastMessage
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (chat.isGroup) GroupAvatar(groupIdOf(chat.peerUserId).orEmpty(), chat.groupPhoto) else Avatar(chat.peerUserId, chat.displayName, chat.avatarVersion)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.displayName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (chat.unreadCount > 0) FontWeight.Bold else FontWeight.Medium)
                if (last != null) Text(formatListTime(last.serverTimestamp ?: last.sentAt), style = MaterialTheme.typography.labelMedium,
                    color = if (chat.unreadCount > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (last != null && last.outgoing && last.kind == MsgKind.TEXT) {
                    StatusTick(last.status, onBubble = false, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                }
                val context = LocalContext.current
                val you = stringResource(R.string.you)
                val unknown = stringResource(R.string.unknown_name)
                val preview = when (last?.kind) {
                    MsgKind.UNDECRYPTABLE -> stringResource(R.string.preview_undecryptable)
                    MsgKind.UNSUPPORTED -> stringResource(R.string.preview_unsupported)
                    MsgKind.CALL -> callPreview(context, last)
                    MsgKind.SECURITY_CODE_CHANGED -> stringResource(R.string.preview_security_changed)
                    MsgKind.GROUP_NOTE -> groupNoteText(context, last, selfId) { id -> if (id == selfId) you else names[id] ?: unknown }.orEmpty()
                    else -> last?.let { m ->
                        val text = previewText(context, m)
                        // in a group, who said it comes first
                        if (chat.isGroup && !m.outgoing) stringResource(R.string.preview_from, chat.lastSenderName ?: stringResource(R.string.unknown_name), text) else text
                    }.orEmpty()
                }
                Text(preview, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (chat.unreadCount > 0) {
                    val label = stringResource(R.string.unread_count, chat.unreadCount)
                    Box(Modifier.padding(start = 8.dp).defaultMinSize(22.dp, 22.dp).clip(CircleShape).background(colors.unreadBadge)
                        .padding(horizontal = 6.dp).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                        Text(if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(), color = colors.onUnreadBadge,
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
