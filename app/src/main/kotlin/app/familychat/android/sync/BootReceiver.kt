package app.familychat.android.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.familychat.android.FamilyChatApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** After a reboot or an app update: waking the process is enough, the app then reconnects by itself. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val container = (context.applicationContext as FamilyChatApp).container
        val pending = goAsync()
        container.scope.launch {
            try { withTimeoutOrNull(8_000) { container.ready.await() } } finally { pending.finish() }
        }
    }
}
