package app.familychat.android.ui.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import app.familychat.core.msg.listeners
import app.familychat.core.msg.played
import app.familychat.core.msg.playedAt
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.data.MemberReceipt
import app.familychat.android.data.MessageInfo
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.groupIdOf

/** Who of a group has read a message, who has it but has not read it, and who does not have it yet. */
data class ReceiptGroups(val read: List<MemberReceipt>, val delivered: List<MemberReceipt>, val remaining: List<MemberReceipt>)

/** Sorts a group message's receipts: the latest reader first; without a time (from before the app kept them), last. */
fun receiptGroups(members: List<MemberReceipt>): ReceiptGroups {
    val read = members.filter { it.status == MsgStatus.READ }.sortedByDescending { it.readAt ?: Long.MIN_VALUE }
    val delivered = members.filter { it.status == MsgStatus.DELIVERED }.sortedByDescending { it.deliveredAt ?: Long.MIN_VALUE }
    return ReceiptGroups(read, delivered, members.filter { it.status != MsgStatus.READ && it.status != MsgStatus.DELIVERED })
}

/** How far one's own message got: delivered and read, and when — in a group for every member. */
@Composable
fun MessageInfoScreen(chatId: String, messageId: String, onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val messages by c.messages.messages(chatId).collectAsStateWithLifecycle(initialValue = null)
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val unknown = stringResource(R.string.unknown_name)
    val you = stringResource(R.string.you)
    val selfId = c.selfId.orEmpty()
    val message = messages?.firstOrNull { it.outgoing && it.id == messageId }
    val info by remember(messageId) { c.messages.infoFlow(messageId) }.collectAsStateWithLifecycle(initialValue = null)
    // the message was deleted while this was open
    LaunchedEffect(messages != null, message == null) { if (messages != null && message == null) onBack() }

    val timeUnknown = stringResource(R.string.info_time_unknown)
    fun at(ms: Long?, reached: Boolean): String = when {
        ms != null -> DateUtils.formatDateTime(context, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
        reached -> timeUnknown
        else -> "—"
    }

    Scaffold(topBar = { BackTopBar(stringResource(R.string.info_title), onBack) }, containerColor = FamilyChatTheme.chatColors.chatBackground) { pad ->
        val m = message ?: return@Scaffold
        val known = info ?: return@Scaffold
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp)) {
                Bubble(m, selfId, nameOf = { if (it == selfId) you else people[it]?.displayName ?: unknown }, onTap = {}, onLongPress = {}, onQuote = {}, onReactions = {})
            }
            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                if (groupIdOf(chatId) == null) {
                    Line(MsgStatus.READ, stringResource(R.string.info_read), at(known.readAt, m.status == MsgStatus.READ))
                    HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    Line(MsgStatus.DELIVERED, stringResource(R.string.info_delivered), at(known.deliveredAt, m.status == MsgStatus.READ || m.status == MsgStatus.DELIVERED))
                    if (m.attachment?.playable == true) {
                        HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            PlayedIcon(m.played(chatId), Modifier.size(22.dp))
                            Spacer(Modifier.width(18.dp))
                            Text(stringResource(R.string.info_played), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Text(at(m.playedAt(chatId), m.played(chatId)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    val groups = remember(known.members) { receiptGroups(known.members) }
                    @Composable fun section(title: String, mark: @Composable () -> Unit, list: List<Pair<String, String?>>) {
                        if (list.isEmpty()) return
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            mark()
                            Spacer(Modifier.width(8.dp))
                            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        for ((userId, time) in list) {
                            val name = people[userId]?.displayName ?: unknown
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(userId, name, people[userId]?.avatarVersion ?: 0, size = 40.dp)
                                Spacer(Modifier.width(12.dp))
                                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                time?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                    @Composable fun people(title: String, status: MsgStatus, list: List<MemberReceipt>, time: (MemberReceipt) -> String?) =
                        section(title, { StatusTick(status, onBubble = false, Modifier.size(18.dp)) }, list.map { it.userId to time(it) })
                    // Who has listened to a voice message comes first: that is the furthest it can get.
                    val listened = remember(m.answers, known.members) { m.listeners(known.members.map { it.userId }) }
                    section(stringResource(R.string.info_played_by), { PlayedIcon(true, Modifier.size(18.dp)) }, listened.map { (id, time) -> id to at(time, true) })
                    people(stringResource(R.string.info_read_by), MsgStatus.READ, groups.read) { at(it.readAt, true) }
                    people(stringResource(R.string.info_delivered_to), MsgStatus.DELIVERED, groups.delivered) { at(it.deliveredAt, true) }
                    people(stringResource(R.string.info_remaining, groups.remaining.size), MsgStatus.SENT, groups.remaining) { null }
                }
            }
        }
    }
}

/** The microphone that says whether a voice message was listened to, as it looks outside a bubble. */
@Composable
private fun PlayedIcon(played: Boolean, modifier: Modifier = Modifier) =
    Icon(Icons.Filled.Mic, null, modifier, tint = if (played) MaterialTheme.colorScheme.tertiary else FamilyChatTheme.chatColors.tick)

@Composable
private fun Line(status: MsgStatus, title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusTick(status, onBubble = false, Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
