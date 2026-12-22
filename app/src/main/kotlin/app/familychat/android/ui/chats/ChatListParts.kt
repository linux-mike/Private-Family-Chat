@file:OptIn(ExperimentalFoundationApi::class)

package app.familychat.android.ui.chats

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.android.data.ChatListInfo
import app.familychat.android.data.ChatPrefsStore
import app.familychat.android.data.ChatSummary
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.chats.ChatFilter
import app.familychat.core.chats.FAVOURITES
import app.familychat.core.chats.ListedChat
import app.familychat.core.chats.Mute
import app.familychat.core.chats.muted
import app.familychat.core.chats.pinned

/** What the list is narrowed to: All, Unread, Favourites, Groups, the owner's own lists, and a way to make one. Holding an own list edits it. */
@Composable
internal fun FilterRow(filter: ChatFilter, lists: List<ChatListInfo>, onFilter: (ChatFilter) -> Unit, onNewList: () -> Unit, onEditList: (ChatListInfo) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        FilterChip(stringResource(R.string.filter_all), filter == ChatFilter.All) { onFilter(ChatFilter.All) }
        FilterChip(stringResource(R.string.filter_unread), filter == ChatFilter.Unread) { onFilter(ChatFilter.Unread) }
        FilterChip(stringResource(R.string.filter_favourites), filter == ChatFilter.InList(FAVOURITES)) { onFilter(ChatFilter.InList(FAVOURITES)) }
        FilterChip(stringResource(R.string.filter_groups), filter == ChatFilter.Groups) { onFilter(ChatFilter.Groups) }
        for (list in lists) FilterChip(list.name, filter == ChatFilter.InList(list.id), onHold = { onEditList(list) }, holdLabel = stringResource(R.string.list_edit_title)) { onFilter(ChatFilter.InList(list.id)) }
        val newList = stringResource(R.string.list_new_title)
        Box(Modifier.defaultMinSize(48.dp, 36.dp).clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button, onClick = onNewList).semantics { contentDescription = newList },
            contentAlignment = Alignment.Center) { Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun FilterChip(label: String, on: Boolean, onHold: (() -> Unit)? = null, holdLabel: String? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = if (on) scheme.secondaryContainer else scheme.surfaceVariant, contentColor = if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.clip(RoundedCornerShape(18.dp))
            .then(if (onHold != null) Modifier.combinedClickable(role = Role.Tab, onLongClickLabel = holdLabel, onLongClick = onHold, onClick = onClick)
                  else Modifier.selectable(on, role = Role.Tab, onClick = onClick))
            .semantics { this.contentDescription = label; if (onHold != null) onLongClick(holdLabel) { onHold(); true } }) {
        Box(Modifier.defaultMinSize(minHeight = 36.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
        }
    }
}

/** The way to the archived chats: how many there are, and how many of them have something unread. */
@Composable
internal fun ArchivedRow(count: Int, unread: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Archive, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.archived), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        val label = stringResource(R.string.archived_unread, unread)
        Text(if (unread > 0) unread.toString() else count.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = if (unread > 0) FontWeight.Bold else FontWeight.Normal,
            color = if (unread > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = if (unread > 0) Modifier.semantics { contentDescription = label } else Modifier)
    }
}

/** What can be done with the chats that are picked — decided here once, so that the bar and its tests agree. */
internal data class SelectionState(val count: Int, val allPinned: Boolean, val allMuted: Boolean, val allArchived: Boolean, val anyUnread: Boolean, val allFavourite: Boolean)

internal fun selectionState(picked: List<ListedChat<ChatSummary>>, now: Long) = SelectionState(
    count = picked.size,
    allPinned = picked.isNotEmpty() && picked.all { it.prefs.pinned },
    allMuted = picked.isNotEmpty() && picked.all { it.prefs.muted(now) },
    allArchived = picked.isNotEmpty() && picked.all { it.prefs.archived },
    anyUnread = picked.any { it.showsUnread },
    allFavourite = picked.isNotEmpty() && picked.all { FAVOURITES in it.lists },
)

internal class SelectionActions(
    val pin: (Boolean) -> Unit = {}, val delete: () -> Unit = {}, val mute: (Boolean) -> Unit = {}, val archive: (Boolean) -> Unit = {},
    val markUnread: (Boolean) -> Unit = {}, val favourite: (Boolean) -> Unit = {}, val addToList: () -> Unit = {}, val selectAll: () -> Unit = {},
)

