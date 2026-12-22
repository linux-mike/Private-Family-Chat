package app.familychat.android.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.familychat.android.FamilyChatApp
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.CallLink
import app.familychat.protocol.Content
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A call that was set for a time: the event it belongs to, and the chat that event is in. */
data class PlannedCall(val chat: String, val messageId: String, val title: String, val at: Long, val link: CallLink)

/** How long after its start a planned call is still worth a reminder (the phone was off, or asleep). */
const val REMINDER_LATE_MS = 30 * 60_000L

/**
 * The calls planned in [events] that this person may come to, soonest first: the event has a call, was not called
 * off, and they have not said that they do not come.
 */
fun plannedCalls(events: List<ChatMessage>, selfId: String): List<PlannedCall> = events.mapNotNull { m ->
    val e = m.share?.event ?: return@mapNotNull null
    val link = e.callLink() ?: return@mapNotNull null
    if (e.cancelled || m.answers[selfId] == Content.Change.NOT_GOING) null else PlannedCall(m.peerUserId, m.id, e.title, e.startsAt, link)
}.sortedBy { it.at }

/** Which of [planned] to remind of now: those that began after [remindedUpTo], and not too long ago. */
fun dueCalls(planned: List<PlannedCall>, remindedUpTo: Long, now: Long): List<PlannedCall> =
    planned.filter { it.at in (remindedUpTo + 1)..now && now - it.at <= REMINDER_LATE_MS }

/** When the next of [planned] begins, if one is still to come. */
fun nextCallAt(planned: List<PlannedCall>, now: Long): Long? = planned.firstOrNull { it.at > now }?.at

/**
 * Reminds of the calls that were set for a time, when that time has come: once each. [remindedUpTo] is kept
 * across restarts, so that a call is not announced again — and one that began while the phone was off still is,
 * if that was not long ago.
 */
class CallReminders(
    private val planned: Flow<List<PlannedCall>>,
    private val now: () -> Long,
    private val remindedUpTo: () -> Long,
    private val setRemindedUpTo: (Long) -> Unit,
    private val remind: (PlannedCall) -> Unit,
) {
    // null until the list has been read: before that nothing is announced — and nothing counted as looked at
    @Volatile private var latest: List<PlannedCall>? = null
    private val read = kotlinx.coroutines.CompletableDeferred<Unit>()

    /** Announces what is due. Returns how many calls that were. */
    @Synchronized fun remindDue(): Int {
        val latest = latest ?: return 0
        val t = now()
        val due = dueCalls(latest, remindedUpTo(), t)
        setRemindedUpTo(t)
        due.forEach(remind)
        return due.size
    }

    /** The same, once the list of planned calls has been read: for an alarm that started the app. */
    suspend fun remindDueWhenRead(): Int { read.await(); return remindDue() }

    /** Runs until cancelled. [onNext] hears when the next call begins (null: none is planned): the place to set an alarm. */
    suspend fun run(onNext: (Long?) -> Unit = {}, sleep: suspend (Long) -> Unit = { delay(it) }) {
        planned.collectLatest { list ->
            latest = list
            while (true) {
                remindDue()
                read.complete(Unit)
                val at = nextCallAt(list, now())
                onNext(at)
                if (at == null) break
                sleep((at - now()).coerceAtLeast(0))
            }
        }
    }
}

/** Shows that a planned call begins: a tap opens the chat of its event and asks whether to come into the call. */
fun showCallReminder(context: Context, p: PlannedCall) {
    val id = 2000 + (p.messageId.hashCode() and 0x0FFFFFFF)
    val open = PendingIntent.getActivity(context, id,
        Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse("familychat://call/" + p.link.code()))
            .putExtra(Notifier.EXTRA_PEER, p.chat).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val kind = context.getString(if (p.link.video) R.string.call_video else R.string.call_voice)
    val n = NotificationCompat.Builder(context, Notifier.CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_chat)
        .setColor(ContextCompat.getColor(context, R.color.royal_blue))
        .setContentTitle(p.title)
        .setContentText(context.getString(R.string.event_call_starts, kind))
        .setWhen(p.at).setShowWhen(true)
        .setCategory(NotificationCompat.CATEGORY_EVENT)
        .setContentIntent(open).setAutoCancel(true)
        .addAction(0, context.getString(R.string.call_link_join), open)
        // the lock screen says that a call begins, not which
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(NotificationCompat.Builder(context, Notifier.CHANNEL).setSmallIcon(R.drawable.ic_stat_chat)
            .setContentTitle(context.getString(R.string.app_name)).setContentText(context.getString(R.string.event_call_starts, kind)).build())
        .build()
    @Suppress("MissingPermission")
    runCatching { NotificationManagerCompat.from(context).notify(id, n) }
}

/** Wakes the app when a planned call begins and the app is not running. Android may deliver it a few minutes late while the phone sleeps deeply. */
class CallReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as FamilyChatApp).container
        val pending = goAsync()
        container.scope.launch {
            try { withTimeoutOrNull(9_000) { container.ready.await(); container.remindOfCalls() } } finally { pending.finish() }
        }
    }

    companion object {
        /** Sets the alarm for [at], or takes it back with null. */
        fun arm(context: Context, at: Long?) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val wake = PendingIntent.getBroadcast(context, 1, Intent(context, CallReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (at == null) alarms.cancel(wake) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake)
        }
    }
}
