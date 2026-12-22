package app.familychat.android.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.protocol.AppRelease

/**
 * Says that the server offers a newer version to someone who is not looking at the app: one notification per version.
 * Whoever has the app open sees the banner above the chats instead.
 */
class UpdateNotice(private val prefs: SharedPreferences, private val show: (AppRelease) -> Unit, private val hide: () -> Unit) {
    /** [state]: what the updater knows now. [appOpen]: the app is on the screen. */
    fun onState(state: UpdateState, appOpen: Boolean) {
        val offered = when (state) {
            UpdateState.None -> { hide(); return }
            is UpdateState.Downloading -> return   // the person is at it already
            is UpdateState.Available -> state.release
            is UpdateState.Ready -> state.release
            is UpdateState.Failed -> state.release
        }
        if (appOpen || prefs.getInt(KEY, 0) >= offered.versionCode) return
        prefs.edit().putInt(KEY, offered.versionCode).apply()
        show(offered)
    }

    companion object {
        const val NOTIFICATION_ID = 7
        private const val KEY = "update_told"
    }
}

private const val CHANNEL = "updates"

/** "Update available — Family Chat 0.6.2 is ready." Tapping it opens the app, where the banner has the Update button. */
fun showUpdateNotification(context: Context, release: AppRelease) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT))
    val open = PendingIntent.getActivity(context, UpdateNotice.NOTIFICATION_ID,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    nm.notify(UpdateNotice.NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_chat)
        .setContentTitle(context.getString(R.string.update_available))
        .setContentText(context.getString(R.string.update_notice_body, release.versionName))
        .setAutoCancel(true).setOnlyAlertOnce(true)
        .setContentIntent(open)
        .build())
}

fun hideUpdateNotification(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(UpdateNotice.NOTIFICATION_ID)
