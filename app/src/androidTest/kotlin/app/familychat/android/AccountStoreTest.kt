package app.familychat.android

import app.familychat.android.data.AccountStore
import app.familychat.android.data.ContactStore
import app.familychat.android.data.RoomMessageStore
import app.familychat.android.data.RoomSignalStore
import app.familychat.core.crypto.KeyMaterial
import app.familychat.protocol.Member
import app.familychat.protocol.ReceiptKind
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountStoreTest {
    private val t = TestDb()
    private var db = t.open()

    @After
    fun tearDown() {
        db.close()
        t.delete()
    }

    @Test
    fun saveGetFlowAndProfileUpdate() = runBlocking {
        val store = AccountStore(db)
        assertNull(store.get())
        assertNull(store.flow().first())
        val a = account()
        store.save(a)
        val got = store.get()!!
        assertEquals("me-id", got.userId)
        assertEquals(1, got.deviceId)
        assertEquals("token-1", got.token)
        assertTrue(got.isAdmin)
        assertEquals(4711, got.registrationId)
        assertContentEquals(a.identityKeyPair, got.identityKeyPair)
        assertEquals(a, got)

        store.updateProfile("New Name", "new about")
        val updated = store.flow().first()!!
        assertEquals("New Name", updated.displayName)
        assertEquals("new about", updated.about)
        assertEquals("token-1", updated.token)

        // saving again replaces the single row
        store.save(got.copy(token = "token-2"))
        assertEquals("token-2", store.get()!!.token)
    }

    @Test
    fun reservePreKeyIdsStartsAt102AndAdvances() = runBlocking {
        val store = AccountStore(db)
        assertFailsWith<IllegalStateException> { store.reservePreKeyIds(100) }
        store.save(account())
        assertEquals(102, store.reservePreKeyIds(100))
        assertEquals(202, store.reservePreKeyIds(100))
        assertEquals(302, store.get()!!.nextPreKeyId)
        // a profile update does not reset the counter
        store.updateProfile("x", "y")
        assertEquals(302, store.reservePreKeyIds(1))
    }

    @Test
    fun concurrentReservationsNeverOverlap() = runBlocking {
        val store = AccountStore(db)
        store.save(account())
        val starts = (1..20).map { async(Dispatchers.Default) { store.reservePreKeyIds(10) } }.awaitAll()
        assertEquals((0 until 20).map { 102 + it * 10 }, starts.sorted())
    }

    @Test
    fun cachedTokenFollowsLoadSaveAndClear() = runBlocking {
        val store = AccountStore(db)
        assertNull(store.cachedToken())
        store.load()
        assertNull(store.cachedToken())
        store.save(account(token = "t1"))
        assertEquals("t1", store.cachedToken())
        store.save(store.get()!!.copy(token = "t2"))
        assertEquals("t2", store.cachedToken())

        // a new instance (app restart) knows nothing until load()
        db.close()
        db = t.open()
        val restarted = AccountStore(db)
        assertNull(restarted.cachedToken())
        restarted.load()
        assertEquals("t2", restarted.cachedToken())

        // readable from any thread without suspending
        var fromThread: String? = null
        Thread { fromThread = restarted.cachedToken() }.apply { start(); join() }
        assertEquals("t2", fromThread)

        restarted.clearEverything()
        assertNull(restarted.cachedToken())
    }

    @Test
    fun clearEverythingEmptiesEveryTable() = runBlocking {
        val signal = RoomSignalStore.createPending(db)
        KeyMaterial.generateInitial(signal, oneTimeCount = 3)
        val accounts = AccountStore(db)
        accounts.save(account(identity = signal.identityKeyPair, registrationId = signal.localRegistrationId))
        val bob = SignalProtocolAddress("bob-id", 1)
        signal.saveIdentity(bob, IdentityKeyPair.generate().publicKey)
        signal.markKyberPreKeyUsed(1, 1, IdentityKeyPair.generate().publicKey.publicKey)
        ContactStore(db).replaceAll(listOf(Member("bob-id", "Bob", "", 0, false)), "me-id")
        val messages = RoomMessageStore(db)
        messages.insert(msg("m1"))
        messages.enqueueReceipt("bob-id", ReceiptKind.DELIVERED, listOf("m1"))

        val tables = userTables()
        assertTrue(tables.size >= 11, "expected all tables, got $tables")
        val before = tables.associateWith { count(it) }
        // every table except sessions / sender keys has a row by now
        assertTrue(before.count { it.value > 0 } >= 9, "test should fill the tables first: $before")

        accounts.clearEverything()

        for (table in userTables()) assertEquals(0, count(table), "rows left in $table")
        assertNull(accounts.get())
        assertNull(accounts.cachedToken())
        assertEquals(emptyList(), messages.chats().first())
        assertFailsWith<IllegalStateException> { RoomSignalStore(db).identityKeyPair }

        // and the database is usable for a fresh start
        val again = RoomSignalStore.createPending(db)
        KeyMaterial.generateInitial(again, oneTimeCount = 1)
        accounts.save(account(token = "fresh", identity = again.identityKeyPair, registrationId = again.localRegistrationId))
        assertEquals("fresh", accounts.cachedToken())
        assertEquals(102, accounts.reservePreKeyIds(100))
    }

    private fun userTables(): List<String> {
        val out = ArrayList<String>()
        db.openHelper.readableDatabase.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%' AND name NOT LIKE 'room_%'",
        ).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }

    private fun count(table: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM `$table`").use { c -> c.moveToFirst(); c.getInt(0) }
}
