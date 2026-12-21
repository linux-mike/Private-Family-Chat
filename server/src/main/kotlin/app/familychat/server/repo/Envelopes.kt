package app.familychat.server.repo

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.EnvelopeType
import app.familychat.protocol.ServerFrame
import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import app.familychat.server.Db
import java.util.UUID

data class Stored(val serverMsgId: Long, val serverTimestamp: Long, val isNew: Boolean, val toUser: UUID, val toDevice: Int)

class Envelopes(private val db: Db) {
    /**
     * Persists a message for its recipient. Idempotent on (sender, clientMsgId): a resend returns the first row.
     * Returns null when the recipient device does not exist (removed or never registered).
     */
    fun store(from: AuthedDevice, send: ClientFrame.Send): Stored? {
        val toUser = runCatching { UUID.fromString(send.toUserId) }.getOrNull() ?: return null
        val bytes = send.ciphertext.unb64()
        return db.tx { c ->
            val exists = c.prepareStatement("SELECT 1 FROM devices WHERE user_id = ? AND device_id = ?").use {
                it.setObject(1, toUser); it.setInt(2, send.toDeviceId); it.executeQuery().use { rs -> rs.next() }
            }
            if (!exists) return@tx null
            // One writer at a time per recipient, until commit: ids then become visible in order, and a phone reading its
            // backlog by "id greater than the last one I got" cannot skip an envelope that commits late.
            c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").use {
                it.setString(1, "$toUser/${send.toDeviceId}"); it.executeQuery().close()
            }
            val inserted = c.prepareStatement(
                """INSERT INTO envelopes (to_user, to_device, from_user, from_device, client_msg_id, type, ciphertext)
                   VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (from_user, from_device, client_msg_id) DO NOTHING
                   RETURNING id, created_at"""
            ).use {
                it.setObject(1, toUser); it.setInt(2, send.toDeviceId); it.setObject(3, from.userId); it.setInt(4, from.deviceId)
                it.setString(5, send.clientMsgId); it.setInt(6, send.type.ordinal); it.setBytes(7, bytes)
                it.executeQuery().use { rs -> if (rs.next()) Stored(rs.getLong(1), rs.getTimestamp(2).time, true, toUser, send.toDeviceId) else null }
            }
            inserted ?: c.prepareStatement(
                "SELECT id, created_at, to_user, to_device FROM envelopes WHERE from_user = ? AND from_device = ? AND client_msg_id = ?"
            ).use {
                it.setObject(1, from.userId); it.setInt(2, from.deviceId); it.setString(3, send.clientMsgId)
                it.executeQuery().use { rs ->
                    if (rs.next()) Stored(rs.getLong(1), rs.getTimestamp(2).time, false, rs.getObject(3, UUID::class.java), rs.getInt(4)) else null
                }
            }
        }
    }

    fun pending(userId: UUID, deviceId: Int, afterId: Long = 0, limit: Int = 200): List<ServerFrame.Deliver> = db.tx { c ->
        c.prepareStatement(
            """SELECT id, from_user, from_device, type, ciphertext, created_at FROM envelopes
               WHERE to_user = ? AND to_device = ? AND id > ? ORDER BY id LIMIT ?"""
        ).use {
            it.setObject(1, userId); it.setInt(2, deviceId); it.setLong(3, afterId); it.setInt(4, limit)
            it.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(
                        ServerFrame.Deliver(rs.getLong(1), rs.getString(2), rs.getInt(3), EnvelopeType.entries[rs.getInt(4)], rs.getBytes(5).b64(), rs.getTimestamp(6).time)
                    )
                }
            }
        }
    }

    fun ack(userId: UUID, deviceId: Int, serverMsgId: Long) {
        db.tx { c ->
            c.prepareStatement("DELETE FROM envelopes WHERE id = ? AND to_user = ? AND to_device = ?").use {
                it.setLong(1, serverMsgId); it.setObject(2, userId); it.setInt(3, deviceId); it.executeUpdate()
            }
        }
    }

    fun purgeOlderThan(days: Int): Int = db.tx { c ->
        c.prepareStatement("DELETE FROM envelopes WHERE created_at < now() - make_interval(days => ?)").use { it.setInt(1, days); it.executeUpdate() }
    }
}
