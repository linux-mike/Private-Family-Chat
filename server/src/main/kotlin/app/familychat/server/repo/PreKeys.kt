package app.familychat.server.repo

import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.PreKeyBundleDto
import app.familychat.protocol.PreKeyCount
import app.familychat.protocol.PublicPreKey
import app.familychat.protocol.ReplenishRequest
import app.familychat.protocol.SignedPublicPreKey
import app.familychat.protocol.b64
import app.familychat.protocol.unb64
import app.familychat.server.Db
import java.sql.Connection
import java.util.UUID

class PreKeys(private val db: Db) {
    fun store(c: Connection, userId: UUID, deviceId: Int, keys: DeviceKeys) {
        c.prepareStatement("INSERT INTO signed_prekeys (user_id, device_id, key_id, public_key, signature) VALUES (?, ?, ?, ?, ?)").use {
            it.setObject(1, userId); it.setInt(2, deviceId); it.setInt(3, keys.signedPreKey.id)
            it.setBytes(4, keys.signedPreKey.publicKey.unb64()); it.setBytes(5, keys.signedPreKey.signature.unb64()); it.executeUpdate()
        }
        insertKyber(c, userId, deviceId, listOf(keys.lastResortKyberPreKey), lastResort = true)
        insertKyber(c, userId, deviceId, keys.oneTimeKyberPreKeys, lastResort = false)
        insertOneTime(c, userId, deviceId, keys.oneTimePreKeys)
    }

    fun replenish(userId: UUID, deviceId: Int, req: ReplenishRequest) = db.tx { c ->
        insertOneTime(c, userId, deviceId, req.oneTimePreKeys)
        insertKyber(c, userId, deviceId, req.oneTimeKyberPreKeys, lastResort = false)
    }

    fun count(userId: UUID, deviceId: Int): PreKeyCount = db.tx { c ->
        fun n(sql: String) = c.prepareStatement(sql).use {
            it.setObject(1, userId); it.setInt(2, deviceId); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
        PreKeyCount(
            n("SELECT count(*) FROM one_time_prekeys WHERE user_id = ? AND device_id = ?"),
            n("SELECT count(*) FROM kyber_prekeys WHERE user_id = ? AND device_id = ? AND NOT last_resort"),
        )
    }

    /** Hands out one one-time prekey and one one-time Kyber key (each used once); falls back to the last-resort Kyber key. */
    fun takeBundle(userId: UUID, deviceId: Int): PreKeyBundleDto? = db.tx { c ->
        val device = c.prepareStatement(
            """SELECT d.registration_id, d.identity_key, s.key_id, s.public_key, s.signature
               FROM devices d JOIN signed_prekeys s ON s.user_id = d.user_id AND s.device_id = d.device_id
               WHERE d.user_id = ? AND d.device_id = ?"""
        ).use {
            it.setObject(1, userId); it.setInt(2, deviceId)
            it.executeQuery().use { rs ->
                if (!rs.next()) null
                else Triple(rs.getInt(1), rs.getBytes(2).b64(), SignedPublicPreKey(rs.getInt(3), rs.getBytes(4).b64(), rs.getBytes(5).b64()))
            }
        } ?: return@tx null

        val oneTime = c.prepareStatement(
            """DELETE FROM one_time_prekeys WHERE (user_id, device_id, key_id) IN (
                 SELECT user_id, device_id, key_id FROM one_time_prekeys WHERE user_id = ? AND device_id = ?
                 ORDER BY key_id LIMIT 1 FOR UPDATE SKIP LOCKED)
               RETURNING key_id, public_key"""
        ).use {
            it.setObject(1, userId); it.setInt(2, deviceId)
            it.executeQuery().use { rs -> if (rs.next()) PublicPreKey(rs.getInt(1), rs.getBytes(2).b64()) else null }
        }

        val kyber = c.prepareStatement(
            """DELETE FROM kyber_prekeys WHERE (user_id, device_id, key_id) IN (
                 SELECT user_id, device_id, key_id FROM kyber_prekeys WHERE user_id = ? AND device_id = ? AND NOT last_resort
                 ORDER BY key_id LIMIT 1 FOR UPDATE SKIP LOCKED)
               RETURNING key_id, public_key, signature"""
        ).use {
            it.setObject(1, userId); it.setInt(2, deviceId)
            it.executeQuery().use { rs -> if (rs.next()) SignedPublicPreKey(rs.getInt(1), rs.getBytes(2).b64(), rs.getBytes(3).b64()) else null }
        } ?: c.prepareStatement("SELECT key_id, public_key, signature FROM kyber_prekeys WHERE user_id = ? AND device_id = ? AND last_resort LIMIT 1").use {
            it.setObject(1, userId); it.setInt(2, deviceId)
            it.executeQuery().use { rs -> if (rs.next()) SignedPublicPreKey(rs.getInt(1), rs.getBytes(2).b64(), rs.getBytes(3).b64()) else null }
        } ?: return@tx null

        PreKeyBundleDto(userId.toString(), deviceId, device.first, device.second, device.third, kyber, oneTime)
    }

    private fun insertOneTime(c: Connection, userId: UUID, deviceId: Int, keys: List<PublicPreKey>) {
        if (keys.isEmpty()) return
        c.prepareStatement("INSERT INTO one_time_prekeys (user_id, device_id, key_id, public_key) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING").use {
            for (k in keys) { it.setObject(1, userId); it.setInt(2, deviceId); it.setInt(3, k.id); it.setBytes(4, k.publicKey.unb64()); it.addBatch() }
            it.executeBatch()
        }
    }

    private fun insertKyber(c: Connection, userId: UUID, deviceId: Int, keys: List<SignedPublicPreKey>, lastResort: Boolean) {
        if (keys.isEmpty()) return
        c.prepareStatement("INSERT INTO kyber_prekeys (user_id, device_id, key_id, public_key, signature, last_resort) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING").use {
            for (k in keys) {
                it.setObject(1, userId); it.setInt(2, deviceId); it.setInt(3, k.id)
                it.setBytes(4, k.publicKey.unb64()); it.setBytes(5, k.signature.unb64()); it.setBoolean(6, lastResort); it.addBatch()
            }
            it.executeBatch()
        }
    }
}
