package app.familychat.android.sync

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.familychat.android.FamilyChatApp
import app.familychat.android.data.ScheduledMessage
import app.familychat.android.data.ScheduledStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hands messages that were set for a later time to the chat when that time has come.
 *
 * Each goes out exactly once, also if the app ends in the middle: the message is sent under the id it waited
 * under, so after a restart [wasSent] tells that it is in the chat already and only the waiting entry is cleared.
 * [send] answers false where the chat no longer takes messages; the entry then stays, marked, for the person to
 * decide. Being offline is no failure: a sent message waits in the chat like any other.
 */
class Scheduler(
    private val store: ScheduledStore,
    private val now: () -> Long,
    private val wasSent: suspend (id: String) -> Boolean,
    private val send: suspend (ScheduledMessage) -> Boolean,
) {
    private val oneAtATime = Mutex()

    /** Sends everything whose time has come. Returns how many went out. */
    suspend fun sendDue(): Int = oneAtATime.withLock {
        var sent = 0
        for (m in store.due(now())) if (handOver(m)) sent++
        sent
    }

    /** Sends this one now, whatever its time. False if it is gone, or the chat does not take it. */
    suspend fun sendNow(id: String): Boolean = oneAtATime.withLock { store.get(id)?.let { handOver(it) } ?: false }

    private suspend fun handOver(m: ScheduledMessage): Boolean {
        if (wasSent(m.id)) { store.remove(m.id); return false }
        val ok = try { send(m) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        if (ok) store.remove(m.id) else store.fail(m.id)
        return ok
    }

    /**
     * Runs until cancelled: sends what is overdue, then waits for the next one. [onNext] hears when that is (null:
     * none waits) — the place to set an alarm that wakes the app should it not be running then.
     */
    suspend fun run(onNext: (Long?) -> Unit = {}, sleep: suspend (Long) -> Unit = { delay(it) }): Unit = coroutineScope {
        // Handing over is a piece of work of its own. Every message that goes out changes which one is next, and
        // that restarts the waiting below — it must not cut off the message that is being sent just then.
        val due = Channel<Unit>(Channel.CONFLATED)
        launch { for (signal in due) sendDue() }
        store.next().collectLatest { at ->
            onNext(at)
            if (at != null) {
                val wait = at - now()
                if (wait > 0) sleep(wait)
                due.send(Unit)
            }
        }
    }
}

/**
 * Wakes the app when a message set for later is due and the app is not running. Android may deliver it a few
 * minutes late while the phone sleeps deeply; an alarm to the minute would need a permission of its own.
 */
class ScheduledReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as FamilyChatApp).container
        val pending = goAsync()
        container.scope.launch {
            try { withTimeoutOrNull(9_000) { container.ready.await(); container.sendDueScheduled() } } finally { pending.finish() }
        }
    }

    companion object {
        /** Sets the alarm for [at], or takes it back with null. */
        fun arm(context: Context, at: Long?) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val wake = PendingIntent.getBroadcast(context, 0, Intent(context, ScheduledReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (at == null) alarms.cancel(wake) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake)
        }
    }
}
