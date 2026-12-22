package app.familychat.android.ui.chat

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.android.data.ContactEntity
import app.familychat.android.ui.common.Avatar
import app.familychat.core.msg.attendance
import app.familychat.core.msg.tally
import app.familychat.protocol.ContactCard
import app.familychat.protocol.Event
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import app.familychat.protocol.CallLink
import app.familychat.protocol.MAX_EVENT_DESCRIPTION
import app.familychat.protocol.MAX_EVENT_TITLE
import app.familychat.protocol.MAX_PLACE_NAME
import app.familychat.protocol.MAX_POLL_OPTION
import app.familychat.protocol.MAX_POLL_OPTIONS
import app.familychat.protocol.MAX_POLL_QUESTION
import app.familychat.protocol.Poll
import app.familychat.protocol.Share
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Asks for a question and its answers. A new empty line appears as soon as the last one is used. */
@Composable
fun PollEditorDialog(onDismiss: () -> Unit, onSend: (Poll) -> Unit) {
    var question by rememberSaveable { mutableStateOf("") }
    val options = remember { mutableStateListOf("", "") }
    var multiple by rememberSaveable { mutableStateOf(true) }
    val poll = Share(poll = Poll(question, options.toList(), multiple)).sanitized()?.poll
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.poll_new)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(question, { question = it.take(MAX_POLL_QUESTION) }, Modifier.fillMaxWidth().testTag("poll-question"),
                    label = { Text(stringResource(R.string.poll_question)) }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                options.forEachIndexed { i, text ->
                    OutlinedTextField(text, { value ->
                        options[i] = value.take(MAX_POLL_OPTION).replace("\n", "")
                        if (i == options.lastIndex && value.isNotBlank() && options.size < MAX_POLL_OPTIONS) options.add("")
                    }, Modifier.fillMaxWidth().testTag("poll-option-$i"), singleLine = true,
                        label = { Text(stringResource(R.string.poll_option, i + 1)) }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                }
                Row(Modifier.fillMaxWidth().toggleable(multiple, role = Role.Switch) { multiple = it }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.poll_multiple), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(multiple, null)
                }
            }
        },
        confirmButton = { TextButton({ poll?.let(onSend) }, enabled = poll != null) { Text(stringResource(R.string.send)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** The next full hour after [now], as people would write it in [zone]. */
internal fun nextFullHour(now: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(now).atZone(zone).withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli()

/** Asks for what takes place, when and where. It starts at the next full hour unless another time is chosen. */
@Composable
fun EventEditorDialog(onDismiss: () -> Unit, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(), onSend: (Event) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var place by rememberSaveable { mutableStateOf("") }
    var start by rememberSaveable { mutableStateOf(nextFullHour(now, zone)) }
    var end by rememberSaveable { mutableStateOf<Long?>(null) }
    // a call for the event: 0 none, 1 voice, 2 video. Its room is made once, whatever is chosen meanwhile.
    var call by rememberSaveable { mutableStateOf(0) }
    val room = rememberSaveable { CallLink.new(true).roomId }
    val code = if (call == 0) "" else CallLink(room, video = call == 2).code()
    val event = Share(event = Event(name, description, start, end, place, call = code)).sanitized()?.event?.takeIf { it.startsAt > now && (end == null || it.endsAt != null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.event_new)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(MAX_EVENT_TITLE).replace("\n", "") }, Modifier.fillMaxWidth().testTag("event-name"), singleLine = true,
                    label = { Text(stringResource(R.string.event_name)) }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                Moment(stringResource(R.string.event_starts), start, zone, "event-start") { start = it; end?.let { e -> if (e <= it) end = it + 3_600_000 } }
                val until = end
                if (until == null) TextButton({ end = start + 3_600_000 }) { Text(stringResource(R.string.event_add_end)) }
                else {
                    Moment(stringResource(R.string.event_ends), until, zone, "event-end") { end = it }
                    if (until <= start) Text(stringResource(R.string.event_end_before_start), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    TextButton({ end = null }) { Text(stringResource(R.string.event_remove_end)) }
                }
                if (start <= now) Text(stringResource(R.string.event_in_the_past), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                OutlinedTextField(place, { place = it.take(MAX_PLACE_NAME).replace("\n", "") }, Modifier.fillMaxWidth().testTag("event-place"), singleLine = true,
                    label = { Text(stringResource(R.string.event_place)) }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                OutlinedTextField(description, { description = it.take(MAX_EVENT_DESCRIPTION) }, Modifier.fillMaxWidth().testTag("event-description"), maxLines = 4,
                    label = { Text(stringResource(R.string.event_description)) }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                Text(stringResource(R.string.event_call), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((kind, label, tag) in listOf(Triple(0, R.string.event_call_none, "event-call-none"), Triple(1, R.string.call_link_kind_voice, "event-call-voice"),
                        Triple(2, R.string.call_link_kind_video, "event-call-video"))) {
                        FilterChip(selected = call == kind, onClick = { call = kind }, label = { Text(stringResource(label)) }, modifier = Modifier.testTag(tag))
                    }
                }
                if (call != 0) Text(stringResource(R.string.event_call_hint), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ event?.let(onSend) }, enabled = event != null) { Text(stringResource(R.string.send)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** A day and a time of day, each on a button that opens its chooser. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Moment(label: String, at: Long, zone: ZoneId, tag: String, onChange: (Long) -> Unit) {
    val context = LocalContext.current
    var asking by remember { mutableStateOf(0) }   // 1 the day, 2 the time of day
    val t = Instant.ofEpochMilli(at).atZone(zone)
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ asking = 1 }, Modifier.testTag("$tag-day")) { Text(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(t)) }
            OutlinedButton({ asking = 2 }, Modifier.testTag("$tag-time")) { Text(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(t).replace('\u202f', ' ')) }
        }
    }
    when (asking) {
        1 -> {
            // the chooser counts days in universal time: the day is taken from it, the time of day stays
            val picker = rememberDatePickerState(initialSelectedDateMillis = t.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            DatePickerDialog(onDismissRequest = { asking = 0 },
                confirmButton = { TextButton({
                    picker.selectedDateMillis?.let { ms ->
                        val day: LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        onChange(day.atTime(t.toLocalTime()).atZone(zone).toInstant().toEpochMilli())
                    }
                    asking = 0
                }) { Text(stringResource(R.string.ok)) } },
                dismissButton = { TextButton({ asking = 0 }) { Text(stringResource(R.string.cancel)) } }) { DatePicker(picker) }
        }
        2 -> {
            val clock = rememberTimePickerState(initialHour = t.hour, initialMinute = t.minute, is24Hour = DateFormat.is24HourFormat(context))
            AlertDialog(onDismissRequest = { asking = 0 }, text = { TimePicker(clock) },
                confirmButton = { TextButton({ onChange(t.withHour(clock.hour).withMinute(clock.minute).withSecond(0).withNano(0).toInstant().toEpochMilli()); asking = 0 }) { Text(stringResource(R.string.ok)) } },
                dismissButton = { TextButton({ asking = 0 }) { Text(stringResource(R.string.cancel)) } })
        }
    }
}

/** Who chose which answer of a poll. */
@Composable
fun VotesDialog(poll: Poll, answers: Map<String, String>, nameOf: (String) -> String, onDismiss: () -> Unit) {
    val counted = remember(poll, answers) { tally(poll, answers) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(poll.question) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                poll.options.forEachIndexed { i, option -> Names("$option · ${counted.voters[i].size}", counted.voters[i], nameOf) }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } })
}

/** Who comes to an event, who may come and who does not. */
@Composable
fun GuestsDialog(answers: Map<String, String>, nameOf: (String) -> String, onDismiss: () -> Unit) {
    val guests = remember(answers) { attendance(answers) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.event_guests)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (guests.going.isEmpty() && guests.maybe.isEmpty() && guests.notGoing.isEmpty()) Text(stringResource(R.string.event_no_answers))
                if (guests.going.isNotEmpty()) Names(stringResource(R.string.event_going) + " · " + guests.going.size, guests.going, nameOf)
                if (guests.maybe.isNotEmpty()) Names(stringResource(R.string.event_maybe) + " · " + guests.maybe.size, guests.maybe, nameOf)
                if (guests.notGoing.isNotEmpty()) Names(stringResource(R.string.event_not_going) + " · " + guests.notGoing.size, guests.notGoing, nameOf)
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } })
}

@Composable
private fun Names(title: String, userIds: List<String>, nameOf: (String) -> String) {
    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
    for (id in userIds) Text(nameOf(id), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 3.dp))
}

/** Whose card to send: someone from the phone's address book, or a member of this Family Chat. */
@Composable
fun ContactSourceDialog(members: List<ContactEntity>, onDismiss: () -> Unit, onAddressBook: () -> Unit, onMember: (ContactEntity) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.contact_share_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().clickable(onClick = onAddressBook).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Contacts, null, tint = MaterialTheme.colorScheme.tertiary)
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(R.string.contact_from_address_book), style = MaterialTheme.typography.bodyLarge)
                }
                if (members.isNotEmpty()) Row(Modifier.padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Groups, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(R.string.contact_from_members), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                for (m in members) Row(Modifier.fillMaxWidth().clickable { onMember(m) }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(m.userId, m.displayName, m.avatarVersion, size = 36.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(m.displayName, style = MaterialTheme.typography.bodyLarge)
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/**
 * The card of the one person the owner has just picked in the phone's address book. The app can read that one
 * entry and nothing else of the address book; null if it has no name.
 */
fun pickedContact(context: Context, uri: Uri): ContactCard? = try {
    context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
        if (!c.moveToFirst()) null
        // a card without its number would be of no use, and would not say that something is missing
        else cleanNumber(c.getString(1).orEmpty())?.let { number -> Share(contact = ContactCard(c.getString(0).orEmpty(), listOf(number))).sanitized()?.contact }
    }
} catch (e: SecurityException) { null } catch (e: IllegalArgumentException) { null }

/**
 * A number as an address book keeps it, made into one a card can carry: digits of any script as 0–9, spaces that
 * do not break as plain ones, marks that only steer the direction of writing left out, and cut where something
 * follows that is no part of a number ("ext. 12"). Null if no number is left.
 */
fun cleanNumber(raw: String): String? {
    val plain = buildString {
        for (ch in raw) when {
            Character.isDigit(ch) -> append('0' + Character.digit(ch, 10))
            ch == '\u00a0' || ch == '\u202f' || ch == '\u2009' -> append(' ')
            Character.getType(ch) == Character.FORMAT.toInt() -> Unit
            else -> append(ch)
        }
    }
    val number = plain.trim().takeWhile { it in "+0123456789 ()./-" }.trim()
    return ContactCard("x", listOf(number)).sanitized()?.phones?.singleOrNull()
}

/** Shows the contact picked from the address book before it goes into the chat: the phone's picker closes on one tap. */
@Composable
fun ContactConfirmDialog(card: ContactCard, onDismiss: () -> Unit, onSend: (ContactCard) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.contact_send_title)) },
        text = {
            Column {
                Text(card.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                for (number in card.phones) Text(number, style = MaterialTheme.typography.bodyLarge)
                for (address in card.emails) Text(address, style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { TextButton({ onSend(card) }) { Text(stringResource(R.string.send)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}

/** Asks the phone's address book for one person with a number. The app gets to read that one entry, nothing else. */
class PickPhone : androidx.activity.result.contract.ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): android.content.Intent =
        android.content.Intent(android.content.Intent.ACTION_PICK).setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
    override fun parseResult(resultCode: Int, intent: android.content.Intent?): Uri? = intent?.takeIf { resultCode == android.app.Activity.RESULT_OK }?.data
}
