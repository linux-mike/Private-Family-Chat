package app.familychat.android.ui.chat

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.wrapContentHeight
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.attendance
import app.familychat.core.msg.chosen
import app.familychat.core.msg.tally
import app.familychat.protocol.ContactCard
import app.familychat.protocol.Content
import app.familychat.protocol.Event
import app.familychat.protocol.Poll
import app.familychat.protocol.Share
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** What a person does with a poll, an event or a contact card in a message. */
sealed interface ShareAction {
    /** This person tapped an answer of the poll: its place among the answers. Which answers that leaves chosen is worked out where they are kept. */
    data class Vote(val option: Int) : ShareAction
    data object ShowVotes : ShareAction
    /** Whether this person comes to the event; empty takes the answer back. */
    data class Rsvp(val answer: String) : ShareAction
    data object ShowGuests : ShareAction
    data object AddToCalendar : ShareAction
    data object CancelEvent : ShareAction
    /** Open the chat with a member whose card this is. */
    data class Message(val userId: String) : ShareAction
    data object SaveContact : ShareAction
    data class Dial(val number: String) : ShareAction
    data class Mail(val address: String) : ShareAction
}

/** Whether this version draws [share] itself. What it does not draw is shown as the message's words, which say the same. */
fun drawn(share: Share?): Boolean = share != null && (share.poll != null || share.event != null || share.contact != null)

/**
 * The poll, event or contact card of [m]. [onAction] null: nothing can be done with it (messages are being
 * picked). [canAnswer] false: the chat is closed to this person — they can look, not vote, answer or call off.
 * [onLongPress]: holding an answer of a poll picks the message, as holding the bubble does.
 * [knows]: whether someone is a member this person can write to.
 */
@Composable
internal fun ShareBody(m: ChatMessage, selfId: String, nameOf: (String) -> String, fg: Color, quiet: Color, knows: (String) -> Boolean,
                       onAction: ((ShareAction) -> Unit)?, canAnswer: Boolean = true, onLongPress: (() -> Unit)? = null,
                       modifier: Modifier = Modifier, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()) {
    val share = m.share ?: return
    // on one's own bubble the brand colour is the background: marks are drawn in the colour of the words there
    val accent = if (m.outgoing) fg else MaterialTheme.colorScheme.tertiary
    Column(modifier.widthIn(min = 230.dp)) {
        share.poll?.let { PollCard(it, m.answers, selfId, fg, quiet, accent, onAction, canAnswer, onLongPress) }
        share.event?.let { EventCard(it, m.answers, selfId, m.outgoing, fg, quiet, accent, onAction, canAnswer, zone, locale) }
        share.contact?.let { ContactCardView(it, selfId, fg, quiet, accent, knows, onAction) }
    }
}

