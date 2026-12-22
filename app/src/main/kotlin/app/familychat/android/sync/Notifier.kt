package app.familychat.android.sync

import app.familychat.protocol.groupIdOf
import app.familychat.android.ui.common.previewText
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import app.familychat.android.AppContainer
import app.familychat.android.MainActivity
import app.familychat.android.R
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.flow.first

/** One notification per chat, showing the unread messages. Hidden on the lock screen until unlocked. */
class Notifier(private val context: Context, private val container: AppContainer) {
    private val nm = NotificationManagerCompat.from(context)

    init {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH))
    }

    private fun id(peerUserId: String) = 1000 + (peerUserId.hashCode() and 0x0FFFFFFF)

    /** Brings a notification that is up for this chat in line with the chat (a message was deleted or edited), without sounding again. */
    suspend fun refresh(peerUserId: String) {
        if (nm.activeNotifications.any { it.id == id(peerUserId) }) show(peerUserId, alert = false)
    }

    suspend fun show(peerUserId: String, alert: Boolean = true) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val unread = container.messages.messages(peerUserId).first()
            .filter { !it.outgoing && it.kind == MsgKind.TEXT && it.status == MsgStatus.RECEIVED }.takeLast(8)
        if (unread.isEmpty()) { cancel(peerUserId); return }
        suspend fun person(userId: String) = Person.Builder()
            .setName(container.contacts.get(userId)?.displayName ?: context.getString(R.string.unknown_name)).setKey(userId).build()
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName(context.getString(R.string.you)).build())
        val group = groupIdOf(peerUserId)?.let { container.groups.group(it) }
        if (group != null) {
            // A group: its name on top, and each line says who wrote it.
            style.setConversationTitle(group.name).setGroupConversation(true)
            val people = HashMap<String, Person>()
            unread.forEach { m ->
                val who = m.senderUserId ?: return@forEach
                style.addMessage(previewText(context, m), m.serverTimestamp ?: m.sentAt, people.getOrPut(who) { person(who) })
            }
        } else {
            val sender = person(peerUserId)
            unread.forEach { style.addMessage(previewText(context, it), it.serverTimestamp ?: it.sentAt, sender) }
        }

        val nid = id(peerUserId)
        val open = PendingIntent.getActivity(context, nid,
            Intent(context, MainActivity::class.java).putExtra(EXTRA_PEER, peerUserId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun broadcast(action: String, mutable: Boolean) = PendingIntent.getBroadcast(context, nid,
            Intent(context, ReplyReceiver::class.java).setAction(action).putExtra(EXTRA_PEER, peerUserId),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE))
        val reply = NotificationCompat.Action.Builder(R.drawable.ic_stat_chat, context.getString(R.string.notif_reply), broadcast(ACTION_REPLY, true))
            .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(context.getString(R.string.message_hint)).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build()
        val read = NotificationCompat.Action.Builder(R.drawable.ic_stat_chat, context.getString(R.string.notif_mark_read), broadcast(ACTION_READ, false))
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build()

        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_chat)
            .setColor(ContextCompat.getColor(context, R.color.royal_blue))
            .setStyle(style)
            .setContentIntent(open).setAutoCancel(true)
            .setOnlyAlertOnce(!alert).setSilent(!alert)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(GROUP)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_chat)
                .setContentTitle(context.getString(R.string.app_name)).setContentText(context.getString(R.string.notif_new_message)).build())
            .addAction(reply).addAction(read)
            .build()
        @Suppress("MissingPermission")
        nm.notify(nid, n)
    }

    fun cancel(peerUserId: String) = nm.cancel(id(peerUserId))

    fun cancelAll() {
        nm.activeNotifications.filter { it.id >= 1000 }.forEach { nm.cancel(it.id) }
    }

    companion object {
        const val CHANNEL = "messages"
        const val GROUP = "chats"
        const val EXTRA_PEER = "peer"
        const val KEY_REPLY = "reply"
        const val ACTION_REPLY = "app.familychat.android.REPLY"
        const val ACTION_READ = "app.familychat.android.MARK_READ"
    }
}
