package app.familychat.android

import app.familychat.android.data.ContactStore
import app.familychat.android.data.RoomMessageStore
import app.familychat.protocol.Member
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContactStoreTest {
    private val t = TestDb()
    private val db = t.open()
    private val contacts = ContactStore(db)

    @After
    fun tearDown() {
        db.close()
        t.delete()
    }

    private fun member(id: String, name: String, admin: Boolean = false, avatar: Int = 0) = Member(id, name, "about $name", avatar, admin)

    @Test
    fun replaceAllStoresMembersExceptSelf_sortedByNameIgnoringCase() = runBlocking {
        contacts.replaceAll(
            listOf(member("me-id", "Me"), member("c", "carol"), member("b", "Bob", admin = true, avatar = 2), member("a", "anna"), member("d", "Ärmel")),
            selfUserId = "me-id",
        )
        val list = contacts.contacts().first()
        assertEquals(listOf("anna", "Bob", "carol", "Ärmel"), list.map { it.displayName })
        assertNull(contacts.get("me-id"))
        val bob = contacts.get("b")!!
        assertEquals("about Bob", bob.about)
        assertEquals(2, bob.avatarVersion)
        assertTrue(bob.isAdmin)
        assertFalse(bob.removed)
        assertEquals(bob, contacts.contact("b").first())
        assertNull(contacts.contact("zzz").first())
    }

    @Test
    fun replaceAllUpdatesChangedMembers() = runBlocking {
        contacts.replaceAll(listOf(member("b", "Bob")), "me-id")
        contacts.replaceAll(listOf(member("b", "Robert", admin = true, avatar = 5)), "me-id")
        val bob = contacts.get("b")!!
        assertEquals("Robert", bob.displayName)
        assertEquals(5, bob.avatarVersion)
        assertTrue(bob.isAdmin)
        assertEquals(1, contacts.contacts().first().size)
    }

    @Test
    fun formerMembersWithMessagesAreKeptAsRemoved_othersAreDeleted() = runBlocking {
        contacts.replaceAll(listOf(member("b", "Bob"), member("c", "Carol"), member("d", "Dave")), "me-id")
        RoomMessageStore(db).insert(msg("m1", peer = "b"))

        contacts.replaceAll(listOf(member("d", "Dave")), "me-id")

        assertEquals(listOf("Dave"), contacts.contacts().first().map { it.displayName })
        val bob = contacts.get("b")!!
        assertTrue(bob.removed)
        assertEquals("Bob", bob.displayName)
        assertNull(contacts.get("c"))

        // still removed after another refresh, and back to normal if re-added
        contacts.replaceAll(listOf(member("d", "Dave")), "me-id")
        assertTrue(contacts.get("b")!!.removed)
        contacts.replaceAll(listOf(member("d", "Dave"), member("b", "Bob again")), "me-id")
        assertFalse(contacts.get("b")!!.removed)
        assertEquals(listOf("Bob again", "Dave"), contacts.contacts().first().map { it.displayName })
    }
}
