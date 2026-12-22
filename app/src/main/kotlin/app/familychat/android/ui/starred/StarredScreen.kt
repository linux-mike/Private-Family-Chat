@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.starred

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.chat.formatListTime
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.previewText
import app.familychat.android.ui.groups.GroupAvatar
import app.familychat.core.msg.shownAt
import app.familychat.protocol.groupIdOf

/** Every message this person starred, newest first. A tap opens its chat at that message. */
@Composable
fun StarredScreen(onBack: () -> Unit, onOpen: (chatId: String, messageId: String) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val starred by c.messages.starred().collectAsStateWithLifecycle(initialValue = null)
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val groups by c.groups.groupsFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val unknown = stringResource(R.string.unknown_name)
    val you = stringResource(R.string.you)
    Scaffold(topBar = { BackTopBar(stringResource(R.string.menu_starred), onBack) }) { pad ->
        val list = starred
        if (list == null) return@Scaffold
        if (list.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(pad).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Star, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.starred_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.starred_empty_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(list, key = { (if (it.outgoing) "o" else "i") + it.peerUserId + it.id }) { m ->
                val groupId = groupIdOf(m.peerUserId)
                val group = groupId?.let { id -> groups.firstOrNull { it.id == id } }
                val chatName = group?.name ?: people[m.peerUserId]?.displayName ?: unknown
                val writer = if (m.outgoing) you else people[m.senderUserId ?: m.peerUserId]?.displayName ?: unknown
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(m.peerUserId, m.id) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
                    if (groupId != null) GroupAvatar(groupId, group?.photo, size = 44.dp) else Avatar(m.peerUserId, chatName, people[m.peerUserId]?.avatarVersion ?: 0, size = 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // who wrote it, and in which chat when that is not the same
                            Text(if (groupId != null || m.outgoing) "$writer · $chatName" else writer, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            Text(formatListTime(m.shownAt()), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(previewText(context, m), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(Modifier.padding(start = 72.dp)) { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
            }
        }
    }
}
