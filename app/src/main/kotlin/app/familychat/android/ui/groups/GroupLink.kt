package app.familychat.android.ui.groups

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.BuildConfig
import app.familychat.android.R
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.copyToClipboard
import app.familychat.android.ui.common.rememberQr
import app.familychat.core.msg.GroupInvite
import app.familychat.core.msg.JoinRequest
import app.familychat.core.msg.invite
import kotlinx.coroutines.launch

/** A group's invitation link, for its admins: to show, pass on, make anew, and to say whether newcomers wait for a yes. */
@Composable
fun GroupLinkScreen(groupId: String, onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val flow = remember(groupId) { c.groups.groupFlow(groupId) }
    val group by flow.collectAsStateWithLifecycle(initialValue = null)
    var busy by remember { mutableStateOf(false) }
    val g = group
    fun change(block: suspend () -> Any?) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = try { block() != null } catch (e: IllegalStateException) { false } catch (e: IllegalArgumentException) { false } finally { busy = false }
            if (!ok) Toast.makeText(context, R.string.group_failed, Toast.LENGTH_LONG).show()
        }
    }
    Scaffold(topBar = { BackTopBar(stringResource(R.string.group_invite_link), onBack) }) { pad ->
        // Only an admin has anything to do here; someone who stopped being one while looking sees an empty page.
        if (g == null || !g.isAdmin(c.selfId.orEmpty())) return@Scaffold
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(24.dp)) {
            GroupLinkContent(link = g.invite()?.link(BuildConfig.SERVER_URL), approve = g.settings.approve, groupName = g.name, busy = busy,
                onCreate = { change { c.newGroupLink(groupId) } }, onReset = { change { c.newGroupLink(groupId) } },
                onApprove = { on -> change { c.setGroupSettings(groupId, g.settings.copy(approve = on)) } })
        }
    }
}

/** What [GroupLinkScreen] shows. [link]: the whole link, or null while the group has none. */
@Composable
fun GroupLinkContent(link: String?, approve: Boolean, groupName: String, busy: Boolean, onCreate: () -> Unit, onReset: () -> Unit, onApprove: (Boolean) -> Unit) {
    val context = LocalContext.current
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.group_link_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (link == null) {
            Text(stringResource(R.string.group_link_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onCreate, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.group_link_create)) }
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(rememberQr(link), stringResource(R.string.group_link_qr),
                        Modifier.size(220.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(8.dp).testTag("group-link-qr"))
                    SelectionContainer { Text(link, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                    val shareText = stringResource(R.string.group_link_share_text, groupName, link)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { copyToClipboard(context, link); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show() }) {
                            Text(stringResource(R.string.copy))
                        }
                        Button(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText)
                            context.startActivity(Intent.createChooser(send, null))
                        }) { Text(stringResource(R.string.share)) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().toggleable(approve, enabled = !busy, role = Role.Switch, onValueChange = onApprove).testTag("link-approve").padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.group_link_approve), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.group_link_approve_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = approve, onCheckedChange = null)
        }
        if (link != null) TextButton(onClick = { confirmReset = true }, enabled = !busy) {
            Text(stringResource(R.string.group_link_reset), color = MaterialTheme.colorScheme.error)
        }
    }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false },
        title = { Text(stringResource(R.string.group_link_reset_title)) },
        text = { Text(stringResource(R.string.group_link_reset_body)) },
        confirmButton = { TextButton(onClick = { confirmReset = false; onReset() }, modifier = Modifier.testTag("link-reset-yes")) { Text(stringResource(R.string.group_link_reset)) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.cancel)) } })
}

/** Someone followed a group's link: nothing is sent before they say so. */
@Composable
fun JoinGroupDialog(invite: GroupInvite, onJoin: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.join_group_title, invite.name)) },
        text = { Text(stringResource(R.string.join_group_body)) },
        confirmButton = { TextButton(onClick = onJoin) { Text(stringResource(R.string.join_group)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** The people who wait for an admin's yes, the one who asked first at the top. Nothing if nobody waits. */
@Composable
fun JoinRequests(requests: List<JoinRequest>, nameOf: (String) -> String, avatar: @Composable (userId: String) -> Unit,
                 onAdmit: (userId: String) -> Unit, onTurnAway: (userId: String) -> Unit) {
    if (requests.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.join_requests_title), Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (r in requests) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            avatar(r.userId)
            Spacer(Modifier.width(12.dp))
            Text(nameOf(r.userId), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { onTurnAway(r.userId) }, modifier = Modifier.testTag("reject-${r.userId}")) {
                Text(stringResource(R.string.join_reject), color = MaterialTheme.colorScheme.error)
            }
            Button(onClick = { onAdmit(r.userId) }, modifier = Modifier.testTag("admit-${r.userId}")) { Text(stringResource(R.string.join_approve)) }
        }
    }
}