@Composable
private fun PollCard(poll: Poll, answers: Map<String, String>, selfId: String, fg: Color, quiet: Color, accent: Color, onAction: ((ShareAction) -> Unit)?,
                     canAnswer: Boolean, onLongPress: (() -> Unit)?) {
    val counted = remember(poll, answers) { tally(poll, answers) }
    val mine = remember(poll, answers, selfId) { chosen(poll, answers[selfId]) }
    Text(poll.question, color = fg, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Text(stringResource(if (poll.multiple) R.string.poll_select_many else R.string.poll_select_one), color = quiet, style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
    poll.options.forEachIndexed { i, option ->
        val picked = i in mine
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .then(if (onAction != null && canAnswer) Modifier.combinedClickable(role = if (poll.multiple) Role.Checkbox else Role.RadioButton,
                onLongClick = onLongPress) { onAction(ShareAction.Vote(i)) } else Modifier)
            .semantics(mergeDescendants = true) { selected = picked }.heightIn(min = 48.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (picked) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, Modifier.size(22.dp), tint = if (picked) accent else quiet)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(option, Modifier.weight(1f), color = fg, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.width(8.dp))
                    Text(counted.voters[i].size.toString(), Modifier.testTag("votes-$i"), color = quiet, style = MaterialTheme.typography.labelLarge)
                }
                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(fg.copy(alpha = 0.16f))) {
                    Box(Modifier.fillMaxWidth(counted.shares[i]).height(6.dp).clip(RoundedCornerShape(3.dp)).background(accent))
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CardButton(stringResource(R.string.poll_view_votes), accent, Modifier, onAction?.let { { it(ShareAction.ShowVotes) } })
    }
}

/** When an event takes place, as this phone writes dates and times: its end is given by the hour alone if it is on the same day. */
fun eventTime(e: Event, zone: ZoneId, locale: Locale): String {
    val full = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
    val hour = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    val start = Instant.ofEpochMilli(e.startsAt).atZone(zone)
    val end = e.endsAt?.let { Instant.ofEpochMilli(it).atZone(zone) }
    val text = full.format(start) + when {
        end == null -> ""
        end.toLocalDate() == start.toLocalDate() -> " – " + hour.format(end)
        else -> " – " + full.format(end)
    }
    return text.replace('\u202f', ' ').replace('\u00a0', ' ')   // some languages put spaces there that do not break; plain ones read the same
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EventCard(e: Event, answers: Map<String, String>, selfId: String, own: Boolean, fg: Color, quiet: Color, accent: Color,
                      onAction: ((ShareAction) -> Unit)?, canAnswer: Boolean, zone: ZoneId, locale: Locale) {
    val guests = remember(answers) { attendance(answers) }
    val mine = answers[selfId]
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Event, null, Modifier.size(22.dp), tint = accent)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, color = fg, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                textDecoration = if (e.cancelled) TextDecoration.LineThrough else null)
            Text(remember(e, zone, locale) { eventTime(e, zone, locale) }, color = fg, style = MaterialTheme.typography.bodyMedium)
            if (e.place.isNotEmpty()) Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Place, null, Modifier.size(16.dp), tint = quiet)
                Spacer(Modifier.width(4.dp))
                Text(e.place, color = fg, style = MaterialTheme.typography.bodyMedium)
            }
            if (e.description.isNotEmpty()) Text(e.description, color = fg, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp))
        }
    }
    if (e.cancelled) {
        Text(stringResource(R.string.event_cancelled), color = quiet, style = MaterialTheme.typography.labelLarge, fontStyle = FontStyle.Italic, modifier = Modifier.padding(top = 6.dp))
        return
    }
    val summary = listOfNotNull(
        guests.going.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.event_going, it, it) },
        guests.maybe.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.event_maybe, it, it) },
    ).joinToString(" · ").ifEmpty { stringResource(R.string.event_no_answers) }
    Text(summary, color = quiet, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(6.dp))
            .then(if (onAction != null) Modifier.clickable(onClickLabel = stringResource(R.string.event_guests), role = Role.Button) { onAction(ShareAction.ShowGuests) } else Modifier)
            .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically))
    // the answers and the buttons go onto a second line where one is too short: on a narrow screen, with large letters
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((answer, label) in listOf(Content.Change.GOING to R.string.event_going, Content.Change.MAYBE to R.string.event_maybe, Content.Change.NOT_GOING to R.string.event_not_going)) {
            val picked = mine == answer
            Row(Modifier.clip(RoundedCornerShape(50)).border(1.dp, if (picked) accent else fg.copy(alpha = 0.4f), RoundedCornerShape(50))
                .background(if (picked) accent.copy(alpha = 0.22f) else Color.Transparent)
                .then(if (onAction != null && canAnswer) Modifier.clickable(role = Role.RadioButton) { onAction(ShareAction.Rsvp(if (picked) "" else answer)) } else Modifier)
                .semantics(mergeDescendants = true) { selected = picked }.heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (picked) { Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = accent); Spacer(Modifier.width(4.dp)) }
                Text(stringResource(label), color = fg, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
    FlowRow(Modifier.padding(top = 2.dp)) {
        CardButton(stringResource(R.string.event_add_to_calendar), accent, Modifier, onAction?.let { { it(ShareAction.AddToCalendar) } })
        if (own && canAnswer) CardButton(stringResource(R.string.event_cancel), accent, Modifier, onAction?.let { { it(ShareAction.CancelEvent) } })
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ContactCardView(card: ContactCard, selfId: String, fg: Color, quiet: Color, accent: Color, knows: (String) -> Boolean, onAction: ((ShareAction) -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Text(card.name.take(1).uppercase(), color = accent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(card.name, color = fg, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            for (number in card.phones) Text(number, color = fg, style = MaterialTheme.typography.bodyMedium, textDecoration = TextDecoration.Underline,
                modifier = Modifier.then(if (onAction != null) Modifier.clickable(onClickLabel = stringResource(R.string.contact_dial), role = Role.Button) { onAction(ShareAction.Dial(number)) } else Modifier)
                    .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically))
            for (address in card.emails) Text(address, color = fg, style = MaterialTheme.typography.bodyMedium, textDecoration = TextDecoration.Underline,
                modifier = Modifier.then(if (onAction != null) Modifier.clickable(onClickLabel = stringResource(R.string.contact_mail), role = Role.Button) { onAction(ShareAction.Mail(address)) } else Modifier)
                    .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically))
        }
    }
    FlowRow(Modifier.padding(top = 2.dp)) {
        val member = card.userId?.takeIf { it != selfId && knows(it) }
        if (member != null) CardButton(stringResource(R.string.contact_message), accent, Modifier, onAction?.let { { it(ShareAction.Message(member)) } })
        if (card.phones.isNotEmpty() || card.emails.isNotEmpty()) CardButton(stringResource(R.string.contact_add), accent, Modifier, onAction?.let { { it(ShareAction.SaveContact) } })
    }
}

@Composable
private fun CardButton(text: String, color: Color, modifier: Modifier, onClick: (() -> Unit)?) {
    TextButton(onClick = { onClick?.invoke() }, enabled = onClick != null, modifier = modifier,
        colors = ButtonDefaults.textButtonColors(contentColor = color, disabledContentColor = color.copy(alpha = 0.6f))) { Text(text, maxLines = 1) }
}

/** Opens the phone's calendar with the event filled in. False if the phone has no calendar app. */
fun addToCalendar(context: Context, e: Event): Boolean = start(context, Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
    .putExtra(CalendarContract.Events.TITLE, e.title).putExtra(CalendarContract.Events.DESCRIPTION, e.description).putExtra(CalendarContract.Events.EVENT_LOCATION, e.place)
    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.startsAt).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.endsAt ?: (e.startsAt + 3_600_000)))

/** Opens the phone's address book with the card filled in, to be kept as a new contact or added to one. */
fun saveContact(context: Context, card: ContactCard): Boolean = start(context, Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
    .putExtra(ContactsContract.Intents.Insert.NAME, card.name)
    .apply {
        card.phones.getOrNull(0)?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
        card.phones.getOrNull(1)?.let { putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, it) }
        card.emails.getOrNull(0)?.let { putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
    })

/** Opens the dialler with the number typed in; nothing is called before the person says so. */
fun dial(context: Context, number: String): Boolean = start(context, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))

fun mail(context: Context, address: String): Boolean = start(context, Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", address, null)))

private fun start(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
} catch (e: ActivityNotFoundException) { false } catch (e: SecurityException) { false }
