package app.familychat.android.media

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.familychat.android.FamilyChatApp
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.android.sync.Notifier

/**
 * A voice message goes on playing when the app leaves the screen. This notification is then where it can be paused,
 * continued and stopped; a tap on it opens the chat. Whoever has the app open has the bar above the chats instead.
 */
class VoiceNotice(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    /** [now]: what the player has loaded. [appOpen]: the app is on the screen. */
    fun update(now: VoicePlayer.Now?, appOpen: Boolean) {
        val track = now?.track
        if (track == null || appOpen || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            nm.cancel(NOTIFICATION_ID)
            return
        }
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_playback), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).putExtra(Notifier.EXTRA_PEER, track.chatId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun press(action: String) = PendingIntent.getBroadcast(context, NOTIFICATION_ID,
            Intent(context, VoiceActionReceiver::class.java).setAction(action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_chat)
            .setContentTitle(track.title)
            .setContentText(context.getString(R.string.kind_voice))
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(now.playing).setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
            .setContentIntent(open)
            .setDeleteIntent(press(ACTION_STOP))   // swiped away while paused: that is the end of it
            .addAction(0, context.getString(if (now.playing) R.string.pause else R.string.play), press(ACTION_TOGGLE))
            .addAction(0, context.getString(R.string.voice_stop), press(ACTION_STOP))
            .build())
    }

    companion object {
        const val NOTIFICATION_ID = 8
        const val ACTION_TOGGLE = "app.familychat.android.VOICE_TOGGLE"
        const val ACTION_STOP = "app.familychat.android.VOICE_STOP"
        private const val CHANNEL = "playback"
    }
}

/** "Pause", "Play" and "Stop playing" pressed on the notification of a voice message that is playing. */
class VoiceActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val player = (context.applicationContext as FamilyChatApp).container.voicePlayer   // receivers run on the main thread, like the player
        val now = player.now.value ?: return
        when (intent.action) {
            VoiceNotice.ACTION_TOGGLE -> player.toggle(now.path, now.track)
            VoiceNotice.ACTION_STOP -> player.stop()
        }
    }
}