/** The buttons of the top bar while chats are picked. Each says what it will do: "Unpin" if all picked ones are pinned, and so on. */
@Composable
internal fun SelectionButtons(state: SelectionState, actions: SelectionActions) {
    var menu by remember { mutableStateOf(false) }
    if (!state.allArchived) IconButton({ actions.pin(!state.allPinned) }) {
        Icon(if (state.allPinned) Icons.Outlined.PushPin else Icons.Filled.PushPin, stringResource(if (state.allPinned) R.string.action_unpin_chat else R.string.action_pin_chat))
    }
    IconButton(actions.delete) { Icon(Icons.Filled.Delete, stringResource(R.string.delete_chat)) }
    IconButton({ actions.mute(!state.allMuted) }) {
        Icon(if (state.allMuted) Icons.Filled.NotificationsActive else Icons.Filled.NotificationsOff, stringResource(if (state.allMuted) R.string.action_unmute else R.string.action_mute))
    }
    IconButton({ actions.archive(!state.allArchived) }) {
        Icon(if (state.allArchived) Icons.Filled.Unarchive else Icons.Filled.Archive, stringResource(if (state.allArchived) R.string.action_unarchive else R.string.action_archive))
    }
    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.menu)) }
    DropdownMenu(menu, { menu = false }) {
        DropdownMenuItem({ Text(stringResource(if (state.anyUnread) R.string.mark_read else R.string.mark_unread)) }, { menu = false; actions.markUnread(!state.anyUnread) })
        DropdownMenuItem({ Text(stringResource(if (state.allFavourite) R.string.remove_favourite else R.string.add_favourite)) }, { menu = false; actions.favourite(!state.allFavourite) })
        DropdownMenuItem({ Text(stringResource(R.string.add_to_list)) }, { menu = false; actions.addToList() })
        DropdownMenuItem({ Text(stringResource(R.string.select_all)) }, { menu = false; actions.selectAll() })
    }
}

/** For how long the chat stays quiet. */
@Composable
internal fun MuteDialog(onDismiss: () -> Unit, onPick: (Mute) -> Unit) {
    var choice by rememberSaveable { mutableStateOf(Mute.EIGHT_HOURS) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mute_title)) },
        text = {
            Column {
                Text(stringResource(R.string.mute_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(8.dp))
                for ((m, label) in listOf(Mute.EIGHT_HOURS to R.string.mute_8h, Mute.ONE_WEEK to R.string.mute_week, Mute.ALWAYS to R.string.mute_always)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(choice == m, role = Role.RadioButton) { choice = m }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(choice == m, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton({ onPick(choice) }) { Text(stringResource(R.string.action_mute)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** Which of the owner's lists the picked chats go into; or a new one. */
@Composable
internal fun ListPickerDialog(lists: List<ChatListInfo>, onDismiss: () -> Unit, onPick: (ChatListInfo) -> Unit, onNew: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_to_list)) },
        text = {
            Column {
                for (list in lists) Text(list.name, Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onPick(list) }.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onNew), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.tertiary)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.list_new_title), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.tertiary)
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** A list being made ([id] null) or changed. */
internal data class ListDraft(val id: String?, val name: String, val chatIds: Set<String>)

/** A list's name and the chats in it. */
@Composable
internal fun ListEditorDialog(draft: ListDraft, chats: List<ChatSummary>, onDismiss: () -> Unit, onSave: (String, Set<String>) -> Unit, onDelete: (() -> Unit)? = null) {
    var name by rememberSaveable(draft.id) { mutableStateOf(draft.name) }
    var picked by remember(draft.id) { mutableStateOf(draft.chatIds) }
    val nameOk = name.trim().isNotEmpty()
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(if (draft.id == null) R.string.list_new_title else R.string.list_edit_title)) },
        text = {
            Column {
                OutlinedTextField(name, { if (it.length <= ChatPrefsStore.MAX_LIST_NAME) name = it.replace("\n", " ") }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.list_name)) })
                Spacer(Modifier.size(12.dp))
                Text(stringResource(R.string.list_chats), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(chats, key = { it.peerUserId }) { chat ->
                        val on = chat.peerUserId in picked
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Checkbox) { picked = if (it) picked + chat.peerUserId else picked - chat.peerUserId },
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(on, onCheckedChange = null)
                            Spacer(Modifier.width(12.dp))
                            Text(chat.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ onSave(name, picked) }, enabled = nameOk) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            Row {
                if (onDelete != null) TextButton(onDelete) { Text(stringResource(R.string.list_delete), color = MaterialTheme.colorScheme.error) }
                TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        })
}
