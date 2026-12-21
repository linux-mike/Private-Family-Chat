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
import app.familychat.android.FamilyChatApp
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.core.net.ConnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the process alive so the encrypted connection stays open without any push service.
 * The connection itself belongs to [app.familychat.android.AppContainer].
 */
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_connection), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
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
            (application as FamilyChatApp).container.connState.collect { nm.notify(ID, build(it == ConnState.CONNECTED)) }
        }
    }

    private fun build(connected: Boolean): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_chat)
        .setContentTitle(getString(if (connected) R.string.service_connected else R.string.service_connecting))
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
        fun start(context: Context) {
            // Android may refuse a start from the background; the next time the app is opened it starts again.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ConnectionService::class.java)) }
        }
        fun stop(context: Context) { context.stopService(Intent(context, ConnectionService::class.java)) }
    }
}
