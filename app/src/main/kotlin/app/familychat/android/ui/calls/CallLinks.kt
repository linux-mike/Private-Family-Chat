package app.familychat.android.ui.calls

import android.content.Intent
import android.widget.Toast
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.BuildConfig
import app.familychat.android.R
import app.familychat.android.call.CallActivity
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.copyToClipboard
import app.familychat.protocol.CallLink

/**
 * Someone followed a call link: nothing happens before they say so. [inIt]: the names of those who are in the call
 * right now — empty if nobody is, null while that is not known.
 */
@Composable
fun JoinCallLinkDialog(link: CallLink, inIt: List<String>?, onJoin: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        icon = { Icon(if (link.video) Icons.Filled.Videocam else Icons.Filled.Call, null) },
        title = { Text(stringResource(if (link.video) R.string.call_link_ask_video else R.string.call_link_ask_voice)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.call_link_ask_body))
                if (inIt != null) Text(if (inIt.isEmpty()) stringResource(R.string.call_link_empty) else stringResource(R.string.call_link_in_it, inIt.joinToString(", ")),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onJoin) { Text(stringResource(R.string.call_group_join)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/**
 * Asks before going into the call of [link], and says who is there as far as the server can be asked.
 * [onDone]: the question is answered, one way or the other.
 */
@Composable
fun JoinCallLink(link: CallLink, onDone: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val unknown = stringResource(R.string.unknown_name)
    val selfId = c.selfId
    val there by produceState<List<String>?>(null, link.roomId) { value = c.roomPeople(link) }
    JoinCallLinkDialog(link, there?.filter { it != selfId }?.map { people[it]?.displayName ?: unknown }, onJoin = { onDone(); CallActivity.joinRoom(context, link) }, onDismiss = onDone)
}

/** A call link to pass on: with or without picture, the link itself, and what can be done with it. */
@Composable
fun CallLinkContent(video: Boolean, link: String, onVideo: (Boolean) -> Unit, onCopy: () -> Unit, onShare: () -> Unit, onJoin: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Link, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(36.dp))
        }
        Text(stringResource(R.string.call_link_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Kind(Icons.Filled.Videocam, stringResource(R.string.call_link_kind_video), video, "call-link-video", Modifier.weight(1f)) { onVideo(true) }
            Kind(Icons.Filled.Call, stringResource(R.string.call_link_kind_voice), !video, "call-link-voice", Modifier.weight(1f)) { onVideo(false) }
        }
        Card(Modifier.fillMaxWidth()) {
            SelectionContainer(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(link, Modifier.testTag("call-link-text"), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        }
        Button(onClick = onShare, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.call_link_share)) }
        OutlinedButton(onClick = onCopy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.call_link_copy)) }
        TextButton(onClick = onJoin) { Text(stringResource(R.string.call_link_join)) }
    }
}

@Composable
private fun Kind(icon: ImageVector, label: String, chosen: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(modifier.clip(shape).background(if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
        .selectable(selected = chosen, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val tint = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.size(8.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelLarge)
    }
}

/** Makes a call link and offers to pass it on. The link is new each time this screen is opened. */
@Composable
fun NewCallLinkScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val roomId = rememberSaveable { CallLink.new(true).roomId }
    var video by rememberSaveable { mutableStateOf(true) }
    val link = CallLink(roomId, video)
    val text = link.link(BuildConfig.SERVER_URL)
    val shareText = stringResource(R.string.call_link_share_text, text)
    Scaffold(topBar = { BackTopBar(stringResource(R.string.call_link_new), onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
            CallLinkContent(video, text, onVideo = { video = it },
                onCopy = { copyToClipboard(context, text); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show() },
                onShare = { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText), null)) },
                onJoin = { CallActivity.joinRoom(context, link) })
            Spacer(Modifier.height(24.dp))
        }
    }
}
