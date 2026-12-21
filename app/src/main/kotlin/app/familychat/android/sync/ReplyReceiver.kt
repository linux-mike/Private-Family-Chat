package app.familychat.android.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import app.familychat.android.FamilyChatApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Handles "Reply" and "Mark as read" pressed on a message notification. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val peer = intent.getStringExtra(Notifier.EXTRA_PEER) ?: return
        val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.KEY_REPLY)?.toString()?.trim()
        val container = (context.applicationContext as FamilyChatApp).container
        val pending = goAsync()
        container.scope.launch {
            try {
                withTimeoutOrNull(9_000) {
                    container.ready.await()
                    if (!reply.isNullOrEmpty()) container.sendText(peer, reply.take(16_000))
                    container.markRead(peer)
                }
            } finally {
                container.notifier.cancel(peer)
                pending.finish()
            }
        }
    }
}
