package app.familychat.e2e

import app.familychat.core.crypto.PeerAddress
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.Group
import app.familychat.core.msg.GroupMember
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.OutgoingAttachment
import app.familychat.core.net.ConnState
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.ClientFrame
import app.familychat.protocol.Content
import app.familychat.protocol.GroupAction
import app.familychat.protocol.GroupMemberWire
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }

    private suspend fun TestClient.chat(g: Group): List<ChatMessage> = store.chat(g.chatId)
    private suspend fun TestClient.heard(g: Group): List<String> = chat(g).filter { !it.outgoing && it.kind == MsgKind.TEXT }.map { it.body }
    private suspend fun TestClient.knows(g: Group): Group = assertNotNull(groups.group(g.id), "this phone has not heard of the group")
    private fun Group.ids() = members.map { it.userId }
    private suspend fun TestClient.notes(g: Group): List<GroupAction> = chat(g).filter { it.kind == MsgKind.GROUP_NOTE }
        .map { assertIs<Content.GroupUpdate>(app.familychat.protocol.contentFromJson(it.body)).action }

    /** Sends [content] to [to] past the engine: what a tampered app could do. */
    private suspend fun TestClient.forge(to: TestClient, content: Content) {
        val peer = PeerAddress(to.userId, 1)
        if (!crypto.hasSession(peer)) crypto.startSession(api.bundle(to.userId, 1))
        val (type, ciphertext) = crypto.encrypt(peer, content)
        connection.send(ClientFrame.Send("x:${UUID.randomUUID()}", to.userId, 1, type, ciphertext))
    }

    @Test fun `a new group reaches everyone in it, and so do its messages and ticks`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId), description = "all of us", photo = "AAAA")
        assertEquals(listOf(a.userId to true, b.userId to false, c.userId to false), g.members.map { it.userId to it.admin })
        for (x in listOf(b, c)) eventually {
            val seen = x.knows(g)
            assertEquals("Family", seen.name); assertEquals("all of us", seen.description); assertEquals("AAAA", seen.photo)
            assertEquals(g.members, seen.members)
            assertEquals(listOf(GroupAction.CREATED), x.notes(g))
        }
        assertEquals(listOf(GroupAction.CREATED), a.notes(g), "the creator sees the line too")

        val sent = a.engine.sendText(g.chatId, "hello all")
        for (x in listOf(b, c)) eventually { assertEquals(listOf("hello all"), x.heard(g)) }
        assertEquals(a.userId, b.chat(g).single { it.kind == MsgKind.TEXT }.senderUserId)
        eventually { assertEquals(MsgStatus.DELIVERED, a.store.outgoing(sent.id)!!.status) }

        b.engine.markRead(g.chatId)
        delay(300)
        assertEquals(MsgStatus.DELIVERED, a.store.outgoing(sent.id)!!.status, "read by one is not read by all")
        c.engine.markRead(g.chatId)
        eventually { assertEquals(MsgStatus.READ, a.store.outgoing(sent.id)!!.status) }

        b.engine.sendText(g.chatId, "hi A and C")
        eventually { assertEquals(listOf("hi A and C"), a.heard(g)); assertEquals(listOf("hello all", "hi A and C"), c.heard(g)) }
        assertTrue(a.store.chat(b.userId).isEmpty(), "group messages stay out of the one-to-one chats")
    }

    @Test fun `a file sent to a group reaches every member, and the server lets go of it after the last one`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Photos", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.stop()
        val bytes = Random.nextBytes(90_000)
        val file = File(a.outbox, "p.jpg").apply { writeBytes(bytes) }
        a.engine.sendAttachment(g.chatId, file, OutgoingAttachment(AttachmentKind.IMAGE, "image/jpeg", "p.jpg", 800, 600), "look")
        suspend fun TestClient.got() = chat(g).lastOrNull { !it.outgoing && it.attachment != null }?.attachment?.localPath
        eventually { assertContentEquals(bytes, File(assertNotNull(b.got())).readBytes()) }
        delay(300)
        assertEquals(1, storedMedia().size, "C has not fetched it yet")
        c.engine.start()
        eventually { assertContentEquals(bytes, File(assertNotNull(c.got())).readBytes()) }
        eventually { assertTrue(storedMedia().isEmpty(), "everyone has it: the server keeps nothing") }
    }

    @Test fun `members are added, removed, promoted, and can leave`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        val g = a.engine.createGroup("Club", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }

        a.engine.addMembers(g.id, listOf(d.userId))
        for (x in listOf(b, c, d)) eventually { assertEquals(listOf(a.userId, b.userId, c.userId, d.userId), x.knows(g).ids()) }
        assertEquals(listOf(GroupAction.ADDED), d.notes(g), "the newcomer sees being added")
        d.engine.sendText(g.chatId, "thanks for adding me")
        eventually { assertEquals(listOf("thanks for adding me"), a.heard(g)); assertEquals(listOf("thanks for adding me"), c.heard(g)) }

        // Since 0.10.0 a member of a new group may rename it (GroupRulesEndToEndTest); who is in charge stays with the admins.
        assertFailsWith<IllegalStateException>("only an admin makes admins") { b.engine.setAdmin(g.id, c.userId, true) }
        a.engine.setAdmin(g.id, b.userId, true)
        eventually { assertTrue(b.knows(g).isAdmin(b.userId)) }
        b.engine.renameGroup(g.id, "B's club")
        for (x in listOf(a, c, d)) eventually { assertEquals("B's club", x.knows(g).name) }

        b.engine.removeMember(g.id, c.userId)
        for (x in listOf(a, b, d)) eventually { assertFalse(x.knows(g).has(c.userId)) }
        eventually { assertFalse(c.knows(g).has(c.userId), "the removed person learns of it") }
        assertFailsWith<IllegalStateException> { c.engine.sendText(g.chatId, "still here?") }
        a.engine.sendText(g.chatId, "after C")
        eventually { assertTrue("after C" in d.heard(g)) }
        delay(300)
        assertFalse("after C" in c.heard(g), "nothing more reaches someone who was removed")

        d.engine.leaveGroup(g.id)
        for (x in listOf(a, b)) eventually { assertEquals(listOf(a.userId, b.userId), x.knows(g).ids()) }
        assertFalse(d.knows(g).has(d.userId))
        assertEquals(GroupAction.LEFT, a.notes(g).last())
    }

    @Test fun `when the only admin leaves, someone else becomes admin`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Trip", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        a.engine.leaveGroup(g.id)
        for (x in listOf(b, c)) eventually {
            assertEquals(listOf(b.userId to true, c.userId to false), x.knows(g).members.map { it.userId to it.admin })
        }
        b.engine.renameGroup(g.id, "Trip 2")
        eventually { assertEquals("Trip 2", c.knows(g).name) }
    }

    @Test fun `a forged change from someone who is not an admin changes nothing`() = server {
        val (a, b, c, outsider) = people("A", "B", "C", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        fun takeover(by: TestClient, action: GroupAction = GroupAction.REMOVED) = Content.GroupUpdate(UUID.randomUUID().toString(), g.id, 99, "Hacked", "",
            null, listOf(GroupMemberWire(by.userId, true), GroupMemberWire(c.userId)), action, listOf(a.userId), System.currentTimeMillis())
        b.forge(c, takeover(b))                 // a member, but not an admin
        outsider.forge(c, takeover(outsider))   // not even a member
        b.forge(c, takeover(b, GroupAction.LEFT).copy(members = listOf(GroupMemberWire(b.userId, true)), memberSince = 1))   // "left" must not smuggle in a new state
        delay(700)
        val seen = c.knows(g)
        assertEquals("Family", seen.name)
        assertEquals(listOf(a.userId, c.userId), seen.ids(), "B's forged LEFT removes B and nothing else")
        assertTrue(seen.isAdmin(a.userId)); assertFalse(seen.isAdmin(c.userId))
        assertEquals(listOf(GroupAction.CREATED, GroupAction.LEFT), c.notes(g))
    }

    @Test fun `messages from outside the group do not appear in it`() = server {
        val (a, b, outsider) = people("A", "B", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        outsider.forge(b, Content.Text(UUID.randomUUID().toString(), "let me in", System.currentTimeMillis(), groupId = g.id))
        a.engine.sendText(g.chatId, "real")
        eventually { assertEquals(listOf("real"), b.heard(g)) }
        delay(300)
        assertEquals(listOf("real"), b.heard(g))
        assertTrue(b.store.chat(outsider.userId).isEmpty(), "and it does not turn up as a private message either")
    }

    @Test fun `a message that overtakes the news of its group shows up once the group is known`() = server {
        val (a, b, c, outsider) = people("A", "B", "C", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        // C is about to be added. B's message for the group gets to C first, and so does one from a stranger.
        b.forge(c, Content.Text("early-1", "welcome C!", System.currentTimeMillis(), groupId = g.id))
        outsider.forge(c, Content.Text("early-2", "psst", System.currentTimeMillis(), groupId = g.id))
        delay(500)
        assertNull(c.groups.group(g.id))
        assertTrue(c.events.none { it is EngineEvent.MessageReceived }, "nothing is announced for a group this phone does not know")
        a.engine.addMembers(g.id, listOf(c.userId))
        eventually { c.knows(g); assertEquals(listOf("welcome C!"), c.heard(g)) }
    }

    @Test fun `someone who is gone from the server does not hold up the others`() = server {
        val admin = client("Admin", app.familychat.protocol.InviteKind.ADMIN_SETUP).also { it.connected() }
        val (b, c) = people("B", "C")
        val g = admin.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.stop()
        admin.api.removeMember(c.userId)
        val sent = admin.engine.sendText(g.chatId, "dinner at 7")
        eventually { assertEquals(listOf("dinner at 7"), b.heard(g)) }
        eventually { assertEquals(MsgStatus.DELIVERED, admin.store.outgoing(sent.id)!!.status) }
        b.engine.markRead(g.chatId)
        eventually { assertEquals(MsgStatus.READ, admin.store.outgoing(sent.id)!!.status, "ticks count the people who are still here") }
    }

    @Test fun `a group needs a name and cannot be larger than the limit`() = server {
        val (a, b) = people("A", "B")
        assertFailsWith<IllegalArgumentException> { a.engine.createGroup("   ", listOf(b.userId)) }
        assertFailsWith<IllegalArgumentException> { a.engine.createGroup("Big", List(app.familychat.protocol.MAX_GROUP_MEMBERS) { UUID.randomUUID().toString() }) }
        assertFailsWith<IllegalStateException> { a.engine.sendText(app.familychat.protocol.groupChatId(UUID.randomUUID().toString()), "into the void") }
        val alone = a.engine.createGroup("Notes to self", emptyList())
        val m = a.engine.sendText(alone.chatId, "remember the milk")
        eventually { assertEquals(MsgStatus.SENT, a.store.outgoing(m.id)!!.status) }
    }

    @Test fun `ticks stop waiting for someone who is removed`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.stop()
        val sent = a.engine.sendText(g.chatId, "hello")
        eventually { assertEquals(listOf("hello"), b.heard(g)) }
        delay(400)
        assertEquals(MsgStatus.SENT, a.store.outgoing(sent.id)!!.status, "C's phone is off: not delivered to all")
        a.engine.removeMember(g.id, c.userId)
        eventually { assertEquals(MsgStatus.DELIVERED, a.store.outgoing(sent.id)!!.status) }
    }

    @Test fun `someone who left and is still written to says so again`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(a.knows(g).has(c.userId)); assertFalse(b.knows(g).has(c.userId)) }
        // A's phone ends up believing C is still in: a change by A that crossed with C's leaving.
        a.groups.save(a.knows(g).let { it.copy(members = it.members + GroupMember(c.userId)) })
        val sent = a.engine.sendText(g.chatId, "anyone?")
        eventually { assertFalse(a.knows(g).has(c.userId), "C's phone answers that it is out") }
        eventually { assertEquals(MsgStatus.DELIVERED, a.store.outgoing(sent.id)!!.status) }
        assertFalse("anyone?" in c.heard(g))
    }

    @Test fun `a change made while someone was leaving is not lost, and the one who left stays out`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        a.engine.stop()
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(b.knows(g).has(c.userId)) }
        a.engine.renameGroup(g.id, "Family 2")   // A has not heard that C left
        a.engine.start()
        eventually { assertEquals("Family 2", b.knows(g).name, "the rename counts on every phone, whoever has the higher id") }
        eventually { assertFalse(a.knows(g).has(c.userId)) }
        b.engine.sendText(g.chatId, "who is here?")
        eventually { assertEquals(listOf(a.userId, b.userId), b.knows(g).ids(), "C is out on B's phone too") }
        assertEquals(a.knows(g).revision, b.knows(g).revision)
    }

    @Test fun `someone who left is not pulled back in by a change made without knowing it`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(a.knows(g).has(c.userId)) }
        // A change that still lists C, as A's phone would send it if it had not heard of the leaving yet.
        a.forge(c, Content.GroupUpdate(UUID.randomUUID().toString(), g.id, 99, "Family 2", "", null,
            listOf(GroupMemberWire(a.userId, true), GroupMemberWire(b.userId), GroupMemberWire(c.userId)), GroupAction.RENAMED, emptyList(), System.currentTimeMillis()))
        delay(600)
        assertFalse(c.knows(g).has(c.userId), "C left and stays out")
        assertEquals("Family", c.knows(g).name)
    }

    @Test fun `someone who left or was removed can be added again`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.leaveGroup(g.id)
        a.engine.removeMember(g.id, b.userId)
        eventually { assertEquals(listOf(a.userId), a.knows(g).ids()); assertFalse(b.knows(g).has(b.userId)) }
        a.engine.addMembers(g.id, listOf(b.userId, c.userId))
        for (x in listOf(b, c)) eventually { assertEquals(listOf(a.userId, b.userId, c.userId), x.knows(g).ids()) }
        a.engine.sendText(g.chatId, "welcome back")
        for (x in listOf(b, c)) eventually { assertTrue("welcome back" in x.heard(g)) }
        c.engine.sendText(g.chatId, "good to be back")
        eventually { assertTrue("good to be back" in a.heard(g)); assertTrue("good to be back" in b.heard(g)) }
    }

    @Test fun `a late 'I left' does not undo being added again`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        val firstTime = c.knows(g).members.single { it.userId == c.userId }.since
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(a.knows(g).has(c.userId)) }
        a.engine.addMembers(g.id, listOf(c.userId))
        eventually { assertTrue(c.knows(g).has(c.userId)) }
        // C's phone had answered "I am out" to something sent before it was added again; the answer arrives only now.
        c.forge(a, Content.GroupUpdate(UUID.randomUUID().toString(), g.id, 1, "Family", "", null, listOf(GroupMemberWire(a.userId, true)),
            GroupAction.LEFT, emptyList(), System.currentTimeMillis(), memberSince = firstTime))
        delay(600)
        assertTrue(a.knows(g).has(c.userId), "that answer was about the first time C was in the group")
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(a.knows(g).has(c.userId), "leaving for real still works") }
    }

    @Test fun `a repeat of an old 'added' does not bring back someone who left`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        a.engine.addMembers(g.id, listOf(c.userId))
        eventually { assertTrue(c.knows(g).has(c.userId)) }
        val added = c.knows(g)
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(a.knows(g).has(c.userId)) }
        a.forge(c, Content.GroupUpdate(UUID.randomUUID().toString(), g.id, added.revision, added.name, "", null,
            added.members.map { GroupMemberWire(it.userId, it.admin, it.since) }, GroupAction.ADDED, listOf(c.userId), System.currentTimeMillis()))
        delay(600)
        assertFalse(c.knows(g).has(c.userId))
    }

    // ---- found by the review

    @Test fun `the last person in a group can leave it`() = server {
        val (a, b) = people("A", "B")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        b.engine.leaveGroup(g.id)
        eventually { assertEquals(listOf(a.userId), a.knows(g).ids()) }
        a.engine.leaveGroup(g.id)
        assertEquals(emptyList(), a.knows(g).ids())
        assertEquals(GroupAction.LEFT, a.notes(g).last())
    }

    /** What "Delete group" leaves on a phone: the group's id and when this phone was in it, nothing else. */
    private suspend fun TestClient.forget(g: Group) = groups.save(knows(g).copy(name = "", description = "", photo = null, members = emptyList()))

    @Test fun `a group that was left and deleted is not brought back by a late change`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(a.knows(g).has(c.userId)) }
        c.forget(g)
        a.forge(c, Content.GroupUpdate(UUID.randomUUID().toString(), g.id, 99, "Family 2", "", null,
            listOf(GroupMemberWire(a.userId, true, 1), GroupMemberWire(b.userId, false, 1), GroupMemberWire(c.userId, false, 1)), GroupAction.RENAMED, emptyList(), System.currentTimeMillis()))
        delay(600)
        assertFalse(c.knows(g).has(c.userId))
        assertEquals("", c.knows(g).name)
        // Being added again still works.
        a.engine.addMembers(g.id, listOf(c.userId))
        eventually { assertTrue(c.knows(g).has(c.userId)); assertEquals("Family", c.knows(g).name) }
    }

    @Test fun `whoever writes into a group this phone left and deleted learns that it left`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        c.engine.leaveGroup(g.id)
        eventually { assertFalse(a.knows(g).has(c.userId)); assertFalse(b.knows(g).has(c.userId)) }
        c.forget(g)
        // B's phone missed that C left (as after a restore, or a lost message).
        b.groups.save(b.knows(g).let { it.copy(members = it.members + GroupMember(c.userId, since = 1)) })
        b.engine.sendText(g.chatId, "are you there?")
        eventually { assertFalse(b.knows(g).has(c.userId)) }
        assertEquals(emptyList(), c.heard(g))
    }

    @Test fun `someone whose adding lost against another change is told, instead of writing into nothing`() = server {
        val (a, b, x) = people("A", "B", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        a.engine.renameGroup(g.id, "Family 2")   // revision 2 on A's and B's phone, without X
        eventually { assertEquals("Family 2", b.knows(g).name) }
        // X's phone holds the change that lost: also revision 2, with X in it.
        x.groups.save(Group(g.id, "Family", "", null, listOf(GroupMember(a.userId, true, 1), GroupMember(b.userId, false, 1), GroupMember(x.userId, false, 2)),
            2, b.userId, System.currentTimeMillis(), selfSince = 2))
        x.engine.sendText(g.chatId, "hello?")
        eventually { assertFalse(x.knows(g).has(x.userId), "X's phone learns that X is not in the group") }
        assertEquals(emptyList(), a.heard(g))
        assertEquals(emptyList(), b.heard(g))
    }

    @Test fun `a new member's first message is kept until this phone hears that they were added`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        // C already knows it was added (revision 2); A's and B's phones have not got that far.
        c.groups.save(Group(g.id, "Family", "", null, listOf(GroupMember(a.userId, true, 1), GroupMember(b.userId, false, 1), GroupMember(c.userId, false, 2)),
            2, a.userId, System.currentTimeMillis(), selfSince = 2))
        c.engine.sendText(g.chatId, "thanks for adding me")
        delay(600)
        assertEquals(emptyList(), b.heard(g))
        a.engine.addMembers(g.id, listOf(c.userId))
        eventually { assertEquals(listOf("thanks for adding me"), b.heard(g)); assertEquals(listOf("thanks for adding me"), a.heard(g)) }
        assertTrue(c.knows(g).has(c.userId), "and C was not thrown out for writing early")
    }

    @Test fun `a kind of message this version does not know asks for an update, once, and no keys are renewed`() = server {
        val (a, b) = people("A", "B")
        a.engine.sendText(b.userId, "hi"); eventually { assertEquals(1, b.store.chat(a.userId).size) }
        suspend fun fromTheFuture() {
            val json = """{"t":"call_offer","id":"${UUID.randomUUID()}","sdp":"v=0"}""".toByteArray()
            val padded = json + byteArrayOf(0x80.toByte()) + ByteArray(160 - json.size - 1)
            val m = org.signal.libsignal.protocol.SessionCipher(a.signal, org.signal.libsignal.protocol.SignalProtocolAddress(b.userId, 1)).encrypt(padded)
            a.connection.send(ClientFrame.Send("x:${UUID.randomUUID()}", b.userId, 1,
                if (m.type == org.signal.libsignal.protocol.message.CiphertextMessage.PREKEY_TYPE) app.familychat.protocol.EnvelopeType.PREKEY else app.familychat.protocol.EnvelopeType.WHISPER,
                java.util.Base64.getEncoder().encodeToString(m.serialize())))
        }
        fromTheFuture(); fromTheFuture()
        eventually { assertEquals(listOf(MsgKind.TEXT, MsgKind.UNSUPPORTED), b.store.chat(a.userId).map { it.kind }) }
        delay(600)
        assertEquals(2, b.store.chat(a.userId).size)
        a.engine.sendText(b.userId, "still fine"); eventually { assertTrue(b.store.chat(a.userId).any { it.body == "still fine" }) }
        assertTrue(a.store.chat(b.userId).none { it.kind == MsgKind.UNDECRYPTABLE || it.kind == MsgKind.SECURITY_CODE_CHANGED })
    }
}
