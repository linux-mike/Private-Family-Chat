package app.familychat.android.ui.chat

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.core.chats.REPORTED_MESSAGES
import app.familychat.core.msg.ChatMessage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** In place of the input bar, in the chat with someone who is blocked. */
@Composable
internal fun BlockedBar(onUnblock: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp).navigationBarsPadding(),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.blocked_bar), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onUnblock) { Text(stringResource(R.string.unblock_action)) }
    }
}

/** Asks before someone is blocked, and says what that means. */
@Composable
fun BlockDialog(name: String, onDismiss: () -> Unit, onBlock: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.block_title, name)) },
        text = { Text(stringResource(R.string.block_body)) },
        confirmButton = { TextButton(onBlock) { Text(stringResource(R.string.block_action)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/**
 * Asks before someone is reported to [admins] (their names), and whether they are to be blocked and the chat
 * deleted along with it — ticked to begin with, as in WhatsApp.
 */
@Composable
fun ReportDialog(name: String, admins: String, onDismiss: () -> Unit, onReport: (alsoBlock: Boolean) -> Unit) {
    var alsoBlock by remember { mutableStateOf(true) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.report_title, name)) },
        text = {
            Column {
                Text(stringResource(R.string.report_body, REPORTED_MESSAGES, admins))
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(alsoBlock, role = Role.Checkbox) { alsoBlock = it }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(alsoBlock, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.report_also_block))
                }
            }
        },
        confirmButton = { TextButton({ onReport(alsoBlock) }) { Text(stringResource(R.string.report_action)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** Everyone who is blocked ([blocked]: id and name), each with a way back. */
@Composable
fun BlockedListDialog(blocked: List<Pair<String, String>>, onDismiss: () -> Unit, onUnblock: (String) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_blocked)) },
        text = {
            if (blocked.isEmpty()) Text(stringResource(R.string.blocked_list_empty))
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                for ((id, name) in blocked) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), maxLines = 1)
                    TextButton({ onUnblock(id) }) { Text(stringResource(R.string.unblock_action)) }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } })
}

/** The message a report is: who is reported, and [messages], the last things they wrote, each with its time. */
fun reportText(resources: Resources, name: String, messages: List<ChatMessage>, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).withZone(zone)
    return buildString {
        append(resources.getString(R.string.report_message_head, name))
        if (messages.isEmpty()) { append("\n\n").append(resources.getString(R.string.report_message_none)); return@buildString }
        append("\n\n").append(resources.getString(R.string.report_message_list))
        for (m in messages) {
            append("\n\n").append(time.format(Instant.ofEpochMilli(m.serverTimestamp ?: m.sentAt))).append('\n')
            if (m.attachment != null) append(resources.getString(R.string.report_attachment)).append(if (m.body.isEmpty()) "" else " ")
            append(m.body.take(REPORT_TEXT_MAX))
            if (m.body.length > REPORT_TEXT_MAX) append('…')
        }
    }
}

/** How much of one message a report quotes. */
private const val REPORT_TEXT_MAX = 1000
