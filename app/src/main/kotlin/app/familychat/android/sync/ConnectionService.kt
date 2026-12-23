package app.familychat.android.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.familychat.android.AppLanguage
import app.familychat.android.FamilyChatApp
import kotlinx.coroutines.flow.combine
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.core.net.ConnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * Keeps the process alive so the encrypted connection stays open without any push service.
 * The connection itself belongs to [app.familychat.android.AppContainer].
 */
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, applicationContext.getString(R.string.channel_connection), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, ID, build(false), type)
        } catch (e: RuntimeException) {
            // Android can refuse this when it restarts the service by itself while the app is in the background.
            // Give up quietly; the service starts again the next time the app is opened.
            stopSelf()
            return
        }
        scope.launch {
            // Written anew also when the app's language changes: it stays on show for days.
            (application as FamilyChatApp).container.connState.combine(AppLanguage.changes) { state, _ -> state }
                .collect { nm.notify(ID, build(it == ConnState.CONNECTED)) }
        }
        // Updates come from the server, not a store. Whoever does not open the app is told with a notification; the
        // updater itself asks the server at most every few hours, and again sooner if it could not be reached.
        scope.launch {
            val c = (application as FamilyChatApp).container
            while (true) {
                c.updater.check()
                val open = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                c.updateNotice.onState(c.updater.state.value, appOpen = open)
                delay(UPDATE_LOOK_EVERY_MS)
            }
        }
    }

    /** The words come through the app, not this service: on phones before Android 13 only the app carries a picked language. */
    private fun build(connected: Boolean): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_chat)
        .setContentTitle(applicationContext.getString(if (connected) R.string.service_connected else R.string.service_connecting))
        .setOngoing(true).setSilent(true).setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val CHANNEL = "connection"
        private const val ID = 1
        private const val UPDATE_LOOK_EVERY_MS = 3600_000L
        fun start(context: Context) {
            // Android may refuse a start from the background; the next time the app is opened it starts again.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ConnectionService::class.java)) }
        }
        fun stop(context: Context) { context.stopService(Intent(context, ConnectionService::class.java)) }
    }
}
