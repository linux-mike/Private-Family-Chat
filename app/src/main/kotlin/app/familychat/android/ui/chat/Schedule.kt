package app.familychat.android.ui.chat

import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.android.data.ScheduledMessage
import app.familychat.core.schedule.QuickTime
import app.familychat.core.schedule.canSchedule
import app.familychat.core.schedule.pickedTime
import app.familychat.core.schedule.quickTimes
import app.familychat.core.text.styled
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import app.familychat.android.ui.common.inLanguage
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val dayAndTime by inLanguage { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT) }

/** A moment as a message set for later shows it: the time alone if it is today, else the day with it. */
fun scheduleText(at: Long, now: ZonedDateTime = ZonedDateTime.now()): String {
    val t = Instant.ofEpochMilli(at).atZone(now.zone)
    return if (t.toLocalDate() == now.toLocalDate()) formatTime(at) else dayAndTime.format(t)
}

/**
 * The send button. Held down it offers to send later instead ([onLater]; null where that makes no sense). Screen
 * readers find the same under the button's actions.
 */
@Composable
fun SendButton(onSend: () -> Unit, onLater: (() -> Unit)?, modifier: Modifier = Modifier) {
    val presses = remember { MutableInteractionSource() }
    // true from the moment holding has opened "send later" until the finger is up: that lift is not a tap on "send"
    val held = remember { booleanArrayOf(false) }
    val later by rememberUpdatedState(onLater)
    val holdFor = LocalViewConfiguration.current.longPressTimeoutMillis
    val haptics = LocalHapticFeedback.current
    val label = stringResource(R.string.schedule_title)
    LaunchedEffect(presses) {
        presses.interactions.collectLatest { i ->   // a lift or a slide away arrives as the next one and ends the wait
            if (i is PressInteraction.Press) {
                held[0] = false
                delay(holdFor)
                later?.let { held[0] = true; haptics.performHapticFeedback(HapticFeedbackType.LongPress); it() }
            }
        }
    }
    FilledIconButton(onClick = { if (held[0]) held[0] = false else onSend() }, interactionSource = presses,
        modifier = modifier.size(52.dp).semantics { if (onLater != null) customActions = listOf(CustomAccessibilityAction(label) { onLater(); true }) },
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary),
    ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send)) }
}

/** Asks when: three quick times, or a day and a time of one's own. [onPick] gets a moment that [canSchedule] accepts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleDialog(onDismiss: () -> Unit, now: () -> ZonedDateTime = { ZonedDateTime.now() }, onPick: (Long) -> Unit) {
    val context = LocalContext.current
    var step by rememberSaveable { mutableStateOf(0) }   // 0 the quick times, 1 the day, 2 the time of day
    var day by rememberSaveable { mutableStateOf<Long?>(null) }
    val opened = remember { now() }
    when (step) {
        0 -> AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.schedule_title)) },
            text = {
                Column {
                    for ((which, at) in quickTimes(opened)) {
                        val label = stringResource(when (which) {
                            QuickTime.IN_AN_HOUR -> R.string.schedule_in_an_hour
                            QuickTime.THIS_EVENING -> R.string.schedule_this_evening
                            QuickTime.TOMORROW_MORNING -> R.string.schedule_tomorrow_morning
                        })
                        Choice(label, scheduleText(at.toInstant().toEpochMilli(), opened)) { onPick(at.toInstant().toEpochMilli()) }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Choice(stringResource(R.string.schedule_pick), null) { step = 1 }
                }
            },
            confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
        1 -> {
            val today = opened.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            val picker = rememberDatePickerState(initialSelectedDateMillis = day ?: today, selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today && utcTimeMillis <= today + 366L * 24 * 3600_000
                override fun isSelectableYear(year: Int) = year >= opened.year && year <= opened.year + 1
            })
            DatePickerDialog(onDismissRequest = onDismiss,
                confirmButton = { TextButton({ picker.selectedDateMillis?.let { day = it; step = 2 } }, enabled = picker.selectedDateMillis != null) { Text(stringResource(R.string.next)) } },
                dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } }) { DatePicker(picker) }
        }
        else -> {
            val start = opened.plusHours(1)
            val clock = rememberTimePickerState(initialHour = start.hour, initialMinute = start.minute, is24Hour = DateFormat.is24HourFormat(context))
            AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.schedule_title)) },
                text = { TimePicker(clock) },
                confirmButton = {
                    TextButton({
                        val at = pickedTime(day ?: return@TextButton, clock.hour, clock.minute, ZoneId.systemDefault())
                        if (canSchedule(at, now().toInstant().toEpochMilli())) onPick(at)
                        else Toast.makeText(context, R.string.schedule_too_soon, Toast.LENGTH_LONG).show()
                    }) { Text(stringResource(R.string.schedule_set)) }
                },
                dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
        }
    }
}

@Composable
private fun Choice(label: String, detail: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Above the input bar while messages wait for their time in this chat: how many, and when the next goes out. */
@Composable
fun ScheduledBar(waiting: List<ScheduledMessage>, onClick: () -> Unit) {
    if (waiting.isEmpty()) return
    val next = waiting.firstOrNull { !it.failed }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Schedule, null, tint = MaterialTheme.colorScheme.secondary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(pluralStringResource(R.plurals.scheduled_count, waiting.size, waiting.size), style = MaterialTheme.typography.labelLarge)
                Text(if (next != null) stringResource(R.string.scheduled_next, scheduleText(next.sendAt)) else stringResource(R.string.scheduled_failed),
                    style = MaterialTheme.typography.bodySmall, color = if (next != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** The messages that wait in this chat: each can go now, get another time, or be removed. */
@Composable
fun ScheduledListDialog(waiting: List<ScheduledMessage>, onDismiss: () -> Unit, onSendNow: (String) -> Unit, onMove: (String, Long) -> Unit, onDelete: (String) -> Unit) {
    var moving by rememberSaveable { mutableStateOf<String?>(null) }
    moving?.let { id -> ScheduleDialog(onDismiss = { moving = null }) { at -> moving = null; onMove(id, at) }; return }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.scheduled_title)) },
        text = {
            LazyColumn {
                items(waiting, key = { it.id }) { m ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(styled(m.body).text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(if (m.failed) stringResource(R.string.scheduled_failed) else scheduleText(m.sendAt), style = MaterialTheme.typography.bodySmall,
                            color = if (m.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton({ onDelete(m.id) }) { Text(stringResource(R.string.delete)) }
                            TextButton({ moving = m.id }) { Text(stringResource(R.string.scheduled_change_time)) }
                            TextButton({ onSendNow(m.id) }) { Text(stringResource(R.string.scheduled_send_now)) }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.done)) } })
}
