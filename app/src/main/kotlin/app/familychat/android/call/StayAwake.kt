package app.familychat.android.call

import android.content.Context
import android.os.PowerManager

/**
 * Keeps the phone from falling asleep while a call needs it to do something although nothing is heard: waiting
 * alone in the call of a link, where it has to tell the server again and again that it is still there. (With a
 * call that rings or runs, the sound keeps the phone awake by itself.)
 */
class StayAwake(context: Context) {
    private val lock: PowerManager.WakeLock? = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "familychat:call-wait")?.apply { setReferenceCounted(false) }

    val held: Boolean get() = lock?.isHeld == true

    /** Awake for at most [forMs] from now, or — false — no longer than the phone likes. */
    fun set(on: Boolean, forMs: Long = 0) {
        val l = lock ?: return
        runCatching { if (on) l.acquire(forMs) else if (l.isHeld) l.release() }
    }
}
