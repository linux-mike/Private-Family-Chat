package app.familychat.server.repo

import app.familychat.server.Db
import java.util.UUID

/** Who has blocked whom. */
class Blocks(private val db: Db) {
    /**
     * [blocked] becomes the whole list of [userId]; people the server does not know, and [userId] themselves, are
     * left out. Returns what is kept.
     */
    fun replace(userId: UUID, blocked: Set<UUID>): Set<UUID> = db.tx { c ->
        c.prepareStatement("DELETE FROM blocks WHERE user_id = ?").use { it.setObject(1, userId); it.executeUpdate() }
        val wanted = blocked - userId
        if (wanted.isEmpty()) return@tx emptySet()
        c.prepareStatement("INSERT INTO blocks (user_id, blocked_id) SELECT ?, id FROM users WHERE id = ANY (?) RETURNING blocked_id").use {
            it.setObject(1, userId); it.setArray(2, c.createArrayOf("uuid", wanted.toTypedArray()))
            it.executeQuery().use { rs -> buildSet { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } }
        }
    }

    /** Everyone who has blocked someone, with whom. */
    fun all(): Map<UUID, Set<UUID>> = db.tx { c ->
        c.prepareStatement("SELECT user_id, blocked_id FROM blocks").use {
            it.executeQuery().use { rs ->
                val out = HashMap<UUID, MutableSet<UUID>>()
                while (rs.next()) out.getOrPut(rs.getObject(1, UUID::class.java)) { HashSet() }.add(rs.getObject(2, UUID::class.java))
                out
            }
        }
    }
}
