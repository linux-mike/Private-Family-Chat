package app.familychat.server.repo

import app.familychat.protocol.InviteKind
import app.familychat.protocol.RegisterRequest
import app.familychat.server.Db

class Registration(private val db: Db, private val users: Users, private val invites: Invites, private val preKeys: PreKeys) {
    /** Claims the invite and creates the account in one transaction; null if the invite is not usable. */
    fun register(req: RegisterRequest): Registered? = db.tx { c ->
        val kind = invites.consume(c, req.inviteCode) ?: return@tx null
        val registered = users.create(c, req.displayName, kind == InviteKind.ADMIN_SETUP, req.keys)
        preKeys.store(c, registered.userId, registered.deviceId, req.keys)
        invites.markUsedBy(c, req.inviteCode, registered.userId)
        registered
    }
}
