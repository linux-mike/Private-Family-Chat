@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.groups

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.data.ContactEntity
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.squareJpeg
import app.familychat.core.msg.Group
import app.familychat.core.msg.GroupMember
import app.familychat.protocol.MAX_GROUP_DESCRIPTION
import app.familychat.protocol.MAX_GROUP_MEMBERS
import app.familychat.protocol.MAX_GROUP_NAME
import app.familychat.protocol.b64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The group's page: picture, name, description, who is in it, and what this person may do about that. */
@Composable
fun GroupInfoScreen(groupId: String, onBack: () -> Unit, onMedia: () -> Unit, onAddMembers: () -> Unit, onLink: () -> Unit, onMessage: (userId: String) -> Unit,
                    onViewMember: (userId: String) -> Unit, onDeleted: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val flow = remember(groupId) { c.groups.groupFlow(groupId) }
    val group by flow.collectAsStateWithLifecycle(initialValue = null)
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val waitingFlow = remember(groupId) { c.groups.requestsFlow(groupId) }
    val waiting by waitingFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val selfId = c.selfId.orEmpty()
    val g = group
    val member = g?.has(selfId) == true
    val admin = g?.isAdmin(selfId) == true
    val mayEdit = g?.mayEdit(selfId) == true
    var permissions by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var pictureMenu by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<String?>(null) }

    /** A change of the group. It is stored and queued on this phone, so it works without a connection too. */
    fun change(block: suspend () -> Any?) {
        scope.launch {
            val ok = try { block() != null } catch (e: IllegalStateException) { false } catch (e: IllegalArgumentException) { false }
            if (!ok) Toast.makeText(context, R.string.group_failed, Toast.LENGTH_LONG).show()
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val photo = try { withContext(Dispatchers.IO) { squareJpeg(context, uri, GROUP_PHOTO_SIDE, GROUP_PHOTO_QUALITY).b64() } }
            catch (e: Exception) { Toast.makeText(context, R.string.photo_failed, Toast.LENGTH_LONG).show(); null }
            if (photo != null) change { c.setGroupPhoto(groupId, photo) }
        }
    }
    val you = stringResource(R.string.you)
    val unknown = stringResource(R.string.unknown_name)
    fun nameOf(id: String) = if (id == selfId) you else people[id]?.displayName ?: unknown

    Scaffold(topBar = {
        BackTopBar(stringResource(R.string.group_info), onBack) {
            if (mayEdit) IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, stringResource(R.string.group_edit)) }
        }
    }) { pad ->
        if (g == null) return@Scaffold
        // This person first, then the others by name.
        val members = remember(g.members, people) {
            g.members.sortedWith(compareBy<GroupMember> { it.userId != selfId }.thenBy(String.CASE_INSENSITIVE_ORDER) { people[it.userId]?.displayName.orEmpty() })
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box {
                        GroupAvatar(g.id, g.photo, size = 112.dp, modifier = if (mayEdit) Modifier.clip(CircleShape).clickable(
                            onClickLabel = stringResource(R.string.group_change_picture)) { pictureMenu = true } else Modifier)
                        DropdownMenu(pictureMenu, { pictureMenu = false }) {
                            DropdownMenuItem({ Text(stringResource(R.string.group_change_picture)) },
                                { pictureMenu = false; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                            if (g.photo != null) DropdownMenuItem({ Text(stringResource(R.string.group_remove_picture)) },
                                { pictureMenu = false; change { c.setGroupPhoto(groupId, null) } })
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(g.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Text(if (g.members.size == 1) stringResource(R.string.group_summary_one) else stringResource(R.string.group_summary, g.members.size),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                if (g.description.isNotBlank()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(stringResource(R.string.group_description), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                        Text(g.description, style = MaterialTheme.typography.bodyLarge)
                    }
                } else if (mayEdit) {
                    Text(stringResource(R.string.group_add_description), Modifier.fillMaxWidth().clickable { editing = true }.padding(16.dp),
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.tertiary)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ActionRow(Icons.Filled.PhotoLibrary, stringResource(R.string.view_media), onClick = onMedia)
                if (admin) ActionRow(Icons.Filled.Settings, stringResource(R.string.group_permissions)) { permissions = true }
                if (admin) ActionRow(Icons.Filled.Link, stringResource(R.string.group_invite_link), onClick = onLink)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                // Who came with the link and waits for a yes: an admin's to decide.
                if (admin) JoinRequests(waiting.filterNot { g.has(it.userId) }, nameOf = ::nameOf,
                    avatar = { id -> Avatar(id, nameOf(id), people[id]?.avatarVersion ?: 0, size = 40.dp) },
                    onAdmit = { id -> change { c.admitToGroup(groupId, id) } }, onTurnAway = { id -> change { c.turnAwayFromGroup(groupId, id) } })
                Text(stringResource(R.string.group_members_count, g.members.size), Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (g.mayAdd(selfId) && g.members.size < MAX_GROUP_MEMBERS) ActionRow(Icons.Filled.PersonAdd, stringResource(R.string.group_add_members), onClick = onAddMembers)
            }
            items(members, key = { it.userId }) { m ->
                MemberRow(m, people[m.userId], nameOf(m.userId), isSelf = m.userId == selfId, canManage = admin,
                    onMessage = { onMessage(m.userId) }, onView = { onViewMember(m.userId) },
                    onAdmin = { change { c.setGroupAdmin(groupId, m.userId, !m.admin) } }, onRemove = { removing = m.userId })
            }
            item {
                HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                if (member) ActionRow(Icons.AutoMirrored.Filled.ExitToApp, stringResource(R.string.group_exit), MaterialTheme.colorScheme.error) { confirmExit = true }
                else ActionRow(Icons.Filled.Delete, stringResource(R.string.group_delete), MaterialTheme.colorScheme.error) { confirmDelete = true }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (editing && g != null) {
        var name by rememberSaveable { mutableStateOf(g.name) }
        var description by rememberSaveable { mutableStateOf(g.description) }
        AlertDialog(onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.group_edit)) },
            text = {
                Column {
                    OutlinedTextField(name, { name = it.take(MAX_GROUP_NAME) }, singleLine = true, label = { Text(stringResource(R.string.new_group_name_hint)) })
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(description, { description = it.take(MAX_GROUP_DESCRIPTION) }, maxLines = 6, label = { Text(stringResource(R.string.group_description)) })
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    editing = false
                    val newName = name.trim(); val newDescription = description.trim()
                    if (newName != g.name) change { c.renameGroup(groupId, newName) }
                    if (newDescription != g.description) change { c.describeGroup(groupId, newDescription) }
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton({ editing = false }) { Text(stringResource(R.string.cancel)) } })
    }
    removing?.let { id ->
        AlertDialog(onDismissRequest = { removing = null },
            text = { Text(stringResource(R.string.group_remove_member_confirm, nameOf(id), g?.name.orEmpty())) },
            confirmButton = { TextButton({ removing = null; change { c.removeGroupMember(groupId, id) } }) { Text(stringResource(R.string.remove)) } },
            dismissButton = { TextButton({ removing = null }) { Text(stringResource(R.string.cancel)) } })
    }
    if (permissions && g != null && admin) GroupPermissionsDialog(g.settings, onChange = { rules -> change { c.setGroupSettings(groupId, rules) } }, onDismiss = { permissions = false })
    if (confirmExit) {
        AlertDialog(onDismissRequest = { confirmExit = false },
            text = { Text(stringResource(R.string.group_exit_confirm, g?.name.orEmpty())) },
            confirmButton = { TextButton({ confirmExit = false; change { c.leaveGroup(groupId) } }) { Text(stringResource(R.string.group_exit_action)) } },
            dismissButton = { TextButton({ confirmExit = false }) { Text(stringResource(R.string.cancel)) } })
    }
    if (confirmDelete && g != null) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            text = { Text(stringResource(R.string.group_delete_confirm, g.name)) },
            confirmButton = { TextButton({ confirmDelete = false; scope.launch { c.deleteChat(g.chatId) }; onDeleted() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
private fun ActionRow(icon: ImageVector, text: String, color: Color = MaterialTheme.colorScheme.tertiary, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.padding(horizontal = 12.dp).size(24.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, color = color)
    }
}

@Composable
private fun MemberRow(m: GroupMember, contact: ContactEntity?, name: String, isSelf: Boolean, canManage: Boolean,
                      onMessage: () -> Unit, onView: () -> Unit, onAdmin: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clickable(enabled = !isSelf) { menu = true }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(m.userId, contact?.displayName ?: name, contact?.avatarVersion ?: 0)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                contact?.about?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (m.admin) Text(stringResource(R.string.group_admin_badge), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
        }
        DropdownMenu(menu, { menu = false }) {
            if (contact?.removed != true) DropdownMenuItem({ Text(stringResource(R.string.group_message_member, name)) }, { menu = false; onMessage() })
            DropdownMenuItem({ Text(stringResource(R.string.group_view_member, name)) }, { menu = false; onView() })
            if (canManage) {
                DropdownMenuItem({ Text(stringResource(if (m.admin) R.string.group_dismiss_admin else R.string.group_make_admin)) }, { menu = false; onAdmin() })
                DropdownMenuItem({ Text(stringResource(R.string.group_remove_member, name)) }, { menu = false; onRemove() })
            }
        }
    }
}

/** Picks people who are not in the group yet and adds them. */
@Composable
fun AddMembersScreen(groupId: String, onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val flow = remember(groupId) { c.groups.groupFlow(groupId) }
    val group by flow.collectAsStateWithLifecycle(initialValue = null)
    val contacts by c.contacts.contacts().collectAsStateWithLifecycle(initialValue = null)
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    var history by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { c.refreshMembers() }
    val g: Group? = group
    val candidates = contacts?.filter { g != null && !g.has(it.userId) }
    val room = MAX_GROUP_MEMBERS - (g?.members?.size ?: 0)
    Scaffold(topBar = {
        BackTopBar(stringResource(R.string.group_add_members), onBack) {
            if (picked.isNotEmpty()) IconButton(onClick = {
                scope.launch {
                    val ok = try { c.addGroupMembers(groupId, picked, history) != null } catch (e: IllegalStateException) { false } catch (e: IllegalArgumentException) { false }
                    if (ok) onBack() else Toast.makeText(context, R.string.group_failed, Toast.LENGTH_LONG).show()
                }
            }) { Icon(Icons.Filled.Check, stringResource(R.string.group_add)) }
        }
    }) { pad ->
        if (candidates != null && candidates.isEmpty()) {
            Text(stringResource(R.string.group_no_one_to_add), Modifier.fillMaxSize().padding(pad).padding(32.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            // As in WhatsApp: whoever adds someone may give them what was said lately.
            item {
                Row(Modifier.fillMaxWidth().toggleable(history, role = Role.Checkbox, onValueChange = { history = it }).testTag("share-history")
                    .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = history, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.group_share_history), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.group_share_history_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            items(candidates.orEmpty(), key = { it.userId }) { m ->
                PickRow(m, m.userId in picked) {
                    picked = if (m.userId in picked) picked - m.userId else if (picked.size < room) picked + m.userId else picked
                }
            }
        }
    }
}
