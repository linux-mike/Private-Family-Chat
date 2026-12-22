package app.familychat.android.ui.chat

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.android.ui.common.previewText
import app.familychat.core.msg.ChatMessage

/** How long a pin can be made to last; the middle one is offered first. */
val PIN_DURATIONS: List<Pair<Int, Long>> = listOf(
    R.string.pin_24h to 24 * 3600_000L, R.string.pin_7d to 7 * 24 * 3600_000L, R.string.pin_30d to 30 * 24 * 3600_000L)

/** The line a chat shows where someone pinned a message. [nameOf] is asked for whoever is not this phone's owner. */
fun pinNoteText(context: Context, note: ChatMessage, nameOf: (String) -> String): String =
    if (note.outgoing) context.getString(R.string.pin_note_you) else context.getString(R.string.pin_note_other, nameOf(note.senderUserId ?: note.peerUserId))

/**
 * The pinned messages of a chat, above its messages: one at a time, [index] of [pins] (the one pinned last is the
 * first). A tap leads to that message — the chat then moves on to the next pin.
 */
@Composable
fun PinnedBar(pins: List<ChatMessage>, index: Int, onClick: (ChatMessage) -> Unit) {
    val m = pins.getOrNull(index.coerceIn(0, (pins.size - 1).coerceAtLeast(0))) ?: return
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(R.string.pinned_go)) { onClick(m) }) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.PushPin, null, tint = MaterialTheme.colorScheme.secondary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (pins.size > 1) stringResource(R.string.pinned_position, index + 1, pins.size) else stringResource(R.string.pinned_one),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.SemiBold)
                Text(previewText(context, m), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Asks how long a message should stay pinned. [replaces]: the chat is full, the oldest pin makes room. */
@Composable
fun PinDialog(replaces: Boolean, onDismiss: () -> Unit, onPick: (durationMs: Long) -> Unit) {
    var choice by remember { mutableIntStateOf(1) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pin_title)) },
        text = {
            Column {
                Text(stringResource(R.string.pin_body), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.padding(top = 8.dp))
                PIN_DURATIONS.forEachIndexed { i, (label, _) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(choice == i, role = Role.RadioButton) { choice = i }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(choice == i, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (replaces) Text(stringResource(R.string.pin_replaces), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ onPick(PIN_DURATIONS[choice].second) }) { Text(stringResource(R.string.action_pin)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}
