package app.familychat.android

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import app.familychat.android.data.ContactStore
import app.familychat.android.data.RoomMessageStore
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.protocol.AttachmentKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The database layout of the first release, exactly as Room created it on phones that are in use. */
private val V1_SCHEMA = listOf(
    "CREATE TABLE IF NOT EXISTS `account` (`userId` TEXT NOT NULL, `deviceId` INTEGER NOT NULL, `token` TEXT NOT NULL, `isAdmin` INTEGER NOT NULL, `displayName` TEXT NOT NULL, `about` TEXT NOT NULL, `registrationId` INTEGER NOT NULL, `identityKeyPair` BLOB NOT NULL, `nextPreKeyId` INTEGER NOT NULL, `id` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `contacts` (`userId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `about` TEXT NOT NULL, `avatarVersion` INTEGER NOT NULL, `isAdmin` INTEGER NOT NULL, `removed` INTEGER NOT NULL, PRIMARY KEY(`userId`))",
    "CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `peerUserId` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, `body` TEXT NOT NULL, `sentAt` INTEGER NOT NULL, `serverTimestamp` INTEGER, `status` TEXT NOT NULL, `kind` TEXT NOT NULL, `localOrder` INTEGER NOT NULL, PRIMARY KEY(`peerUserId`, `outgoing`, `id`))",
    "CREATE INDEX IF NOT EXISTS `index_messages_peerUserId_sentAt` ON `messages` (`peerUserId`, `sentAt`)",
    "CREATE INDEX IF NOT EXISTS `index_messages_peerUserId_localOrder` ON `messages` (`peerUserId`, `localOrder`)",
    "CREATE INDEX IF NOT EXISTS `index_messages_localOrder` ON `messages` (`localOrder`)",
    "CREATE TABLE IF NOT EXISTS `receipts` (`id` TEXT NOT NULL, `peerUserId` TEXT NOT NULL, `kind` TEXT NOT NULL, `messageIds` TEXT NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `sessions` (`name` TEXT NOT NULL, `deviceId` INTEGER NOT NULL, `record` BLOB NOT NULL, PRIMARY KEY(`name`, `deviceId`))",
    "CREATE TABLE IF NOT EXISTS `prekeys` (`id` INTEGER NOT NULL, `record` BLOB NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `signed_prekeys` (`id` INTEGER NOT NULL, `record` BLOB NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `kyber_prekeys` (`id` INTEGER NOT NULL, `record` BLOB NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `kyber_base_keys` (`kyberPreKeyId` INTEGER NOT NULL, `signedPreKeyId` INTEGER NOT NULL, `baseKey` TEXT NOT NULL, PRIMARY KEY(`kyberPreKeyId`, `signedPreKeyId`, `baseKey`))",
    "CREATE TABLE IF NOT EXISTS `identities` (`name` TEXT NOT NULL, `deviceId` INTEGER NOT NULL, `identityKey` BLOB NOT NULL, PRIMARY KEY(`name`, `deviceId`))",
    "CREATE TABLE IF NOT EXISTS `sender_keys` (`name` TEXT NOT NULL, `deviceId` INTEGER NOT NULL, `distributionId` TEXT NOT NULL, `record` BLOB NOT NULL, PRIMARY KEY(`name`, `deviceId`, `distributionId`))",
    "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
    "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'f8877d727ff7377cedca0ea338c33a2c')",
)

class MigrationTest {
    private val t = TestDb()

    @After fun tearDown() { t.delete() }

