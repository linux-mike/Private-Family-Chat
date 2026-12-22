package app.familychat.server

import app.familychat.server.repo.Envelopes
import app.familychat.server.repo.Invites
import app.familychat.server.repo.Media
import app.familychat.server.repo.PreKeys
import app.familychat.server.repo.Registration
import app.familychat.server.repo.Users
import app.familychat.server.ws.Hub

/** Everything the routes need, wired once. */
class Deps(val db: Db, val config: Config, val registerLimitPerHour: Int = 10) {
    val users = Users(db)
    val invites = Invites(db, config)
    val preKeys = PreKeys(db)
    val envelopes = Envelopes(db)
    val registration = Registration(db, users, invites, preKeys)
    val media = Media(db, java.io.File(config.mediaDir), config.maxMediaBytes, config.mediaQuotaBytes, config.mediaReserveBytes)
    val hub = Hub()
    val blocks = app.familychat.server.repo.Blocks(db)
    val presence = app.familychat.server.ws.PresenceBoard(hub, users, blocks)
    val appFiles = app.familychat.server.http.AppFiles(config.appDir)
    val registerLimiter = RateLimiter(registerLimitPerHour, 3_600_000)
    val callRooms = app.familychat.server.ws.CallRooms()
    /** A phone in a room says so twice a minute; this leaves room for a few rooms and looks, and stops a flood. */
    val callRoomLimiter = RateLimiter(120, 60_000)
}

/** Sliding-window limiter, in memory. */
class RateLimiter(private val max: Int, private val windowMs: Long, private val now: () -> Long = System::currentTimeMillis) {
    private val hits = HashMap<String, ArrayDeque<Long>>()

    @Synchronized fun allow(key: String): Boolean {
        val t = now()
        if (hits.size > 10_000) hits.entries.removeIf { it.value.isEmpty() || it.value.last() < t - windowMs }
        val q = hits.getOrPut(key) { ArrayDeque() }
        while (q.isNotEmpty() && q.first() < t - windowMs) q.removeFirst()
        if (q.size >= max) return false
        q.addLast(t)
        return true
    }
}
