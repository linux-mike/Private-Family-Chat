@file:OptIn(ExperimentalFoundationApi::class)

package app.familychat.android.ui.chats

import androidx.compose.runtime.LaunchedEffect
import app.familychat.core.chats.shown
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import app.familychat.android.data.ChatListInfo
import app.familychat.core.chats.Arranged
import app.familychat.core.chats.ChatFilter
import app.familychat.core.chats.ChatPrefs
import app.familychat.core.chats.FAVOURITES
import app.familychat.core.chats.ListedChat
import app.familychat.core.chats.arrange
import app.familychat.core.chats.muted
import app.familychat.core.chats.pinned
import kotlinx.coroutines.launch
import app.familychat.android.ui.chat.pinNoteText
import app.familychat.android.ui.calls.callPreview
import app.familychat.protocol.groupIdOf
import app.familychat.android.ui.groups.groupNoteText
import app.familychat.android.ui.groups.GroupAvatar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import app.familychat.android.ui.common.container
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.MsgKind

/** Every chat with what its owner set for it, as the list places them. Null while they are being read. */
@Composable
fun listedChats(): List<ListedChat<ChatSummary>>? {
    val c = container()
    val chats by c.messages.chats().collectAsStateWithLifecycle(initialValue = null)
    // Nothing is shown before all three are read: a chat must not appear outside the archive for a moment.
    val prefs by c.chatPrefs.prefs().collectAsStateWithLifecycle(initialValue = null)
    val lists by c.chatPrefs.memberships().collectAsStateWithLifecycle(initialValue = null)
    return remember(chats, prefs, lists) { val p = prefs; val l = lists; chats?.let { if (p == null || l == null) null else listed(it, p, l) } }
}

/** [chats] newest first, as the store hands them out. */
fun listed(chats: List<ChatSummary>, prefs: Map<String, ChatPrefs>, lists: Map<String, Set<String>>): List<ListedChat<ChatSummary>> =
    chats.mapIndexed { i, chat -> ListedChat(chat, chat.peerUserId, (chats.size - i).toLong(), chat.unreadCount, chat.isGroup, prefs[chat.peerUserId] ?: ChatPrefs(), lists[chat.peerUserId].orEmpty()) }

/**
 * The chats: pinned ones first, then the one with the newest message. Above them the filters and, if anything is
 * archived, the way to it. With [archivedView] it shows what is archived instead, and nothing above.
 * While chats are [selected], a tap picks; otherwise it opens the chat and holding one starts picking.
 */
