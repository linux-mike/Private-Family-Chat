package app.familychat.server.repo

import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.Member
import app.familychat.protocol.ProfileUpdate
import app.familychat.protocol.unb64
import app.familychat.server.Db
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.util.Base64
import java.util.UUID

data class AuthedDevice(val userId: UUID, val deviceId: Int, val isAdmin: Boolean)
data class Registered(val userId: UUID, val deviceId: Int, val token: String, val isAdmin: Boolean)

class Users(private val db: Db) {
    private val random = SecureRandom()

    /** Creates the user and its first device inside the caller's transaction. Only the token's hash is stored. */
    fun create(c: Connection, displayName: String, isAdmin: Boolean, keys: DeviceKeys): Registered {
        val userId = UUID.randomUUID()
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        c.prepareStatement("INSERT INTO users (id, display_name, is_admin) VALUES (?, ?, ?)").use {
            it.setObject(1, userId); it.setString(2, displayName); it.setBoolean(3, isAdmin); it.executeUpdate()
        }
        c.prepareStatement("INSERT INTO devices (user_id, device_id, registration_id, identity_key, token_hash) VALUES (?, 1, ?, ?, ?)").use {
            it.setObject(1, userId); it.setInt(2, keys.registrationId); it.setBytes(3, keys.identityKey.unb64()); it.setBytes(4, hash(token))
            it.executeUpdate()
        }
        return Registered(userId, 1, token, isAdmin)
    }

    fun byToken(rawToken: String): AuthedDevice? = db.tx { c ->
        c.prepareStatement(
            "SELECT d.user_id, d.device_id, u.is_admin FROM devices d JOIN users u ON u.id = d.user_id WHERE d.token_hash = ?"
        ).use {
            it.setBytes(1, hash(rawToken))
            it.executeQuery().use { rs ->
                if (rs.next()) AuthedDevice(rs.getObject(1, UUID::class.java), rs.getInt(2), rs.getBoolean(3)) else null
            }
        }
    }

    fun members(): List<Member> = db.tx { c ->
        c.prepareStatement("SELECT id, display_name, about, avatar_version, is_admin FROM users ORDER BY lower(display_name), id").use {
            it.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(Member(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getBoolean(5)))
                }
            }
        }
    }

    /** When this person last had the app open; null forgets it. */
    fun setLastSeen(userId: UUID, at: Long?) = db.tx { c ->
        c.prepareStatement("UPDATE users SET last_seen = ? WHERE id = ?").use {
            if (at == null) it.setNull(1, java.sql.Types.TIMESTAMP_WITH_TIMEZONE) else it.setObject(1, java.time.OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), java.time.ZoneOffset.UTC))
            it.setObject(2, userId); it.executeUpdate()
        }
    }

    /** When each of these people last had the app open, for those of whom it is known. */
    fun lastSeen(userIds: Collection<UUID>): Map<UUID, Long> = if (userIds.isEmpty()) emptyMap() else db.tx { c ->
        c.prepareStatement("SELECT id, last_seen FROM users WHERE id = ANY (?) AND last_seen IS NOT NULL").use {
            it.setArray(1, c.createArrayOf("uuid", userIds.toTypedArray()))
            it.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getObject(1, UUID::class.java), rs.getObject(2, java.time.OffsetDateTime::class.java).toInstant().toEpochMilli()) } }
        }
    }

    fun exists(userId: UUID): Boolean = db.tx { c ->
        c.prepareStatement("SELECT 1 FROM users WHERE id = ?").use { it.setObject(1, userId); it.executeQuery().use { rs -> rs.next() } }
    }

    fun updateProfile(userId: UUID, p: ProfileUpdate) = db.tx { c ->
        c.prepareStatement("UPDATE users SET display_name = ?, about = ? WHERE id = ?").use {
            it.setString(1, p.displayName); it.setString(2, p.about); it.setObject(3, userId); it.executeUpdate()
        }
    }

    fun setAvatar(userId: UUID, bytes: ByteArray) = db.tx { c ->
        c.prepareStatement("UPDATE users SET avatar = ?, avatar_version = avatar_version + 1 WHERE id = ?").use {
            it.setBytes(1, bytes); it.setObject(2, userId); it.executeUpdate()
        }
    }

    fun avatar(userId: UUID): ByteArray? = db.tx { c ->
        c.prepareStatement("SELECT avatar FROM users WHERE id = ?").use {
            it.setObject(1, userId)
            it.executeQuery().use { rs -> if (rs.next()) rs.getBytes(1) else null }
        }
    }

    /** Deletes the member; devices, keys and envelopes go with it. */
    fun remove(userId: UUID): Boolean = db.tx { c ->
        c.prepareStatement("DELETE FROM users WHERE id = ?").use { it.setObject(1, userId); it.executeUpdate() == 1 }
    }

    private fun hash(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
}