    /** Creates the encrypted database as the first release did and lets [fill] put rows into it. */
    private fun createVersion1(fill: (SupportSQLiteDatabase) -> Unit) {
        System.loadLibrary("sqlcipher")
        val config = SupportSQLiteOpenHelper.Configuration.builder(ctx()).name(t.name)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) = V1_SCHEMA.forEach { db.execSQL(it) }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        val helper = SupportOpenHelperFactory(t.key.copyOf(), null, false).create(config)
        fill(helper.writableDatabase)
        helper.close()
    }

    @Test
    fun aPhoneFromTheFirstReleaseKeepsItsChatsAndCanStoreFiles() = runBlocking {
        createVersion1 { db ->
            db.execSQL("INSERT INTO account VALUES ('me-id', 1, 'token-1', 1, 'Mike', 'hello', 77, x'0102030405', 302, 0)")
            db.execSQL("INSERT INTO contacts VALUES ('bob-id', 'Bob', 'about bob', 3, 0, 0)")
            db.execSQL("INSERT INTO messages VALUES ('m1', 'bob-id', 0, 'hello from bob', 1000, 1001, 'RECEIVED', 'TEXT', 1)")
            db.execSQL("INSERT INTO messages VALUES ('m2', 'bob-id', 1, 'hello bob 😀', 2000, NULL, 'READ', 'TEXT', 2)")
            db.execSQL("INSERT INTO messages VALUES ('n1', 'bob-id', 0, '', 3000, 3000, 'RECEIVED_READ', 'SECURITY_CODE_CHANGED', 3)")
            db.execSQL("INSERT INTO receipts VALUES ('r1', 'bob-id', 'READ', '[\"m1\"]')")
            db.execSQL("INSERT INTO sessions VALUES ('bob-id', 1, x'0a0b0c')")
            db.execSQL("INSERT INTO identities VALUES ('bob-id', 1, x'05aa')")
        }

        val db = t.open()   // the current app: must upgrade, not start over
        try {
            val store = RoomMessageStore(db)
            val chat = store.messages("bob-id").first()
            assertEquals(listOf("m1", "m2", "n1"), chat.map { it.id })
            assertEquals(listOf("hello from bob", "hello bob 😀", ""), chat.map { it.body })
            assertEquals(listOf(MsgStatus.RECEIVED, MsgStatus.READ, MsgStatus.RECEIVED_READ), chat.map { it.status })
            assertEquals(MsgKind.SECURITY_CODE_CHANGED, chat[2].kind)
            assertEquals(1001L, chat[0].serverTimestamp); assertNull(chat[1].serverTimestamp)
            assertTrue(chat.all { it.attachment == null })

            val account = assertNotNull(db.accountDao().get())
            assertEquals("me-id", account.userId); assertEquals("token-1", account.token); assertEquals(302, account.nextPreKeyId)
            assertEquals(listOf("Bob"), ContactStore(db).contacts().first().map { it.displayName })
            assertEquals(listOf("r1"), store.pendingReceipts().map { it.id })
            assertEquals(1, db.query("SELECT count(*) FROM sessions", null).use { it.moveToFirst(); it.getInt(0) })
            assertEquals(1, db.query("SELECT count(*) FROM identities", null).use { it.moveToFirst(); it.getInt(0) })

            // and the upgraded database takes the new kind of message, after the old ones
            val photo = msg("m3").copy(attachment = MessageAttachment(AttachmentKind.IMAGE, "image/jpeg", size = 10))
            assertTrue(store.insert(photo))
            assertEquals(listOf("m1", "m2", "n1", "m3"), store.messages("bob-id").first().map { it.id })
            assertEquals(2, store.chats().first().single().unreadCount)   // m1 and m3 are unread
            // and groups (schema version 3)
            val groups = app.familychat.android.data.RoomGroupStore(db)
            val g = app.familychat.core.msg.Group("gid", "Family", members = listOf(app.familychat.core.msg.GroupMember("me-id", true)), revision = 1, lastEditor = "me-id", createdAt = 1)
            groups.save(g)
            assertTrue(store.insert(msg("g1", peer = g.chatId).copy(senderUserId = "bob-id")))
            store.addDeliveries("m2", listOf("bob-id"))
            assertEquals(listOf(g.chatId, "bob-id"), store.chats().first().map { it.peerUserId })
            assertNull(store.messages("bob-id").first().first().senderUserId)
            // and what can happen to a message afterwards (schema version 5): old messages have none of it, and can take it
            val old = store.message("bob-id", false, "m1")!!
            assertTrue(!old.forwarded && !old.deleted && !old.starred && old.editedAt == null && old.replyTo == null && old.reactions.isEmpty())
            assertTrue(store.update("bob-id", false, "m1") { it.copy(starred = true, reactions = mapOf("me-id" to "👍")) })
            assertEquals(mapOf("me-id" to "👍"), store.message("bob-id", false, "m1")!!.reactions)
            assertEquals(listOf("m1"), store.starred().first().map { it.id })
            // and statuses (schema version 16): none before, and it takes them
            val stories = app.familychat.android.data.RoomStoryStore(db)
            assertTrue(stories.all().isEmpty()); assertTrue(stories.mutedFlow().first().isEmpty())
            stories.put(app.familychat.core.story.Story("s1", "bob-id", false, "hello", 2, null, 5000))
            stories.mute("bob-id", true)
            assertEquals("hello", stories.story("s1")?.text); assertEquals(setOf("bob-id"), stories.mutedFlow().first())
            // and drafts, and the times a message was delivered and read (schema version 6): none for what came before
            assertEquals(emptyMap(), store.drafts().first())
            store.setDraft("bob-id", "not sent yet")
            assertEquals("not sent yet", store.draft("bob-id"))
            assertEquals(null to null, store.info("m2")!!.let { it.deliveredAt to it.readAt })
            assertEquals(listOf(null), store.info("m2")!!.members.map { it.deliveredAt })
            assertEquals(listOf("m2"), store.search("HELLO BOB").map { it.id })
            // and the preview of a web address (schema version 8): old messages have none, new ones can
            assertTrue(store.messages("bob-id").first().all { it.preview == null })
            assertTrue(store.insert(msg("m9", body = "https://example.org").copy(preview = app.familychat.protocol.LinkPreview("https://example.org", "Example"))))
            assertEquals("Example", store.message("bob-id", false, "m9")!!.preview!!.title)
            // and pins (schema version 9): nothing is pinned, anything can be
            assertEquals(emptyList(), store.pinned("bob-id"))
            assertTrue(store.update("bob-id", false, "m9") { it.copy(pinnedUntil = Long.MAX_VALUE, pinnedAt = 1) })
            assertEquals(listOf("m9"), store.pinned("bob-id").map { it.id })
            // and what is set for a chat, lists and blocked people (schema version 10): nothing is set, anything can be
            val prefs = app.familychat.android.data.ChatPrefsStore(db)
            assertEquals(app.familychat.core.chats.ChatPrefs(), prefs.of("bob-id"))
            assertTrue(prefs.pin(listOf("bob-id")))
            val list = prefs.createList("Family", listOf("bob-id"))
            assertEquals(mapOf("bob-id" to setOf(list)), prefs.memberships().first())
            prefs.block("bob-id"); assertEquals(setOf("bob-id"), prefs.blockedNow())
            // and places, contacts, polls and events (schema version 11): old messages carry none, new ones can
            assertTrue(store.messages("bob-id").first().all { it.share == null && it.answers.isEmpty() })
            assertTrue(store.insert(msg("m11").copy(share = app.familychat.protocol.Share(poll = app.familychat.protocol.Poll("q", listOf("a", "b"))))))
            assertTrue(store.update("bob-id", false, "m11") { it.copy(answers = mapOf("bob-id" to "1")) })
            assertEquals(mapOf("bob-id" to "1"), store.message("bob-id", false, "m11")!!.answers)
            assertEquals(listOf("a", "b"), store.message("bob-id", false, "m11")!!.share!!.poll!!.options)
            // and round video notes (schema version 12): old files are none, new ones can be
            assertTrue(store.messages("bob-id").first().none { it.attachment?.round == true })
            val note = app.familychat.core.msg.MessageAttachment(app.familychat.protocol.AttachmentKind.VIDEO, "video/mp4", size = 5, durationMs = 900, round = true)
            assertTrue(store.insert(msg("m12").copy(attachment = note)))
            assertEquals(note, store.message("bob-id", false, "m12")!!.attachment)
            // and messages set for a later time (schema version 7)
            val later = app.familychat.android.data.ScheduledStore(db)
            assertNull(later.next().first())
            val waiting = later.add("bob-id", "for tomorrow", 5_000_000)
            assertEquals(listOf(waiting), later.ofChat("bob-id").first())
        } finally {
            db.close()
        }
    }
}
