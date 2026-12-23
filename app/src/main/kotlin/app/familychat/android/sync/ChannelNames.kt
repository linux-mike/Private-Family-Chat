package app.familychat.android.sync

import android.app.NotificationManager
import android.content.Context
import app.familychat.android.R

/** Every kind of notification the app has, and the words Android's settings show for it. */
val CHANNEL_NAMES: Map<String, Int> = mapOf(
    "messages" to R.string.channel_messages,
    "connection" to R.string.channel_connection,
    "updates" to R.string.channel_updates,
    "playback" to R.string.channel_playback,
    "live_location" to R.string.channel_live_location,
    "calls_incoming" to R.string.channel_calls_incoming,
    "calls_ongoing" to R.string.channel_calls_ongoing,
    "calls_missed" to R.string.channel_calls_missed,
)

/**
 * Android keeps the name a kind of notification was made with. When the app's language changes, the ones that are
 * there are named anew; everything else about them (sound, importance, what the person set) stays as it is.
 */
fun nameNotificationChannels(context: Context) {
    val nm = context.getSystemService(NotificationManager::class.java) ?: return
    for ((id, words) in CHANNEL_NAMES) {
        val channel = nm.getNotificationChannel(id) ?: continue
        val name = context.getString(words)
        if (channel.name?.toString() != name) { channel.name = name; nm.createNotificationChannel(channel) }
    }
}
