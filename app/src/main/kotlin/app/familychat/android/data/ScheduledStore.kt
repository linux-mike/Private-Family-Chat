package app.familychat.android.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

/** A message that waits on this phone for its time. See [ScheduledEntity]. */
data class ScheduledMessage(val id: String, val peerUserId: String, val body: String, val sendAt: Long, val failed: Boolean = false)

/** Messages written now and sent later. They are this phone's own business: nothing of them is on the server. */
class ScheduledStore(db: AppDb, private val clock: () -> Long = System::currentTimeMillis) {
    private val dao = db.messageDao()

    suspend fun add(peerUserId: String, body: String, sendAt: Long): ScheduledMessage {
        require(body.isNotBlank() && body.length <= MAX_CHARS) { "a message set for later must have 1 to $MAX_CHARS characters" }
        val e = ScheduledEntity(UUID.randomUUID().toString(), peerUserId, body, sendAt, clock())
        dao.putScheduled(e)
        return e.shown()
    }

    /** Those of one chat, the next one first. */
    fun ofChat(peerUserId: String): Flow<List<ScheduledMessage>> = dao.scheduledFlow(peerUserId).map { rows -> rows.map { it.shown() } }.distinctUntilChanged()

    suspend fun get(id: String): ScheduledMessage? = dao.scheduled(id)?.shown()
    suspend fun due(now: Long): List<ScheduledMessage> = dao.dueScheduled(now).map { it.shown() }
    /** When the next one is due; null while none waits. */
    fun next(): Flow<Long?> = dao.nextScheduledFlow().distinctUntilChanged()
    suspend fun fail(id: String) = dao.failScheduled(id)
    /** Another time for it; one that had failed waits again. False if it is gone (sent or removed meanwhile). */
    suspend fun move(id: String, sendAt: Long): Boolean = dao.moveScheduled(id, sendAt) > 0
    /** False if it was gone already. */
    suspend fun remove(id: String): Boolean = dao.deleteScheduled(id) > 0

    private fun ScheduledEntity.shown() = ScheduledMessage(id, peerUserId, body, sendAt, failed)

    private companion object { const val MAX_CHARS = 16_000 }
}
