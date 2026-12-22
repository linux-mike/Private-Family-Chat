@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import app.familychat.android.R
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.brandBarColors
import app.familychat.android.ui.common.container
import app.familychat.android.ui.groups.GroupAvatar
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.groupIdOf

/** The reactions offered at once, as in WhatsApp. */
val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

/** More to choose from behind the plus. */
private val MORE_REACTIONS = listOf(
    "👍", "👎", "❤️", "🧡", "💙", "💔", "😂", "🤣", "😊", "😍", "😘", "🥰", "😎", "🤩", "😉", "🙂", "🤔", "😮", "😱", "😢", "😭", "😡", "🤯", "😴",
    "🙏", "👏", "🙌", "💪", "👌", "🤝", "✌️", "🤞", "👀", "🔥", "🎉", "🎂", "🌹", "⭐", "✅", "❌", "💯", "☀️", "🌙", "☕", "🍕", "🍻", "⚽", "🐶",
)

/** The row of reactions that appears at the message that was pressed. [mine] is what this person chose before, if anything. */
@Composable
fun ReactionBar(mine: String?, onPick: (String) -> Unit, onMore: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val grow by animateFloatAsState(if (shown) 1f else 0.7f, spring(dampingRatio = 0.6f, stiffness = 500f), label = "reactions")
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp,
        modifier = Modifier.graphicsLayer { scaleX = grow; scaleY = grow; alpha = ((grow - 0.7f) / 0.3f).coerceIn(0f, 1f) }) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            QUICK_REACTIONS.forEach { emoji ->
                val label = stringResource(R.string.react_with, emoji)
                Box(Modifier.size(44.dp).clip(CircleShape).background(if (emoji == mine) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(role = Role.Button) { onPick(emoji) }.semantics { contentDescription = label; selected = emoji == mine }, contentAlignment = Alignment.Center) {
                    Text(emoji, fontSize = 24.sp)
                }
            }
            IconButton(onClick = onMore, modifier = Modifier.size(44.dp)) { Icon(Icons.Filled.Add, stringResource(R.string.reaction_more), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** A sheet with more reactions to choose from. */
@Composable
fun EmojiSheet(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyVerticalGrid(GridCells.Adaptive(52.dp), Modifier.fillMaxWidth().padding(horizontal = 12.dp).navigationBarsPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp)) {
            items(MORE_REACTIONS) { emoji ->
                val label = stringResource(R.string.react_with, emoji)
                Box(Modifier.size(52.dp).clip(CircleShape).clickable(role = Role.Button) { onPick(emoji) }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    Text(emoji, fontSize = 28.sp)
                }
            }
        }
    }
}

/** Who reacted to a message, and with what. One's own reaction can be taken back here. */
@Composable
fun ReactionsSheet(reactions: Map<String, String>, selfId: String, nameOf: (String) -> String, avatarVersionOf: (String) -> Int, onRemoveMine: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(stringResource(R.string.reactions_title), Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium)
        // one's own first, then by name
        val rows = remember(reactions) { reactions.entries.sortedWith(compareBy({ it.key != selfId }, { nameOf(it.key).lowercase() })) }
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp)) {
            items(rows, key = { it.key }) { (userId, emoji) ->
                val me = userId == selfId
                Row(Modifier.fillMaxWidth().then(if (me) Modifier.clickable(role = Role.Button, onClick = onRemoveMine) else Modifier).padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Avatar(userId, nameOf(userId), avatarVersionOf(userId), size = 40.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(nameOf(userId), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (me) Text(stringResource(R.string.reaction_remove_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(emoji, fontSize = 24.sp)
                }
            }
        }
    }
}

/** Asks where the picked messages are to be deleted. "For everyone" is only offered while it is still possible. */
@Composable
fun DeleteMessagesDialog(count: Int, forEveryone: Boolean, onForEveryone: () -> Unit, onForMe: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.delete_messages_title, count, count)) },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                if (forEveryone) TextButton(onForEveryone) { Text(stringResource(R.string.delete_for_everyone), color = MaterialTheme.colorScheme.error) }
                TextButton(onForMe) { Text(stringResource(R.string.delete_for_me), color = MaterialTheme.colorScheme.error) }
                TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        })
}

/** How many chats messages can be passed on to in one go, as in WhatsApp. */
const val FORWARD_LIMIT = 5

/**
 * Choosing where the picked messages go: the chats one has, most recent first, then everyone else.
 * [onSend] gets the chosen chats in the order they were ticked.
 */
@Composable
fun ForwardDialog(onDismiss: () -> Unit, title: String? = null, without: Set<String> = emptySet(), onSend: (List<String>) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val chats by c.messages.chats().collectAsStateWithLifecycle(initialValue = emptyList())
    val contacts by c.contacts.contacts().collectAsStateWithLifecycle(initialValue = emptyList())
    val groups by c.groups.groupsFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val selfId = c.selfId.orEmpty()
    var picked by remember { mutableStateOf(listOf<String>()) }

    class Target(val id: String, val name: String, val avatarVersion: Int, val groupPhoto: String?)
    val blocked by c.blockedIds.collectAsStateWithLifecycle()
    val targets = remember(chats, contacts, groups, blocked) {
        val open = groups.filter { it.has(selfId) }.associateBy { it.chatId }
        // nothing is written to someone who is blocked, so nothing is forwarded to them either
        val fromChats = chats.filter { !it.removed && it.peerUserId !in blocked && (!it.isGroup || it.peerUserId in open) }
            .map { Target(it.peerUserId, it.displayName, it.avatarVersion, it.groupPhoto) }
        val seen = fromChats.map { it.id }.toSet()
        val restGroups = open.values.filter { it.chatId !in seen }.map { Target(it.chatId, it.name, 0, it.photo) }
        val restPeople = contacts.filter { it.userId !in seen && it.userId != selfId && it.userId !in blocked }.map { Target(it.userId, it.displayName, it.avatarVersion, null) }
        (fromChats + restGroups + restPeople).filter { it.id !in without }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(title ?: stringResource(R.string.forward_to)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                    colors = brandBarColors())
            },
            floatingActionButton = {
                if (picked.isNotEmpty()) FloatingActionButton(onClick = { onSend(picked) }, containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.action_forward))
                }
            },
        ) { pad ->
            if (targets.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(pad).padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.forward_none), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
                items(targets, key = { it.id }) { t ->
                    val on = t.id in picked
                    val limitReached = stringResource(R.string.forward_limit, FORWARD_LIMIT)
                    fun toggle() {
                        picked = when {
                            on -> picked - t.id
                            picked.size >= FORWARD_LIMIT -> { Toast.makeText(context, limitReached, Toast.LENGTH_SHORT).show(); picked }
                            else -> picked + t.id
                        }
                    }
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { toggle() }.semantics { selected = on }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val groupId = groupIdOf(t.id)
                        if (groupId != null) GroupAvatar(groupId, t.groupPhoto, size = 44.dp) else Avatar(t.id, t.name, t.avatarVersion, size = 44.dp)
                        Text(t.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Checkbox(checked = on, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

/** The words of the picked messages, oldest first, for the clipboard. */
fun copyText(selected: List<ChatMessage>): String = selected.filter { !it.deleted && it.body.isNotEmpty() }.joinToString("\n") { it.body }
