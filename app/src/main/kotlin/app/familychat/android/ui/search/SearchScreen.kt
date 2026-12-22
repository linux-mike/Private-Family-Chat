@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.chat.formatListTime
import app.familychat.android.ui.chat.richText
import app.familychat.android.ui.groups.GroupAvatar
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.brandBarColors
import app.familychat.android.ui.common.container
import app.familychat.android.ui.theme.brandBar
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.groupIdOf
import app.familychat.core.msg.shownAt
import app.familychat.core.text.snippet
import app.familychat.core.text.styled
import kotlinx.coroutines.delay

/**
 * Looks for words in the messages on this phone — of all chats, or of [chatId] alone. Nothing leaves the phone for
 * this: the server never sees what is written. A tap on a hit opens its chat at that message.
 */
@Composable
fun SearchScreen(chatId: String?, onBack: () -> Unit, onOpen: (chatId: String, messageId: String) -> Unit) {
    val c = container()
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val groups by c.groups.groupsFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val unknown = stringResource(R.string.unknown_name)
    val you = stringResource(R.string.you)
    var query by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<ChatMessage>?>(null) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { field.requestFocus() }
    LaunchedEffect(query) {
        if (query.isBlank()) { hits = null; return@LaunchedEffect }
        delay(250)   // not for every letter
        hits = c.messages.search(query, chatId = chatId)
    }
    Scaffold(topBar = {
        TopAppBar(
            title = {
                TextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().focusRequester(field), singleLine = true,
                    placeholder = { Text(stringResource(if (chatId == null) R.string.search_hint else R.string.search_hint_chat)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, stringResource(R.string.search_clear)) } },
                    colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        focusedTextColor = LocalBarContent(), unfocusedTextColor = LocalBarContent(), cursorColor = LocalBarContent(),
                        focusedPlaceholderColor = LocalBarContent().copy(alpha = 0.7f), unfocusedPlaceholderColor = LocalBarContent().copy(alpha = 0.7f),
                        focusedTrailingIconColor = LocalBarContent(), unfocusedTrailingIconColor = LocalBarContent()))
            },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            colors = brandBarColors(),
        )
    }) { pad ->
        val list = hits
        if (list.isNullOrEmpty()) {
            Column(Modifier.fillMaxSize().padding(pad).imePadding().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Search, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Text(if (list == null) stringResource(R.string.search_intro) else stringResource(R.string.search_none, query.trim()),
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else LazyColumn(Modifier.fillMaxSize().padding(pad).imePadding()) {
            items(list, key = { (if (it.outgoing) "o" else "i") + it.peerUserId + it.id }) { m ->
                val groupId = groupIdOf(m.peerUserId)
                val group = groupId?.let { id -> groups.firstOrNull { it.id == id } }
                val chatName = group?.name ?: people[m.peerUserId]?.displayName ?: unknown
                val writer = if (m.outgoing) you else people[m.senderUserId ?: m.peerUserId]?.displayName ?: unknown
                val mark = SpanStyle(color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
                val link = MaterialTheme.colorScheme.onSurfaceVariant
                val words = remember(m.body, query) { richText(snippet(styled(m.body).text, query), link, highlight = query, highlightStyle = mark, plain = true) }
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(m.peerUserId, m.id) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
                    if (groupId != null) GroupAvatar(groupId, group?.photo, size = 44.dp) else Avatar(m.peerUserId, chatName, people[m.peerUserId]?.avatarVersion ?: 0, size = 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (groupId != null || m.outgoing) "$writer · $chatName" else writer, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            Text(formatListTime(m.shownAt()), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(words, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(Modifier.padding(start = 72.dp)) { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
            }
        }
    }
}

/** What is written on the top bar: the same in both looks (see `brandBar`). */
@Composable
private fun LocalBarContent(): Color = MaterialTheme.colorScheme.brandBar().second
