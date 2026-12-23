package app.familychat.server

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.EnvelopeType
import app.familychat.protocol.InviteKind
import app.familychat.protocol.ProfileUpdate
import app.familychat.protocol.RegisterRequest
import app.familychat.server.repo.AuthedDevice
import app.familychat.server.repo.Envelopes
import app.familychat.server.repo.Invites
import app.familychat.server.repo.PreKeys
import app.familychat.server.repo.Registration
import app.familychat.server.repo.Users
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RepoTest {
    private lateinit var db: Db
    private lateinit var users: Users
    private lateinit var invites: Invites
    private lateinit var preKeys: PreKeys
    private lateinit var envelopes: Envelopes
    private lateinit var registration: Registration

    @BeforeEach fun setUp() {
        db = TestDb.fresh()
        val cfg = TestDb.config()
        users = Users(db); invites = Invites(db, cfg); preKeys = PreKeys(db); envelopes = Envelopes(db)
        registration = Registration(db, users, invites, preKeys)
    }

    @AfterEach fun tearDown() = db.close()

    private fun join(name: String, kind: InviteKind = InviteKind.MEMBER, oneTime: Int = 3) =
        registration.register(RegisterRequest(invites.create(kind, null).code, name, fakeKeys(oneTime)))!!

    private fun dev(r: app.familychat.server.repo.Registered) = AuthedDevice(r.userId, r.deviceId, r.isAdmin)

    @Test fun `migration is a no-op the second time`() {
        fun versions() = db.tx { c -> c.createStatement().executeQuery("select count(*) from schema_version").run { next(); getInt(1) } }
        val before = versions()
        Migrations.run(db)
        assertEquals(before, versions())
    }

    @Test fun `a server from before media existed upgrades and keeps its members`() {
        val anna = join("Anna")
        // Put the database back to how the first release left it.
        db.tx { c -> c.createStatement().use { it.execute("DROP TABLE blocks"); it.execute("DROP TABLE media_uploads"); it.execute("DROP TABLE media_done"); it.execute("DROP TABLE media"); it.execute("ALTER TABLE users DROP COLUMN last_seen"); it.execute("DELETE FROM schema_version WHERE version >= 2") } }
        Migrations.run(db)
        assertEquals(anna.userId, users.byToken(anna.token)?.userId)
        assertEquals(0, db.tx { c -> c.createStatement().executeQuery("select count(*) from media").run { next(); getInt(1) } })
        assertEquals(0, db.tx { c -> c.createStatement().executeQuery("select count(*) from media_done").run { next(); getInt(1) } })
        assertEquals(0, db.tx { c -> c.createStatement().executeQuery("select count(*) from media_uploads").run { next(); getInt(1) } })
        assertEquals(7, db.tx { c -> c.createStatement().executeQuery("select max(version) from schema_version").run { next(); getInt(1) } })
        assertEquals(0, db.tx { c -> c.createStatement().executeQuery("select count(*) from media where expires_at is not null").run { next(); getInt(1) } })
        // and the newest column is there, empty
        assertEquals(emptyMap(), users.lastSeen(listOf(anna.userId)))
        assertEquals(emptyMap(), app.familychat.server.repo.Blocks(db).all())
    }

    @Test fun `registering with a valid invite creates a member who can authenticate`() {
        val r = join("Anna")
        assertEquals(1, r.deviceId)
        assertFalse(r.isAdmin)
        val authed = users.byToken(r.token)
        assertEquals(r.userId, authed?.userId)
        assertNull(users.byToken("not-a-token"))
        assertEquals(listOf("Anna"), users.members().map { it.displayName })
    }

    @Test fun `admin setup invite makes an admin`() {
        assertTrue(join("Mike", InviteKind.ADMIN_SETUP).isAdmin)
    }

    @Test fun `invite code works without dashes and in lower case`() {
        val code = invites.create(InviteKind.MEMBER, null).code
        assertTrue(Regex("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}").matches(code), code)
        assertTrue(invites.info(code.replace("-", "").lowercase()).valid)
        assertNotNull(registration.register(RegisterRequest(code.lowercase(), "A", fakeKeys())))
    }

    @Test fun `used invite cannot be used again`() {
        val code = invites.create(InviteKind.MEMBER, null).code
        assertNotNull(registration.register(RegisterRequest(code, "A", fakeKeys())))
        assertNull(registration.register(RegisterRequest(code, "B", fakeKeys())))
        assertFalse(invites.info(code).valid)
        assertEquals(1, users.members().size)
    }

    @Test fun `expired invite is invalid`() {
        val code = invites.create(InviteKind.MEMBER, null).code
        db.tx { c -> c.createStatement().executeUpdate("update invites set expires_at = now() - interval '1 minute'") }
        assertFalse(invites.info(code).valid)
        assertNull(registration.register(RegisterRequest(code, "A", fakeKeys())))
        assertEquals(0, users.members().size)
    }

    @Test fun `unknown invite is invalid`() {
        assertFalse(invites.info("AAAA-BBBB-CCCC").valid)
        assertNull(registration.register(RegisterRequest("AAAA-BBBB-CCCC", "A", fakeKeys())))
    }

    @Test fun `two simultaneous registrations with one invite yield exactly one account`() {
        repeat(5) {
            val code = invites.create(InviteKind.MEMBER, null).code
            val before = users.members().size
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(4)
            val results = (1..4).map { i ->
                pool.submit<Boolean> { start.await(); registration.register(RegisterRequest(code, "R$i", fakeKeys())) != null }
            }
            start.countDown()
            assertEquals(1, results.count { it.get(20, TimeUnit.SECONDS) })
            pool.shutdown()
            assertEquals(before + 1, users.members().size)
        }
    }

    @Test fun `bundles hand out distinct one-time prekeys then fall back to last resort`() {
        val keys = fakeKeys(2)
        val r = registration.register(RegisterRequest(invites.create(InviteKind.MEMBER, null).code, "A", keys))!!
        val b1 = preKeys.takeBundle(r.userId, 1)!!
        val b2 = preKeys.takeBundle(r.userId, 1)!!
        assertEquals(keys.identityKey, b1.identityKey)
        assertEquals(keys.signedPreKey, b1.signedPreKey)
        assertEquals(setOf(1, 2), setOf(b1.oneTimePreKey!!.id, b2.oneTimePreKey!!.id))
        assertEquals(setOf(2, 3), setOf(b1.kyberPreKey.id, b2.kyberPreKey.id))
        assertEquals(keys.oneTimePreKeys.first { it.id == b1.oneTimePreKey!!.id }, b1.oneTimePreKey)
        val b3 = preKeys.takeBundle(r.userId, 1)!!
        assertNull(b3.oneTimePreKey)
        assertEquals(keys.lastResortKyberPreKey, b3.kyberPreKey)
        assertEquals(keys.lastResortKyberPreKey, preKeys.takeBundle(r.userId, 1)!!.kyberPreKey)
    }

    @Test fun `bundle for unknown device is null`() {
        assertNull(preKeys.takeBundle(java.util.UUID.randomUUID(), 1))
        assertNull(preKeys.takeBundle(join("A").userId, 2))
    }

    @Test fun `replenish adds keys and count reports them`() {
        val r = join("A", oneTime = 2)
        assertEquals(2, preKeys.count(r.userId, 1).oneTime)
        val more = fakeKeys(5)
        preKeys.replenish(r.userId, 1, app.familychat.protocol.ReplenishRequest(
            more.oneTimePreKeys.map { it.copy(id = it.id + 100) }, more.oneTimeKyberPreKeys.map { it.copy(id = it.id + 100) }))
        val c = preKeys.count(r.userId, 1)
        assertEquals(7, c.oneTime); assertEquals(7, c.oneTimeKyber)
    }

    private fun send(id: String, to: app.familychat.server.repo.Registered, body: String = "AAEC") =
        ClientFrame.Send(id, to.userId.toString(), to.deviceId, EnvelopeType.WHISPER, body)

    @Test fun `storing the same client message twice keeps one envelope`() {
        val a = join("A"); val b = join("B")
        val s1 = envelopes.store(dev(a), send("m1", b))!!
        val s2 = envelopes.store(dev(a), send("m1", b))!!
        assertEquals(s1.serverMsgId, s2.serverMsgId)
        assertTrue(s1.isNew); assertFalse(s2.isNew)
        assertEquals(1, envelopes.pending(b.userId, 1).size)
    }

    @Test fun `pending is ordered and carries sender and ciphertext`() {
        val a = join("A"); val b = join("B")
        val ids = (1..5).map { envelopes.store(dev(a), send("m$it", b, rnd(10 + it)))!!.serverMsgId }
        val p = envelopes.pending(b.userId, 1)
        assertEquals(ids, p.map { it.serverMsgId })
        assertEquals(a.userId.toString(), p[0].fromUserId)
        assertEquals(EnvelopeType.WHISPER, p[0].type)
        assertTrue(p[0].serverTimestamp > 1_700_000_000_000)
        assertEquals(ids.drop(2), envelopes.pending(b.userId, 1, afterId = ids[1]).map { it.serverMsgId })
    }

    @Test fun `ack deletes only for the owning device`() {
        val a = join("A"); val b = join("B")
        val id = envelopes.store(dev(a), send("m1", b))!!.serverMsgId
        envelopes.ack(a.userId, 1, id)
        assertEquals(1, envelopes.pending(b.userId, 1).size)
        envelopes.ack(b.userId, 1, id)
        assertEquals(0, envelopes.pending(b.userId, 1).size)
    }

    @Test fun `storing for an unknown recipient returns null`() {
        val a = join("A")
        assertNull(envelopes.store(dev(a), ClientFrame.Send("m", java.util.UUID.randomUUID().toString(), 1, EnvelopeType.WHISPER, "AAEC")))
        assertNull(envelopes.store(dev(a), ClientFrame.Send("m", "not-a-uuid", 1, EnvelopeType.WHISPER, "AAEC")))
    }

    @Test fun `removing a member leaves no trace and invalidates the token`() {
        val a = join("A"); val b = join("B")
        envelopes.store(dev(a), send("m1", b)); envelopes.store(dev(b), send("m2", a))
        assertTrue(users.remove(b.userId))
        assertFalse(users.remove(b.userId))
        assertNull(users.byToken(b.token))
        assertNull(preKeys.takeBundle(b.userId, 1))
        assertEquals(0, envelopes.pending(a.userId, 1).size)
        for (t in listOf("devices", "signed_prekeys", "kyber_prekeys", "one_time_prekeys", "envelopes")) {
            val col = if (t == "envelopes") "to_user" else "user_id"
            assertEquals(0, db.tx { c -> c.prepareStatement("select count(*) from $t where $col = ?").run { setObject(1, b.userId); executeQuery().run { next(); getInt(1) } } }, t)
        }
        assertNull(envelopes.store(dev(a), send("m3", b)))
    }

    @Test fun `purge deletes only old envelopes`() {
        val a = join("A"); val b = join("B")
        val old = envelopes.store(dev(a), send("old", b))!!.serverMsgId
        envelopes.store(dev(a), send("new", b))
        db.tx { c -> c.createStatement().executeUpdate("update envelopes set created_at = now() - interval '31 days' where id = $old") }
        assertEquals(1, envelopes.purgeOlderThan(30))
        assertEquals(1, envelopes.pending(b.userId, 1).size)
    }

    @Test fun `profile and avatar updates are visible to members`() {
        val a = join("A")
        users.updateProfile(a.userId, ProfileUpdate("Anna", "hello"))
        assertNull(users.avatar(a.userId))
        users.setAvatar(a.userId, byteArrayOf(1, 2, 3))
        val m = users.members().single()
        assertEquals("Anna", m.displayName); assertEquals("hello", m.about); assertEquals(1, m.avatarVersion)
        assertEquals(listOf<Byte>(1, 2, 3), users.avatar(a.userId)!!.toList())
        users.setAvatar(a.userId, byteArrayOf(9))
        assertNotEquals(1, users.members().single().avatarVersion)
    }

    @Test fun `tokens are stored only as hashes`() {
        val a = join("A")
        val raw = db.tx { c -> c.createStatement().executeQuery("select token_hash from devices").run { next(); getBytes(1) } }
        assertEquals(32, raw.size)
        assertFalse(String(raw, Charsets.ISO_8859_1).contains(a.token))
    }

    // Ids are handed out at insert time but a row only shows up at commit. If a later id could commit first, a phone that is
    // reading its backlog would move past the earlier one and not get it until its next reconnect.
    @Test fun `a later envelope never becomes visible before an earlier one for the same recipient`() {
        val a = join("A"); val b = join("B"); val c = join("C")
        val pool = Executors.newFixedThreadPool(2)
        val cfg = TestDb.config()
        try {
            java.sql.DriverManager.getConnection(cfg.dbUrl, cfg.dbUser, cfg.dbPassword).use { blocker ->
                blocker.autoCommit = false
                // Hold A's user row: A's insert gets its id, then waits on the foreign-key check until we let go.
                blocker.prepareStatement("SELECT 1 FROM users WHERE id = ? FOR UPDATE").use { it.setObject(1, a.userId); it.executeQuery().close() }
                val slow = pool.submit<app.familychat.server.repo.Stored?> { envelopes.store(dev(a), send("slow", b)) }
                Thread.sleep(400)
                val fast = pool.submit<app.familychat.server.repo.Stored?> { envelopes.store(dev(c), send("fast", b)) }
                Thread.sleep(600)
                assertFalse(slow.isDone, "test setup: A's insert should be waiting")
                assertTrue(envelopes.pending(b.userId, b.deviceId).isEmpty(), "the later envelope became visible while the earlier one was still uncommitted")
                blocker.rollback()
                val first = slow.get(5, TimeUnit.SECONDS)!!; val second = fast.get(5, TimeUnit.SECONDS)!!
                assertTrue(first.serverMsgId < second.serverMsgId)
                assertEquals(listOf(first.serverMsgId, second.serverMsgId), envelopes.pending(b.userId, b.deviceId).map { it.serverMsgId })
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
