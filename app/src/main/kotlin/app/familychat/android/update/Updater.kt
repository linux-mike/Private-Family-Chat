package app.familychat.android.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.familychat.core.update.UpdateCheck
import app.familychat.protocol.AppRelease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

sealed interface UpdateState {
    /** The server offers nothing newer (as far as is known). */
    data object None : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease, val fraction: Float) : UpdateState
    /** The file is on the phone and is the one the server described. */
    data class Ready(val release: AppRelease) : UpdateState
    data class Failed(val release: AppRelease) : UpdateState
}

/**
 * Updates without an app store: asks the app's own server whether it offers a newer version, fetches the file and
 * checks it. Installing is Android's part — it asks the person every time, and it refuses any file that is not signed
 * with the key of the installed app.
 */
class Updater(
    private val dir: File,
    private val ownVersionCode: Int,
    private val scope: CoroutineScope,
    /** A clock that only moves forward (milliseconds). */
    private val now: () -> Long,
    private val release: suspend () -> AppRelease?,
    private val download: suspend (to: File, maxBytes: Long, onProgress: (Long) -> Unit) -> Unit,
) {
    val state = MutableStateFlow<UpdateState>(UpdateState.None)
    val file: File get() = File(dir, "FamilyChat.apk")
    /** One question to the server at a time. */
    private val asking = Mutex()
    private var askedAt: Long? = null
    /**
     * Guards every change of [state] together with [run]. A fetch may only speak while its number is still [run]:
     * one that was overtaken (another version is offered, the offer was taken back) goes on reading its stream for a
     * moment — a blocked read cannot be interrupted — but changes neither the state nor the file any more.
     */
    private val gate = Any()
    private var run = 0
    private var job: Job? = null

    private fun newer(r: AppRelease?) = r != null && UpdateCheck.isNewer(r, ownVersionCode)

    /**
     * Asks the server. In the background at most every six hours; when the app is [opened], every time (but not
     * again within a minute: coming back from the camera or a call is no new opening); with [force] always.
     * True: something newer is offered; false: nothing newer; null: the server could not be asked (nothing changes then).
     */
    suspend fun check(force: Boolean = false, opened: Boolean = false): Boolean? = asking.withLock {
        val fresh = if (opened) OPENED_EVERY_MS else CHECK_EVERY_MS
        askedAt?.let { if (!force && now() - it < fresh) return state.value != UpdateState.None }
        val offered = try { release() } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
        askedAt = now()
        if (offered == null || !newer(offered)) {
            synchronized(gate) { stopFetch(); state.value = UpdateState.None }
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
            return false
        }
        settle(offered)
        true
    }

    /**
     * Brings the state in line with the newer version the server offers. The state as it is NOW counts, not as it
     * was before the server was asked: "Update" may have been tapped meanwhile.
     */
    private suspend fun settle(offered: AppRelease) {
        while (true) {
            val before = state.value
            if (before is UpdateState.Downloading && before.release == offered) return   // on its way
            val here = withContext(Dispatchers.IO) { UpdateCheck.verify(file, offered) }
            val done = synchronized(gate) {
                if (state.value != before) false   // it moved while the file was being read: look again
                else {
                    when {
                        here -> { stopFetch(); state.value = UpdateState.Ready(offered) }
                        before is UpdateState.Failed && before.release == offered -> Unit
                        else -> { stopFetch(); state.value = UpdateState.Available(offered) }   // also: fetched once, but the file is gone
                    }
                    true
                }
            }
            if (done) return
        }
    }

    /** Must hold [gate]. From here on a running fetch is nobody. */
    private fun stopFetch() { run++; job?.cancel(); job = null }

    /** Fetches the offered version. Does nothing if there is none, or it is being fetched or is here already. */
    fun fetch() {
        synchronized(gate) {
            val held = when (val s = state.value) { is UpdateState.Available -> s.release; is UpdateState.Failed -> s.release; else -> return }
            val mine = ++run
            state.value = UpdateState.Downloading(held, 0f)
            job = scope.launch(Dispatchers.IO) { fetch(mine, held) }
        }
    }

    /** Changes the state for fetch number [mine] — unless it has been overtaken. */
    private inline fun say(mine: Int, next: () -> UpdateState): Boolean = synchronized(gate) { if (run != mine) false else { state.value = next(); true } }

    private suspend fun fetch(mine: Int, held: AppRelease) {
        // What the server offers may have changed since it was last asked (a corrected version an hour later): fetching
        // the old description would fail its check every time. Not reachable: go on with what is known.
        val offered = try { release() } catch (e: CancellationException) { throw e } catch (e: Exception) { held }
        if (offered == null || !newer(offered)) { say(mine) { UpdateState.None }; return }
        if (offered != held && !say(mine) { UpdateState.Downloading(offered, 0f) }) return
        val part = File(dir, "FamilyChat.apk.$mine.part")   // its own file: an overtaken fetch may still be writing
        val ok = try {
            dir.mkdirs()
            synchronized(gate) { if (run == mine) file.delete() }
            download(part, offered.size) { got -> say(mine) { UpdateState.Downloading(offered, (got.toFloat() / offered.size).coerceIn(0f, 1f)) } }
            UpdateCheck.verify(part, offered) && synchronized(gate) { run == mine && part.renameTo(file) }
        } catch (e: CancellationException) { part.delete(); throw e } catch (e: Exception) { false }
        part.delete()
        say(mine) { if (ok) UpdateState.Ready(offered) else UpdateState.Failed(offered) }
    }

    /**
     * Hands the fetched file to Android's installer, which asks the person. False if that could not be started — or
     * the file is not there any more (Android empties the cache of a full phone): then it is offered again.
     */
    fun install(context: Context): Boolean {
        val ready = state.value as? UpdateState.Ready ?: return false
        if (!file.isFile || file.length() != ready.release.size) {
            synchronized(gate) { if (state.value == ready) state.value = UpdateState.Available(ready.release) }
            return false
        }
        return try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: ActivityNotFoundException) { false } catch (e: IllegalArgumentException) { false }
    }

    private companion object { const val CHECK_EVERY_MS = 6 * 3600_000L; const val OPENED_EVERY_MS = 60_000L }
}
