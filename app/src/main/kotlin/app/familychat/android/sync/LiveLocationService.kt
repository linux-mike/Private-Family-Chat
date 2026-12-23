package app.familychat.android.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.familychat.android.FamilyChatApp
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.android.ui.map.clockTime
import app.familychat.android.ui.map.LIVE_CHANNEL
import app.familychat.android.ui.map.liveNoticeOn
import app.familychat.android.ui.map.hasLocationPermission
import app.familychat.android.ui.map.positions
import app.familychat.core.geo.LiveSender
import app.familychat.core.geo.activeAt
import app.familychat.core.geo.nextEnd
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.familychat.protocol.Position

/**
 * Runs while this phone's owner shares where they are with a chat: passes each new position on, shows for how
 * long in a notification that cannot be missed, and ends with the last sharing. Android lets an app follow the
 * phone's position with the screen off only like this — started while the app is open, and visibly.
 */
class LiveLocationService : LifecycleService() {
    private var work: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val c = (application as FamilyChatApp).container
        // in the app's own scope: this service ends as soon as the list is empty, and the telling must not end with it
        if (intent?.action == ACTION_STOP) { c.scope.launch { c.stopAllLive() }; return START_NOT_STICKY }
        val until = c.liveShares.value.nextEnd(System.currentTimeMillis())
        try {
            ServiceCompat.startForeground(this, ID, build(until), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // not allowed now (the app is not open, or may no longer see the position): it is tried again when the app is opened
            stopSelf(); return START_NOT_STICKY
        }
        if (until == null) { finish(); return START_NOT_STICKY }
        // May the app no longer see the position, or no longer show that it shares it? Then the sharing is over, and the others are told.
        if (!hasLocationPermission(this) || !liveNoticeOn(this)) { c.scope.launch { c.stopAllLive() }; finish(); return START_NOT_STICKY }
        if (work == null) work = lifecycleScope.launch {
            val sender = LiveSender(System::currentTimeMillis) { share, position -> c.livePosition(share, position) }
            val turn = Mutex()
            var lastFix: Position? = null
            // every ten seconds or ten metres is plenty for a map someone else looks at, and easier on the battery
            launch { positions(this@LiveLocationService, 10_000L, 5f).collect { p -> lastFix = p; turn.withLock { sender.onFix(c.liveShares.value, p) } } }
            // standing still, the phone reports nothing: the sender still says "still here" now and then
            launch { while (true) { delay(30_000); lastFix?.let { p -> turn.withLock { sender.onFix(c.liveShares.value, p) } } } }
            c.liveShares.collectLatest { list ->
                // looked at again at least once a minute, whatever the clock does in between
                while (true) {
                    val now = System.currentTimeMillis()
                    val end = list.activeAt(now).maxOfOrNull { it.until }
                    if (end == null) { c.pruneLive(); finish(); return@collectLatest }
                    getSystemService(NotificationManager::class.java).notify(ID, build(end))
                    delay((list.nextEnd(now)!! - now + 500).coerceIn(500, 60_000))
                    c.pruneLive()   // if that changes the list, this starts anew with the new one
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun build(until: Long?): Notification {
        // Through the app, not this service: on phones before Android 13 only the app carries a picked language.
        val words = applicationContext
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, words.getString(R.string.channel_live_location), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, LiveLocationService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_chat)
            .setContentTitle(words.getString(R.string.live_notification_title))
            .setContentText(if (until != null) words.getString(R.string.location_live_until, clockTime(until)) else words.getString(R.string.location_live_ended))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(0, words.getString(R.string.location_stop), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val ID = 4107
        private const val CHANNEL = LIVE_CHANNEL
        private const val ACTION_STOP = "app.familychat.android.STOP_LIVE"
        /** Starts the service if a sharing runs. Does nothing harmful if it may not start now. */
        fun start(context: Context) { runCatching { ContextCompat.startForegroundService(context, Intent(context, LiveLocationService::class.java)) } }
    }
}
