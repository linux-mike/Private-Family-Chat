package app.familychat.android

import app.familychat.android.data.RoomGroupStore
import app.familychat.android.data.RoomMessageStore
import app.familychat.core.msg.Delivery
import app.familychat.core.msg.Group
import app.familychat.core.msg.GroupMember
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.ReadMark
import app.familychat.protocol.ReceiptKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupStoreTest {
    private val t = TestDb()
    private val db = t.open()
    private val store = RoomMessageStore(db)
    private val groups = RoomGroupStore(db)
    private val family = Group("gid-1", "Family", "all of us", "AAAA", listOf(GroupMember("me-id", true, 1), GroupMember("bob-id", since = 1), GroupMember("carol-id", since = 3)), 3, "me-id", 1000, selfSince = 1)
    private val chat = family.chatId

    @After fun tearDown() { db.close(); t.delete() }

    @Test fun aGroupKeepsItsRulesAndOneWithoutAnyHasThoseOfBefore() = runBlocking {
        groups.save(family)
        assertEquals(app.familychat.protocol.GroupSettings(), groups.group("gid-1")!!.settings)   // its admins decide, as before there were rules
        val rules = app.familychat.protocol.GroupSettings(edit = "all", send = "admins", add = "all", approve = true, link = "abcdefghijklmnop1234")
        groups.save(family.copy(settings = rules))
        assertEquals(rules, groups.group("gid-1")!!.settings)
        assertEquals(rules, groups.groupFlow("gid-1").first()!!.settings)
        assertEquals(rules, groups.groupsFlow().first().single().settings)
    }

    @Test fun whoWaitsToBeLetInIsKeptOncePerPersonInTheOrderTheyAsked() = runBlocking {
        groups.save(family)
        groups.addRequest(app.familychat.core.msg.JoinRequest("gid-1", "zoe", 2000))
        groups.addRequest(app.familychat.core.msg.JoinRequest("gid-1", "yan", 1000))
        groups.addRequest(app.familychat.core.msg.JoinRequest("gid-1", "zoe", 3000))   // asked again: still the one request
        groups.addRequest(app.familychat.core.msg.JoinRequest("gid-2", "zoe", 500))
        assertEquals(listOf("yan" to 1000L, "zoe" to 2000L), groups.requests("gid-1").map { it.userId to it.at })
        assertEquals(listOf("yan", "zoe"), groups.requestsFlow("gid-1").first().map { it.userId })
        groups.dropRequest("gid-1", "yan")
        assertEquals(listOf("zoe"), groups.requests("gid-1").map { it.userId })
        assertEquals(listOf("zoe"), groups.requests("gid-2").map { it.userId })
    }

    @Test fun aGroupIsKeptWithItsMembersInOrder() = runBlocking {
        assertNull(groups.group("gid-1"))
        groups.save(family)
        assertEquals(family, groups.group("gid-1"))
        assertEquals(family, groups.groupFlow("gid-1").first())
        val smaller = family.copy(name = "Fam", photo = null, members = listOf(GroupMember("carol-id", true), GroupMember("me-id")), revision = 4, lastEditor = "carol-id")
        groups.save(smaller)
        assertEquals(smaller, groups.group("gid-1"))
        groups.save(Group("gid-0", "Older", members = listOf(GroupMember("me-id", true)), revision = 1, lastEditor = "me-id", createdAt = 5))
        assertEquals(listOf("Older", "Fam"), groups.groups().map { it.name })
    }

    @Test fun deliveriesOnlyMoveForward() = runBlocking {
        store.insert(msg("m1", peer = chat, outgoing = true))
        store.addDeliveries("m1", listOf("bob-id", "carol-id"))
        store.addDeliveries("m1", listOf("bob-id"))   // again: no second row, no reset
        assertEquals(setOf(Delivery("m1", "bob-id", MsgStatus.PENDING), Delivery("m1", "carol-id", MsgStatus.PENDING)), store.deliveries("m1").toSet())
        assertTrue(store.setDelivery("m1", "bob-id", MsgStatus.SENT))
        assertTrue(store.setDelivery("m1", "bob-id", MsgStatus.READ))
        assertFalse(store.setDelivery("m1", "bob-id", MsgStatus.DELIVERED), "ticks never go back")
        assertFalse(store.setDelivery("m1", "dave-id", MsgStatus.SENT), "no delivery for someone the message did not go to")
        assertTrue(store.setDelivery("m1", "carol-id", MsgStatus.FAILED))
        assertEquals(MsgStatus.READ, store.deliveries("m1").single { it.userId == "bob-id" }.status)
    }

    @Test fun whatAMemberHasNotConfirmedCanBeFoundAndDropped() = runBlocking {
        for (id in listOf("m1", "m2", "m3")) { store.insert(msg(id, peer = chat, outgoing = true)); store.addDeliveries(id, listOf("bob-id", "carol-id")) }
        store.insert(msg("other", peer = "g:gid-2", outgoing = true)); store.addDeliveries("other", listOf("bob-id"))
        store.setDelivery("m1", "bob-id", MsgStatus.SENT); store.setDelivery("m2", "bob-id", MsgStatus.SENT); store.setDelivery("m2", "bob-id", MsgStatus.READ)
        store.setDelivery("other", "bob-id", MsgStatus.SENT)
        assertEquals(listOf("m1", "other"), store.sentUnconfirmedTo("bob-id").map { it.id })
        // Bob leaves the family group: what he has not read no longer waits for him, except the message named.
        assertEquals(setOf("m1"), store.dropOpenDeliveries(chat, "bob-id", except = "m3").toSet())
        assertEquals(listOf("carol-id"), store.deliveries("m1").map { it.userId })
        assertEquals(2, store.deliveries("m2").size, "what he has read stays as it is")
        assertEquals(2, store.deliveries("m3").size)
        assertEquals(1, store.deliveries("other").size, "another group is not touched")
    }

    @Test fun readingAGroupChatNamesEachSender() = runBlocking {
        store.insert(msg("m1", peer = chat).copy(senderUserId = "bob-id"))
        store.insert(msg("m2", peer = chat).copy(senderUserId = "carol-id"))
        store.insert(msg("m3", peer = "bob-id"))
        assertEquals("bob-id", store.messages(chat).first().first().senderUserId)
        assertEquals(listOf(ReadMark("bob-id", "m1"), ReadMark("carol-id", "m2")), store.markIncomingRead(chat))
        assertEquals(listOf(ReadMark("bob-id", "m3")), store.markIncomingRead("bob-id"))
        assertTrue(store.markIncomingRead(chat).isEmpty())
    }

    @Test fun earlyMessagesFromOutsidersAreDropped() = runBlocking {
        store.insert(msg("m1", peer = chat).copy(senderUserId = "bob-id"))
        store.insert(msg("m2", peer = chat).copy(senderUserId = "stranger"))
        store.insert(msg("mine", peer = chat, outgoing = true))
        store.dropIncomingNotFrom(chat, setOf("bob-id", "me-id"))
        assertEquals(listOf("m1", "mine"), store.messages(chat).first().map { it.id })
    }

    @Test fun aChangeOfTheGroupWaitsToBeSentLikeAMessage() = runBlocking {
        store.insert(msg("note", peer = chat, outgoing = true, kind = MsgKind.GROUP_NOTE))
        store.insert(msg("text", peer = chat, outgoing = true))
        store.insert(msg("code", peer = "bob-id", outgoing = true, kind = MsgKind.SECURITY_CODE_CHANGED))
        assertEquals(listOf("note", "text"), store.pendingOutgoing().map { it.id })
    }

    @Test fun theChatListShowsGroupsByNameAndHidesChatsOfUnknownGroups() = runBlocking {
        groups.save(family)
        app.familychat.android.data.ContactStore(db).replaceAll(listOf(app.familychat.protocol.Member("bob-id", "Bob", "", 0, false)), "me-id")
        store.insert(msg("p1", peer = "bob-id"))
        store.insert(msg("g1", peer = chat, body = "dinner?").copy(senderUserId = "bob-id"))
        store.insert(msg("x1", peer = "g:unknown").copy(senderUserId = "bob-id"))   // its group has not been announced
        val list = store.chats().first()
        assertEquals(listOf(chat, "bob-id"), list.map { it.peerUserId })
        val g = list.first()
        assertTrue(g.isGroup); assertEquals("Family", g.displayName); assertEquals("AAAA", g.groupPhoto)
        assertEquals("Bob", g.lastSenderName); assertEquals(1, g.unreadCount)
        assertFalse(list[1].isGroup); assertEquals("Bob", list[1].displayName)
    }

    @Test fun deletingAGroupChatKeepsOnlyThatThisPhoneWasInIt() = runBlocking {
        groups.save(family)
        store.insert(msg("m1", peer = chat, outgoing = true)); store.addDeliveries("m1", listOf("bob-id"))
        store.enqueueReceipt("bob-id", ReceiptKind.READ, listOf("x"))
        store.deleteChat(chat)
        assertTrue(store.messages(chat).first().isEmpty())
        assertTrue(store.deliveries("m1").isEmpty())
        assertTrue(store.chats().first().isEmpty())
        // What stays is the group's id and since when this phone was in it — so that a late message or change
        // for the group is recognised as one for a group this phone has left, and not taken for a new group.
        assertEquals(Group("gid-1", "", "", null, emptyList(), 3, "me-id", 1000, selfSince = 1), groups.group("gid-1"))
    }
}
