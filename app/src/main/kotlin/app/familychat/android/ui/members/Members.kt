package app.familychat.android.ui.members

import app.familychat.android.ui.chat.BlockDialog
import app.familychat.android.ui.chat.ReportDialog
import app.familychat.android.ui.chat.reportText
import app.familychat.android.ui.groups.GroupAvatar
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.errorText
import app.familychat.android.ui.common.rememberQr
import app.familychat.core.crypto.SecurityCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MembersScreen(onBack: () -> Unit, onPick: (String) -> Unit, onNewGroup: () -> Unit) {
    val c = container()
    val members by c.contacts.contacts().collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(Unit) { c.refreshMembers() }
    Scaffold(topBar = { BackTopBar(stringResource(R.string.members_title), onBack) }) { pad ->
        val list = members
        if (list != null && list.isEmpty()) {
            Text(stringResource(R.string.members_empty), Modifier.fillMaxSize().padding(pad).padding(32.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Row(Modifier.fillMaxWidth().clickable(onClick = onNewGroup).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    GroupAvatar("new", null)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.new_group), style = MaterialTheme.typography.titleMedium)
                }
            }
            items(list.orEmpty(), key = { it.userId }) { m ->
                Row(Modifier.fillMaxWidth().clickable { onPick(m.userId) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(m.userId, m.displayName, m.avatarVersion)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (m.about.isNotBlank()) Text(m.about, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (m.isAdmin) Text(stringResource(R.string.admin_badge), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                }
            }
        }
    }
}

/** What one can do with a person from their page. Someone who was removed can be neither written to nor passed on. */
/** The groups this phone's owner and the person are both in ([groups]: chat id and name); a tap opens one. Nothing where there are none. */
@Composable
fun GroupsInCommon(groups: List<Pair<String, String>>, onOpen: (String) -> Unit) {
    if (groups.isEmpty()) return
    Text(stringResource(R.string.groups_in_common), style = MaterialTheme.typography.titleMedium)
    for ((chatId, name) in groups) TextButton(onClick = { onOpen(chatId) }) { Text(name) }
}

@Composable
fun ContactButtons(removed: Boolean, onMessage: () -> Unit, onMedia: () -> Unit, onShare: () -> Unit) {
    if (!removed) Button(onClick = onMessage) { Text(stringResource(R.string.write_message)) }
    OutlinedButton(onClick = onMedia) { Text(stringResource(R.string.view_media)) }
    if (!removed) OutlinedButton(onClick = onShare) { Text(stringResource(R.string.contact_share)) }
}

@Composable
fun ContactScreen(peerUserId: String, isAdmin: Boolean, onBack: () -> Unit, onMessage: () -> Unit, onMedia: () -> Unit, onGroup: (String) -> Unit = {}) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val contact by c.contacts.contact(peerUserId).collectAsStateWithLifecycle(initialValue = null)
    val name = contact?.displayName ?: stringResource(R.string.unknown_name)
    val code by produceState<SecurityCode?>(null, peerUserId) { value = c.securityCode(peerUserId) }
    val allGroups by remember { c.groups.groupsFlow() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var confirmRemove by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val blockedIds by c.blockedIds.collectAsStateWithLifecycle()
    val isBlocked = peerUserId in blockedIds
    var confirmBlock by remember { mutableStateOf(false) }
    var reportTo by remember { mutableStateOf<List<String>?>(null) }
    var sharing by remember { mutableStateOf(false) }
    if (sharing) app.familychat.android.ui.chat.ForwardDialog(onDismiss = { sharing = false }, title = stringResource(R.string.contact_share_to), without = setOf(peerUserId)) { targets ->
        sharing = false
        scope.launch { c.shareContact(peerUserId, name, targets) }
    }
    val admins by produceState(emptyList<String>(), peerUserId) { value = c.reportTargets(peerUserId).map { it.displayName } }
    Scaffold(topBar = { BackTopBar(name, onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(peerUserId, name, contact?.avatarVersion ?: 0, size = 112.dp)
            Text(name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            contact?.about?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center) }
            if (contact?.removed == true) Text(stringResource(R.string.contact_removed_notice, name), color = MaterialTheme.colorScheme.onSurfaceVariant)
            ContactButtons(removed = contact?.removed == true, onMessage = onMessage, onMedia = onMedia, onShare = { sharing = true })
            GroupsInCommon(app.familychat.core.msg.groupsInCommon(allGroups, c.selfId.orEmpty(), peerUserId).map { it.chatId to it.name }, onGroup)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.security_code), style = MaterialTheme.typography.titleMedium)
            val sc = code
            if (sc == null) {
                Text(stringResource(R.string.security_code_none, name), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(stringResource(R.string.security_code_body, name), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                Image(rememberQr(String(sc.qrBytes, Charsets.ISO_8859_1), latin1 = true), stringResource(R.string.security_qr_description),
                    Modifier.size(200.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(8.dp))
                Text(sc.digits.chunked(5).chunked(4).joinToString("\n") { it.joinToString("  ") }, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(8.dp))
            if (isBlocked) OutlinedButton(onClick = { scope.launch { c.unblock(peerUserId) } }) { Text(stringResource(R.string.unblock_contact)) }
            else OutlinedButton(onClick = { confirmBlock = true }) { Text(stringResource(R.string.block_contact), color = MaterialTheme.colorScheme.error) }
            if (admins.isNotEmpty()) OutlinedButton(onClick = { reportTo = admins }) { Text(stringResource(R.string.report_contact), color = MaterialTheme.colorScheme.error) }
            if (isAdmin && contact?.removed == false) {
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = { confirmRemove = true }) { Text(stringResource(R.string.remove_member), color = MaterialTheme.colorScheme.error) }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirmBlock) BlockDialog(name, onDismiss = { confirmBlock = false }) { confirmBlock = false; scope.launch { c.block(peerUserId) } }
    reportTo?.let { to ->
        ReportDialog(name, to.joinToString(), onDismiss = { reportTo = null }) { alsoBlock ->
            reportTo = null
            val resources = context.resources
            scope.launch {
                val sent = c.report(peerUserId, reportText(resources, name, c.messagesToReport(peerUserId)), alsoBlock)
                android.widget.Toast.makeText(context, if (sent) R.string.report_sent else R.string.report_failed, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    if (confirmRemove) {
        AlertDialog(onDismissRequest = { confirmRemove = false },
            text = { Text(stringResource(R.string.remove_member_confirm, name)) },
            confirmButton = {
                TextButton({
                    confirmRemove = false
                    scope.launch {
                        try { withContext(Dispatchers.IO) { c.api.removeMember(peerUserId) }; c.refreshMembers() }
                        catch (e: Exception) { error = errorText(context, e) }
                    }
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = { TextButton({ confirmRemove = false }) { Text(stringResource(R.string.cancel)) } })
    }
}