@Composable
fun ChatList(all: List<ListedChat<ChatSummary>>?, selected: Set<String>, onPick: (String) -> Unit, onOpenChat: (String) -> Unit, modifier: Modifier = Modifier,
             archivedView: Boolean = false, onOpenArchived: () -> Unit = {},
             /** Told which chats are on screen, whenever that changes: only those can be picked. */
             onShown: (List<ListedChat<ChatSummary>>) -> Unit = {}) {
    val c = container()
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val names = remember(people) { people.mapValues { it.value.displayName } }
    val drafts by c.messages.drafts().collectAsStateWithLifecycle(initialValue = emptyMap())
    val lists by c.chatPrefs.lists().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var filterKey by rememberSaveable { mutableStateOf(FILTER_ALL) }
    // a list that was deleted meanwhile is no filter any more
    val filter = remember(filterKey, lists) { filterOf(filterKey).takeIf { it !is ChatFilter.InList || it.id == FAVOURITES || lists.any { l -> l.id == it.id } } ?: ChatFilter.All }
    var editing by remember { mutableStateOf<ListDraft?>(null) }

    if (all != null && all.isEmpty()) {
        Column(modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.chats_empty_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.chats_empty_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val arranged = remember(all, filter) { arrange(all.orEmpty(), filter) }
    val shown = remember(arranged, archivedView) { arranged.shown(archivedView) }
    LaunchedEffect(shown) { if (all != null) onShown(shown) }
    ChatListContent(arranged, filter, lists, archivedView, selected, c.selfId.orEmpty(), names, drafts, modifier,
        onFilter = { filterKey = keyOf(it) },
        onNewList = { editing = ListDraft(null, "", emptySet()) },
        onEditList = { list -> editing = ListDraft(list.id, list.name, all.orEmpty().filter { list.id in it.lists }.map { it.id }.toSet()) },
        onClick = { id -> if (selected.isEmpty()) onOpenChat(id) else onPick(id) }, onLongClick = onPick, onOpenArchived = onOpenArchived)

    editing?.let { draft ->
        ListEditorDialog(draft, all.orEmpty().map { it.chat }, onDismiss = { editing = null },
            onSave = { name, chatIds ->
                editing = null
                scope.launch { if (draft.id == null) filterKey = keyOf(ChatFilter.InList(c.chatPrefs.createList(name, chatIds))) else { c.chatPrefs.renameList(draft.id, name); c.chatPrefs.setListChats(draft.id, chatIds) } }
            },
            onDelete = draft.id?.let { id -> { editing = null; filterKey = FILTER_ALL; scope.launch { c.chatPrefs.deleteList(id) } } })
    }
}

private const val FILTER_ALL = "all"
private fun keyOf(f: ChatFilter) = when (f) { ChatFilter.All -> FILTER_ALL; ChatFilter.Unread -> "unread"; ChatFilter.Groups -> "groups"; is ChatFilter.InList -> "list:" + f.id }
private fun filterOf(key: String): ChatFilter = when {
    key == "unread" -> ChatFilter.Unread
    key == "groups" -> ChatFilter.Groups
    key.startsWith("list:") -> ChatFilter.InList(key.removePrefix("list:"))
    else -> ChatFilter.All
}

@Composable
internal fun ChatListContent(
    arranged: Arranged<ChatSummary>, filter: ChatFilter, lists: List<ChatListInfo>, archivedView: Boolean, selected: Set<String>, selfId: String,
    names: Map<String, String>, drafts: Map<String, String>, modifier: Modifier = Modifier, now: Long = System.currentTimeMillis(),
    onFilter: (ChatFilter) -> Unit = {}, onNewList: () -> Unit = {}, onEditList: (ChatListInfo) -> Unit = {},
    onClick: (String) -> Unit = {}, onLongClick: (String) -> Unit = {}, onOpenArchived: () -> Unit = {},
) {
    val shown = if (archivedView) arranged.archived else arranged.chats
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {   // room for the round button
        if (!archivedView) {
            item(key = "\u0000filters") { FilterRow(filter, lists, onFilter, onNewList, onEditList) }
            if (filter == ChatFilter.All && arranged.archived.isNotEmpty()) item(key = "\u0000archived") { ArchivedRow(arranged.archived.size, arranged.archivedUnread, onOpenArchived) }
        }
        if (shown.isEmpty()) item(key = "\u0000none") {
            Text(stringResource(if (filter == ChatFilter.Unread && !archivedView) R.string.no_unread_chats else R.string.no_chats_here),
                Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(shown, key = { it.id }) { chat ->
            ChatRow(chat.chat, selfId, names, drafts[chat.id], prefs = chat.prefs, now = now, selected = chat.id in selected,
                onLongClick = { onLongClick(chat.id) }) { onClick(chat.id) }
            HorizontalDivider(Modifier.padding(start = 76.dp), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** One chat in the list. [draft]: what was written there and not sent — shown in place of the last message, as a reminder. */
@Composable
internal fun ChatRow(chat: ChatSummary, selfId: String, names: Map<String, String>, draft: String? = null, prefs: ChatPrefs = ChatPrefs(),
                     now: Long = System.currentTimeMillis(), selected: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val colors = FamilyChatTheme.chatColors
    val last = chat.lastMessage
    val unread = chat.unreadCount > 0 || prefs.markedUnread
    Row(Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick).semantics { this.selected = selected }
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            if (chat.isGroup) GroupAvatar(groupIdOf(chat.peerUserId).orEmpty(), chat.groupPhoto) else Avatar(chat.peerUserId, chat.displayName, chat.avatarVersion)
            if (selected) Icon(Icons.Filled.CheckCircle, null, Modifier.align(Alignment.BottomEnd).size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface),
                tint = MaterialTheme.colorScheme.tertiary)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.displayName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium)
                if (last != null) Text(formatListTime(last.serverTimestamp ?: last.sentAt), style = MaterialTheme.typography.labelMedium,
                    color = if (unread) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (draft != null) {
                    Text(stringResource(R.string.draft_label), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.tertiary)
                    Spacer(Modifier.width(4.dp))
                } else if (last != null && last.outgoing && last.kind == MsgKind.TEXT && !last.deleted) {
                    StatusTick(last.status, onBubble = false, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                }
                val context = LocalContext.current
                val you = stringResource(R.string.you)
                val unknown = stringResource(R.string.unknown_name)
                val preview = if (draft != null) draft.replace('\n', ' ') else when (last?.kind) {
                    MsgKind.CLEARED -> ""
                    MsgKind.UNDECRYPTABLE -> stringResource(R.string.preview_undecryptable)
                    MsgKind.UNSUPPORTED -> stringResource(R.string.preview_unsupported)
                    MsgKind.CALL -> callPreview(context, last)
                    MsgKind.SECURITY_CODE_CHANGED -> stringResource(R.string.preview_security_changed)
                    MsgKind.GROUP_NOTE -> groupNoteText(context, last, selfId) { id -> if (id == selfId) you else names[id] ?: unknown }.orEmpty()
                    MsgKind.PIN_NOTE -> pinNoteText(context, last) { if (chat.isGroup) chat.lastSenderName ?: unknown else chat.displayName }
                    else -> last?.let { m ->
                        val text = previewText(context, m)
                        // in a group, who said it comes first
                        if (chat.isGroup && !m.outgoing) stringResource(R.string.preview_from, chat.lastSenderName ?: stringResource(R.string.unknown_name), text) else text
                    }.orEmpty()
                }
                Text(preview, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                if (prefs.muted(now)) Icon(Icons.Filled.NotificationsOff, stringResource(R.string.chat_muted), Modifier.padding(start = 6.dp).size(16.dp), tint = quiet)
                if (prefs.pinned) Icon(Icons.Filled.PushPin, stringResource(R.string.pinned), Modifier.padding(start = 6.dp).size(16.dp), tint = quiet)
                if (unread) {
                    // marked by hand and nothing new: a dot without a number
                    val label = if (chat.unreadCount > 0) stringResource(R.string.unread_count, chat.unreadCount) else stringResource(R.string.chat_marked_unread)
                    Box(Modifier.padding(start = 8.dp).defaultMinSize(22.dp, 22.dp).clip(CircleShape).background(colors.unreadBadge)
                        .padding(horizontal = 6.dp).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                        if (chat.unreadCount > 0) Text(if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(), color = colors.onUnreadBadge,
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
