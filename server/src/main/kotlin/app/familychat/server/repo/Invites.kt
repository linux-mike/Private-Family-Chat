package app.familychat.server.repo

import app.familychat.protocol.CreatedInvite
import app.familychat.protocol.InviteInfo
import app.familychat.protocol.InviteKind
import app.familychat.server.Config
import app.familychat.server.Db
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class Invites(private val db: Db, private val config: Config) {
    private val random = SecureRandom()

    fun create(kind: InviteKind, createdBy: UUID?): CreatedInvite {
        val code = (1..12).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        val expires = Instant.now().plus(config.inviteTtlDays.toLong(), ChronoUnit.DAYS)
        db.tx { c ->
            c.prepareStatement("INSERT INTO invites (code, kind, created_by, expires_at) VALUES (?, ?, ?, ?)").use {
                it.setString(1, code); it.setString(2, kind.name); it.setObject(3, createdBy); it.setTimestamp(4, Timestamp.from(expires))
                it.executeUpdate()
            }
        }
        val shown = display(code)
        return CreatedInvite(shown, "${config.publicUrl}/i/$shown", expires.toEpochMilli())
    }

    fun info(code: String): InviteInfo = db.tx { c ->
        c.prepareStatement("SELECT kind FROM invites WHERE code = ? AND used_at IS NULL AND expires_at > now()").use {
            it.setString(1, normalize(code))
            it.executeQuery().use { rs -> if (rs.next()) InviteInfo(true, InviteKind.valueOf(rs.getString(1))) else InviteInfo(false) }
        }
    }

    fun open(): List<CreatedInvite> = db.tx { c ->
        c.prepareStatement("SELECT code, expires_at FROM invites WHERE used_at IS NULL AND expires_at > now() AND kind = 'MEMBER' ORDER BY created_at DESC").use {
            it.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        val shown = display(rs.getString(1))
                        add(CreatedInvite(shown, "${config.publicUrl}/i/$shown", rs.getTimestamp(2).time))
                    }
                }
            }
        }
    }

    /** Atomically claims the invite inside the caller's transaction; null if it is unknown, used or expired. */
    fun consume(c: Connection, code: String): InviteKind? =
        c.prepareStatement("UPDATE invites SET used_at = now() WHERE code = ? AND used_at IS NULL AND expires_at > now() RETURNING kind").use {
            it.setString(1, normalize(code))
            it.executeQuery().use { rs -> if (rs.next()) InviteKind.valueOf(rs.getString(1)) else null }
        }

    fun markUsedBy(c: Connection, code: String, userId: UUID) {
        c.prepareStatement("UPDATE invites SET used_by = ? WHERE code = ?").use {
            it.setObject(1, userId); it.setString(2, normalize(code)); it.executeUpdate()
        }
    }

    companion object {
        /** No 0/O, 1/I/L: unambiguous when read aloud or typed. */
        const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        fun normalize(code: String): String = code.uppercase().filter { it in ALPHABET }
        fun display(code: String): String = normalize(code).chunked(4).joinToString("-")
    }
}
