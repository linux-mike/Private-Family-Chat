package app.familychat.e2e

import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.async
import app.familychat.core.msg.invite
import app.familychat.core.msg.EngineEvent
import app.familychat.core.crypto.PeerAddress
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.Group
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.mentions
import app.familychat.core.net.ConnState
import app.familychat.protocol.ClientFrame
import app.familychat.protocol.Content
import app.familychat.protocol.GroupAction
import app.familychat.protocol.GroupMemberWire
import app.familychat.protocol.GroupSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Who may do what in a group, mentions, and an admin taking a message back. */
class GroupRulesEndToEndTest {
    private fun server(block: suspend TestServer.() -> Unit) = runBlocking { TestServer().use { it.block() } }
    private suspend fun TestClient.connected() = eventually { assertEquals(ConnState.CONNECTED, connection.state.value) }
    private suspend fun TestServer.people(vararg names: String): List<TestClient> = names.map { client(it) }.onEach { it.connected() }
    private suspend fun TestClient.knows(g: Group): Group = assertNotNull(groups.group(g.id), "this phone has not heard of the group")
    private suspend fun TestClient.heard(g: Group): List<String> = store.chat(g.chatId).filter { !it.outgoing && it.kind == MsgKind.TEXT && !it.deleted }.map { it.body }
    private suspend fun TestClient.message(g: Group, id: String): ChatMessage = assertNotNull(store.chat(g.chatId).firstOrNull { it.id == id })
    private fun Group.wire(admins: Set<String> = members.filter { it.admin }.map { it.userId }.toSet()) = members.map { GroupMemberWire(it.userId, it.userId in admins, it.since) }

    /** Sends [content] to [to] past the engine: what a tampered app could do. */
    private suspend fun TestClient.forge(to: TestClient, content: Content) {
        val peer = PeerAddress(to.userId, 1)
        if (!crypto.hasSession(peer)) crypto.startSession(api.bundle(to.userId, 1))
        val (type, ciphertext) = crypto.encrypt(peer, content)
        connection.send(ClientFrame.Send("x:${UUID.randomUUID()}", to.userId, 1, type, ciphertext))
    }
    /** Something from [from] that does arrive: what was forged before it has been looked at by then. */
    private suspend fun TestServer.settled(from: TestClient, g: Group, vararg at: TestClient) {
        val words = "settled ${UUID.randomUUID()}"
        from.engine.sendText(g.chatId, words)
        for (x in at) eventually { assertTrue(words in x.heard(g)) }
    }

    @Test fun `in a new group every member may rename it and add people`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        assertEquals(GroupSettings.OPEN, g.settings)
        eventually { assertEquals(GroupSettings.OPEN, b.knows(g).settings); c.knows(g) }
        b.engine.renameGroup(g.id, "The family")
        for (x in listOf(a, c)) eventually { assertEquals("The family", x.knows(g).name) }
        b.engine.addMembers(g.id, listOf(d.userId))
        for (x in listOf(a, c, d)) eventually { assertTrue(x.knows(g).has(d.userId)); assertEquals("The family", x.knows(g).name) }
        assertEquals(GroupSettings.OPEN, d.knows(g).settings, "the newcomer learns the rules of the group")
        // What a member may not do stays with the admins.
        assertFailsWith<IllegalStateException> { b.engine.removeMember(g.id, c.userId) }
        assertFailsWith<IllegalStateException> { b.engine.setAdmin(g.id, b.userId, true) }
        assertFailsWith<IllegalStateException> { b.engine.setGroupSettings(g.id, GroupSettings.OPEN.copy(send = GroupSettings.ADMINS)) }
    }

    @Test fun `once only admins may edit and add, a member's change is refused on every phone`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        val strict = GroupSettings(edit = GroupSettings.ADMINS, send = GroupSettings.ALL, add = GroupSettings.ADMINS)
        a.engine.setGroupSettings(g.id, strict)
        for (x in listOf(b, c)) eventually { assertEquals(strict, x.knows(g).settings) }
        assertFailsWith<IllegalStateException> { b.engine.renameGroup(g.id, "Mine") }
        assertFailsWith<IllegalStateException> { b.engine.addMembers(g.id, listOf(d.userId)) }
        // A changed app does it anyway.
        val now = b.knows(g)
        val renamed = Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 1, "Mine", "", null, now.wire(), GroupAction.RENAMED, emptyList(), System.currentTimeMillis())
        val added = Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 1, now.name, "", null, now.wire() + GroupMemberWire(d.userId, false, now.revision + 1),
            GroupAction.ADDED, listOf(d.userId), System.currentTimeMillis())
        for (x in listOf(a, c)) { b.forge(x, renamed); b.forge(x, added) }
        b.forge(d, added)
        settled(a, g, b, c)
        for (x in listOf(a, c)) { assertEquals("Family", x.knows(g).name); assertFalse(x.knows(g).has(d.userId)) }
    }

    @Test fun `a change a member may make cannot carry more than it says`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        val now = b.knows(g)
        val at = System.currentTimeMillis()
        fun update(members: List<GroupMemberWire>, action: GroupAction, settings: GroupSettings? = null, subjects: List<String> = emptyList()) =
            Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 1, "Family", "", null, members, action, subjects, at, settings = settings)
        val forged = listOf(
            update(now.wire(admins = setOf(a.userId, b.userId)), GroupAction.RENAMED),                       // "renamed", and an admin by the way
            update(now.wire().filter { it.userId != c.userId }, GroupAction.RENAMED),                        // "renamed", and C is gone
            update(now.wire().filter { it.userId != c.userId }, GroupAction.ADDED),                          // "added", and C is gone
            update(now.wire(), GroupAction.REMOVED, subjects = listOf(c.userId)),
            update(now.wire(admins = setOf(a.userId, b.userId)), GroupAction.PROMOTED, subjects = listOf(b.userId)),
        )
        for (u in forged) for (x in listOf(a, c)) b.forge(x, u)
        settled(a, g, b, c)
        for (x in listOf(a, c)) {
            val seen = x.knows(g)
            // (A "renamed" is taken as a rename, to the name it carries — here the old one — and as nothing else.)
            assertEquals(g.members, seen.members); assertEquals(g.settings, seen.settings); assertEquals("Family", seen.name)
        }
        // A rename a member may make, with other rules slipped in: the name counts, the rules stay.
        eventually { assertEquals(a.knows(g).revision, c.knows(g).revision) }
        val sly = update(now.wire(), GroupAction.RENAMED, settings = GroupSettings.OPEN.copy(send = GroupSettings.ADMINS)).copy(name = "Renamed", revision = a.knows(g).revision + 1)
        for (x in listOf(a, c)) b.forge(x, sly)
        for (x in listOf(a, c)) eventually { assertEquals("Renamed", x.knows(g).name) }
        for (x in listOf(a, c)) assertEquals(GroupSettings.OPEN, x.knows(g).settings)
    }

    private suspend fun TestClient.notes(g: Group): List<ChatMessage> = store.chat(g.chatId).filter { it.kind == MsgKind.GROUP_NOTE }

    @Test fun `what a member changed is confirmed by an admin's phone, so it reaches a phone that believes only admins`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        // C's phone as one that knows no rules sees the group (an app from before them): only admins change it.
        c.groups.save(c.knows(g).copy(settings = GroupSettings()))
        b.engine.renameGroup(g.id, "The family")
        eventually { assertEquals("The family", c.knows(g).name) }
        eventually { assertEquals(GroupSettings.OPEN, c.knows(g).settings, "and with the change come the rules as they are") }
        // Everybody ends at the same place, one step after the member's change, and it is said once in each chat.
        eventually {
            val right = a.knows(g)
            assertEquals(g.revision + 2, right.revision); assertEquals(a.userId, right.lastEditor)
            for (x in listOf(b, c)) {
                val seen = x.knows(g)
                assertEquals(right.name, seen.name); assertEquals(right.members, seen.members); assertEquals(right.revision, seen.revision)
                assertEquals(right.settings, seen.settings); assertEquals(right.lastEditor, seen.lastEditor)
            }
        }
        settled(a, g, b, c)
        for (x in listOf(a, c)) assertEquals(listOf(b.userId), x.notes(g).filter { it.id != x.notes(g).minBy { n -> n.sentAt }.id }.map { it.senderUserId },
            "after the line for making the group: one line, and it names the one who did it")
        assertEquals(1, b.notes(g).count { it.outgoing }, "and one on the phone of the one who did it")
        assertEquals(1, a.notes(g).count { it.outgoing }, "the admin's phone writes no line of its own for it (only the one for making the group)")
    }

    @Test fun `a newcomer who hears of the group from the admin's confirmation first still reads who added them`() = server {
        val (a, b, d) = people("A", "B", "D")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        val now = b.knows(g)
        val added = now.members + app.familychat.core.msg.GroupMember(d.userId, since = now.revision + 1)
        val origin = UUID.randomUUID().toString()
        // The admin's confirmation arrives; the member's own message never does.
        a.forge(d, Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 2, "Family", "", null, added.map { GroupMemberWire(it.userId, it.admin, it.since) },
            GroupAction.ADDED, listOf(d.userId), System.currentTimeMillis(), settings = GroupSettings.OPEN, kind = Content.GroupUpdate.CONFIRMED, origin = origin, by = b.userId))
        eventually { assertTrue(d.knows(g).has(d.userId)) }
        val line = d.notes(g).single()
        assertEquals(origin, line.id); assertEquals(b.userId, line.senderUserId)
    }

    @Test fun `a member's change counts for what it names and nothing else`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        // Members may add, but the name, the picture and the description are the admins'.
        val rules = GroupSettings.OPEN.copy(edit = GroupSettings.ADMINS)
        a.engine.setGroupSettings(g.id, rules)
        for (x in listOf(b, c)) eventually { assertEquals(rules, x.knows(g).settings) }
        val now = b.knows(g)
        // "Added D" — and by the way a new name, a description, everybody's membership dated anew, D dated far ahead.
        val sly = Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 1, "Mine now", "all mine", null,
            now.members.map { GroupMemberWire(it.userId, it.admin, it.since + 500) } + GroupMemberWire(d.userId, false, 99_999),
            GroupAction.ADDED, listOf(d.userId), System.currentTimeMillis())
        for (x in listOf(a, c)) b.forge(x, sly)
        for (x in listOf(a, c)) eventually { assertTrue(x.knows(g).has(d.userId)) }
        for (x in listOf(a, c)) {
            val seen = x.knows(g)
            assertEquals("Family", seen.name); assertEquals("", seen.description)
            assertEquals(now.members, seen.members.filter { it.userId != d.userId }, "those who were in it are in it as before")
            assertEquals(now.revision + 1, seen.members.first { it.userId == d.userId }.since, "the newcomer is in from this change on")
        }
    }

    @Test fun `a member cannot run away with the count of changes`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        val now = b.knows(g)
        // A change no later change could follow: admins included.
        for (far in listOf(Long.MAX_VALUE, now.revision + 100_000)) {
            val u = Content.GroupUpdate(UUID.randomUUID().toString(), g.id, far, "Locked", "", null, now.wire(), GroupAction.RENAMED, emptyList(), System.currentTimeMillis())
            for (x in listOf(a, c)) b.forge(x, u)
        }
        settled(a, g, b, c)
        for (x in listOf(a, c)) { assertEquals("Family", x.knows(g).name); assertEquals(now.revision, x.knows(g).revision) }
        a.engine.renameGroup(g.id, "Still ours")
        for (x in listOf(b, c)) eventually { assertEquals("Still ours", x.knows(g).name) }
    }

    @Test fun `two members' changes that cross end the same on every phone`() = server {
        val (a, b, c) = people("A", "B", "C")
        val (x, y, e) = people("X", "Y", "E")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId, x.userId, y.userId))
        for (p in listOf(b, c, x, y)) eventually { p.knows(g) }
        val now = b.knows(g)
        val at = System.currentTimeMillis()
        val adds = Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 1, "Family", "", null,
            now.wire() + GroupMemberWire(e.userId, false, now.revision + 1), GroupAction.ADDED, listOf(e.userId), at)
        val renames = Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 1, "Renamed", "", null, now.wire(), GroupAction.RENAMED, emptyList(), at)
        // X hears of the newcomer first and of the name second; Y the other way round. The admin's phone hears both last.
        b.forge(x, adds); eventually { assertTrue(x.knows(g).has(e.userId)) }
        c.forge(y, renames); eventually { assertEquals("Renamed", y.knows(g).name) }
        c.forge(x, renames); b.forge(y, adds)
        b.forge(a, adds); eventually { assertTrue(a.knows(g).has(e.userId)) }
        c.forge(a, renames)
        settled(a, g, x, y)
        eventually {
            val right = a.knows(g)
            for (p in listOf(x, y, b, c)) {
                val seen = p.knows(g)
                assertEquals(right.name, seen.name); assertEquals(right.members, seen.members); assertEquals(right.revision, seen.revision)
            }
            assertTrue(right.has(e.userId))
        }
    }

    @Test fun `when only admins may send, a member can read but not write`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("News", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        a.engine.setGroupSettings(g.id, GroupSettings.OPEN.copy(send = GroupSettings.ADMINS))
        for (x in listOf(b, c)) eventually { assertEquals(GroupSettings.ADMINS, x.knows(g).settings.send) }
        assertFailsWith<IllegalStateException> { b.engine.sendText(g.chatId, "may I?") }
        for (x in listOf(a, c)) b.forge(x, Content.Text(UUID.randomUUID().toString(), "I write anyway", System.currentTimeMillis(), groupId = g.id))
        a.engine.sendText(g.chatId, "the news")
        for (x in listOf(b, c)) eventually { assertEquals(listOf("the news"), x.heard(g)) }
        delay(300)
        assertEquals(emptyList(), a.heard(g)); assertEquals(listOf("the news"), c.heard(g))
        // Made an admin, B may write.
        a.engine.setAdmin(g.id, b.userId, true)
        eventually { assertTrue(b.knows(g).isAdmin(b.userId)) }
        b.engine.sendText(g.chatId, "now I may")
        eventually { assertEquals(listOf("now I may"), a.heard(g)) }
    }

    @Test fun `a change from an app that knows no rules leaves the rules as they are`() = server {
        val (a, b) = people("A", "B")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        val rules = GroupSettings.OPEN.copy(send = GroupSettings.ADMINS)
        a.engine.setGroupSettings(g.id, rules)
        eventually { assertEquals(rules, b.knows(g).settings) }
        val now = a.knows(g)
        a.forge(b, Content.GroupUpdate(UUID.randomUUID().toString(), g.id, now.revision + 1, "Renamed by an old app", "", null, now.wire(), GroupAction.RENAMED, emptyList(), System.currentTimeMillis()))
        eventually { assertEquals("Renamed by an old app", b.knows(g).name) }
        assertEquals(rules, b.knows(g).settings)
    }

    @Test fun `a mention names people of the group, and everyone with all`() = server {
        val (a, b, c, d) = people("A", "B", "C", "D")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        val one = a.engine.sendText(g.chatId, "@B look", mentions = listOf(b.userId, d.userId, "nonsense"))
        val all = a.engine.sendText(g.chatId, "@all dinner", mentions = listOf("all"))
        assertEquals(listOf(b.userId), one.mentions, "only people of the group")
        for (x in listOf(b, c)) eventually {
            assertEquals(listOf(b.userId), x.message(g, one.id).mentions); assertEquals(listOf("all"), x.message(g, all.id).mentions)
        }
        assertTrue(b.message(g, one.id).mentions(b.userId)); assertFalse(c.message(g, one.id).mentions(c.userId))
        assertTrue(c.message(g, all.id).mentions(c.userId))
        // Under a picture too.
        val shot = a.engine.sendAttachment(g.chatId, java.io.File(a.outbox, "p.jpg").apply { writeBytes(kotlin.random.Random.nextBytes(2_000)) },
            app.familychat.core.msg.OutgoingAttachment(app.familychat.protocol.AttachmentKind.IMAGE, "image/jpeg", "p.jpg", 80, 60), "@C yours", mentions = listOf(c.userId))
        eventually { assertEquals(listOf(c.userId), c.message(g, shot.id).mentions) }
        // Between two people nobody is mentioned.
        val plain = a.engine.sendText(b.userId, "@B hello", mentions = listOf(b.userId))
        eventually { assertNotNull(b.store.message(a.userId, false, plain.id)) }
        assertEquals(emptyList(), b.store.message(a.userId, false, plain.id)!!.mentions)
    }

    @Test fun `an admin takes anyone's message back, a member only their own`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        val bad = b.engine.sendText(g.chatId, "something that should not stand")
        val fine = b.engine.sendText(g.chatId, "something else")
        for (x in listOf(a, c)) eventually { assertEquals(2, x.heard(g).size) }
        assertFailsWith<IllegalStateException> { c.engine.deleteForEveryone(g.chatId, fine.id) }
        c.forge(a, Content.Change(UUID.randomUUID().toString(), fine.id, Content.Change.DELETE, "", System.currentTimeMillis(), g.id))
        c.forge(b, Content.Change(UUID.randomUUID().toString(), fine.id, Content.Change.DELETE, "", System.currentTimeMillis(), g.id))
        a.engine.deleteForEveryone(g.chatId, bad.id)
        for (x in listOf(a, b, c)) eventually {
            val m = x.message(g, bad.id)
            assertTrue(m.deleted); assertEquals("", m.body); assertEquals(a.userId, m.deletedBy)
        }
        for (x in listOf(a, b, c)) { assertFalse(x.message(g, fine.id).deleted); assertNull(x.message(g, fine.id).deletedBy) }
        // Its writer taking it back is as before: nobody is named.
        b.engine.deleteForEveryone(g.chatId, fine.id)
        for (x in listOf(a, c)) eventually { assertTrue(x.message(g, fine.id).deleted) }
        assertNull(a.message(g, fine.id).deletedBy)
    }

    // ---- the invitation link

    private suspend fun TestClient.inChat(g: Group): List<ChatMessage> = store.chat(g.chatId).filter { it.kind == MsgKind.TEXT }

    @Test fun `someone with the link joins, and is in the group on every phone`() = server {
        val (a, b, x) = people("A", "B", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        assertNull(a.knows(g).invite(), "a group has no link until an admin makes one")
        assertFailsWith<IllegalStateException> { b.engine.newGroupLink(g.id) }
        val invite = assertNotNull(a.engine.newGroupLink(g.id).invite())
        eventually { assertEquals(invite.token, b.knows(g).settings.link) }
        assertTrue(x.engine.askToJoin(invite))
        for (p in listOf(a, b, x)) eventually { assertTrue(p.knows(g).has(x.userId)) }
        eventually { assertEquals(Content.GroupUpdate.JOINED, (app.familychat.protocol.contentFromJson(b.notes(g).last().body) as Content.GroupUpdate).kind) }
        x.engine.sendText(g.chatId, "hello, I am in")
        for (p in listOf(a, b)) eventually { assertTrue("hello, I am in" in p.heard(g)) }
        assertFalse(x.engine.askToJoin(invite), "already in it: nothing to ask")
    }

    @Test fun `an old or made-up link opens nothing, and the one who tried is told`() = server {
        val (a, x) = people("A", "X")
        val g = a.engine.createGroup("Family", emptyList())
        val old = assertNotNull(a.engine.newGroupLink(g.id).invite())
        val fresh = assertNotNull(a.engine.newGroupLink(g.id).invite())
        assertTrue(old.token != fresh.token)
        kotlinx.coroutines.coroutineScope {
            val told = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { x.engine.events.first { it is EngineEvent.JoinRefused } } }
            x.engine.askToJoin(old)
            assertEquals(EngineEvent.JoinRefused(g.id), told.await())
        }
        assertNull(x.groups.group(g.id)); assertFalse(a.knows(g).has(x.userId))
        // Someone the admin has blocked gets no answer and no place.
        a.engine.setBlocked(setOf(x.userId))
        x.engine.askToJoin(fresh)
        a.engine.sendText(g.chatId, "still alone"); delay(500)
        assertFalse(a.knows(g).has(x.userId))
    }

    @Test fun `where newcomers wait for a yes, an admin lets them in or not`() = server {
        val (a, b, x, y) = people("A", "B", "X", "Y")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        a.engine.setGroupSettings(g.id, a.knows(g).settings.copy(approve = true))
        val invite = assertNotNull(a.engine.newGroupLink(g.id).invite())
        x.engine.askToJoin(invite); y.engine.askToJoin(invite); x.engine.askToJoin(invite)
        eventually { assertEquals(setOf(x.userId, y.userId), a.groups.requests(g.id).map { it.userId }.toSet()) }
        assertEquals(2, a.groups.requests(g.id).size, "asking twice is one request")
        assertFalse(a.knows(g).has(x.userId))
        assertFailsWith<IllegalStateException> { b.engine.admit(g.id, x.userId) }
        a.engine.admit(g.id, x.userId)
        for (p in listOf(a, b, x)) eventually { assertTrue(p.knows(g).has(x.userId)) }
        a.engine.turnAway(g.id, y.userId)
        assertEquals(emptyList(), a.groups.requests(g.id))
        assertFalse(a.knows(g).has(y.userId))
        assertFailsWith<IllegalStateException> { a.engine.admit(g.id, y.userId) }
    }

    @Test fun `a request is gone from every admin's list once one of them let the person in`() = server {
        val (a, b, x) = people("A", "B", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        a.engine.setAdmin(g.id, b.userId, true)
        a.engine.setGroupSettings(g.id, a.knows(g).settings.copy(approve = true))
        val invite = assertNotNull(a.engine.newGroupLink(g.id).invite())
        eventually { assertEquals(invite.token, b.knows(g).settings.link); assertTrue(b.knows(g).isAdmin(b.userId)) }
        assertEquals(setOf(a.userId, b.userId), invite.admins.toSet())
        x.engine.askToJoin(invite)
        for (p in listOf(a, b)) eventually { assertEquals(listOf(x.userId), p.groups.requests(g.id).map { it.userId }) }
        b.engine.admit(g.id, x.userId)
        eventually { assertTrue(a.knows(g).has(x.userId)); assertEquals(emptyList(), a.groups.requests(g.id)) }
    }

    // ---- what was said before someone came

    @Test fun `a newcomer can be given the last messages, marked as passed on`() = server {
        val (a, b, x) = people("A", "B", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        a.engine.sendText(g.chatId, "first")
        eventually { assertEquals(listOf("first"), b.heard(g)) }
        val answer = b.engine.sendText(g.chatId, "second, @A", mentions = listOf(a.userId))
        eventually { assertEquals(listOf("second, @A"), a.heard(g)) }
        val gone = a.engine.sendText(g.chatId, "taken back")
        a.engine.deleteForEveryone(g.chatId, gone.id)
        a.engine.addMembers(g.id, listOf(x.userId), history = true)
        eventually { assertEquals(listOf("first", "second, @A"), x.inChat(g).map { it.body }) }
        val (first, second) = x.inChat(g)
        assertEquals(a.userId, first.senderUserId); assertEquals(b.userId, second.senderUserId)
        assertEquals(a.userId, first.sharedBy); assertEquals(a.userId, second.sharedBy)
        assertEquals(answer.sentAt, second.sentAt, "with the time it was written")
        assertEquals(listOf(a.userId), second.mentions)
        assertTrue(x.inChat(g).all { it.status == MsgStatus.RECEIVED_READ }, "nothing new to read, nothing to confirm to its writers")
        // What comes after is an ordinary message.
        b.engine.sendText(g.chatId, "welcome")
        eventually { assertEquals("welcome", x.inChat(g).last().body) }
        assertNull(x.inChat(g).last().sharedBy)
        // Without the wish, nothing is passed on.
        val (y) = people("Y")
        a.engine.addMembers(g.id, listOf(y.userId))
        eventually { y.knows(g) }
        a.engine.sendText(g.chatId, "for all")
        eventually { assertEquals(listOf("for all"), y.inChat(g).map { it.body }) }
    }

    @Test fun `only who may add can pass on what was said, and nobody can put words into the mouth of the reader`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        a.engine.setGroupSettings(g.id, GroupSettings())   // admins add
        eventually { assertEquals(GroupSettings(), c.knows(g).settings) }
        fun made(by: String, words: String): Content.Change {
            val id = UUID.randomUUID().toString()
            val text = Content.Text(id, words, System.currentTimeMillis() - 60_000, groupId = g.id)
            return Content.Change(UUID.randomUUID().toString(), id, Content.Change.HISTORY, app.familychat.core.msg.historyValue(by, text), System.currentTimeMillis(), groupId = g.id)
        }
        b.forge(c, made(a.userId, "A never said this"))          // B may not add here
        a.forge(c, made(c.userId, "C never said this"))          // nobody speaks for the reader
        a.forge(c, made(b.userId, "said before"))
        eventually { assertEquals(listOf("said before"), c.inChat(g).map { it.body }) }
        settled(a, g, c)
        assertEquals(listOf("said before"), c.inChat(g).filter { it.sharedBy != null }.map { it.body })
    }

    @Test fun `a file from before is fetched like any other, but the server is not told so - others may still be waiting for it`() = server {
        val a = client("A"); val b = client("B", deleteAfterDownload = false); val x = client("X")
        for (p in listOf(a, b, x)) p.connected()
        fun onServer(): Int = db.tx { c -> c.createStatement().use { st -> st.executeQuery("SELECT count(*) FROM media").use { it.next(); it.getInt(1) } } }
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        val shot = a.engine.sendAttachment(g.chatId, java.io.File(a.outbox, "p.jpg").apply { writeBytes(kotlin.random.Random.nextBytes(2_000)) },
            app.familychat.core.msg.OutgoingAttachment(app.familychat.protocol.AttachmentKind.IMAGE, "image/jpeg", "p.jpg", 80, 60), "the garden")
        eventually { assertEquals(app.familychat.core.msg.TransferState.DONE, b.message(g, shot.id).attachment?.transfer) }
        assertEquals(1, onServer(), "kept: B has not said that it has the file")
        a.engine.addMembers(g.id, listOf(x.userId), history = true)
        eventually {
            val got = x.message(g, shot.id)
            assertEquals(a.userId, got.sharedBy); assertEquals("the garden", got.body)
            assertEquals(app.familychat.core.msg.TransferState.DONE, got.attachment?.transfer)
        }
        delay(300)
        assertEquals(1, onServer(), "the newcomer was not among those the file was kept for")
    }

    // ---- found in review

    @Test fun `whoever was removed does not come back with the link they knew`() = server {
        val (a, b, x) = people("A", "B", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId))
        eventually { b.knows(g) }
        val invite = assertNotNull(a.engine.newGroupLink(g.id).invite())
        x.engine.askToJoin(invite)
        for (p in listOf(a, b, x)) eventually { assertTrue(p.knows(g).has(x.userId)) }
        a.engine.removeMember(g.id, x.userId)
        // The link is another one now, on every phone that is still in the group.
        val fresh = assertNotNull(a.knows(g).invite())
        assertTrue(fresh.token != invite.token)
        eventually { assertEquals(fresh.token, b.knows(g).settings.link); assertFalse(b.knows(g).has(x.userId)) }
        eventually { assertFalse(x.knows(g).has(x.userId)) }
        kotlinx.coroutines.coroutineScope {
            val told = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { x.engine.events.first { it is EngineEvent.JoinRefused } } }
            assertTrue(x.engine.askToJoin(invite))
            assertEquals(EngineEvent.JoinRefused(g.id), told.await())
        }
        assertFalse(a.knows(g).has(x.userId)); assertFalse(x.knows(g).has(x.userId))
    }

    @Test fun `two admins who both hear the asking let the person in once, and it is one line in the chat`() = server {
        val (a, b, c, x) = people("A", "B", "C", "X")
        val g = a.engine.createGroup("Family", listOf(b.userId, c.userId))
        eventually { b.knows(g); c.knows(g) }
        a.engine.setAdmin(g.id, b.userId, true)
        val invite = assertNotNull(a.engine.newGroupLink(g.id).invite())
        for (p in listOf(b, c)) eventually { assertEquals(invite.token, p.knows(g).settings.link); assertTrue(p.knows(g).isAdmin(b.userId)) }
        assertEquals(setOf(a.userId, b.userId), invite.admins.toSet())
        x.engine.askToJoin(invite)
        for (p in listOf(a, b, c, x)) eventually { assertTrue(p.knows(g).has(x.userId)) }
        delay(800)   // both answers have gone round
        suspend fun TestClient.joinLines() = store.chat(g.chatId).count {
            it.kind == MsgKind.GROUP_NOTE && (app.familychat.protocol.contentFromJson(it.body) as Content.GroupUpdate).kind == Content.GroupUpdate.JOINED
        }
        for (p in listOf(a, b, c, x)) assertEquals(1, p.joinLines(), "on the phone of ${p.account.userId == a.userId || p.account.userId == b.userId}")
        val there = a.knows(g)
        for (p in listOf(b, c, x)) eventually { assertEquals(there.members.map { it.userId }.toSet(), p.knows(g).members.map { it.userId }.toSet()); assertEquals(there.revision, p.knows(g).revision) }
    }

    @Test fun `what was said before is believed only of whoever brought this person in, and not without end`() = server {
        val (a, b, c) = people("A", "B", "C")
        val g = a.engine.createGroup("Family", listOf(b.userId))   // everybody may add here
        eventually { b.knows(g) }
        a.engine.addMembers(g.id, listOf(c.userId))
        eventually { c.knows(g); assertTrue(b.knows(g).has(c.userId)) }
        fun made(by: String, words: String): Content.Change {
            val id = UUID.randomUUID().toString()
            val text = Content.Text(id, words, System.currentTimeMillis() - 60_000, groupId = g.id)
            return Content.Change(UUID.randomUUID().toString(), id, Content.Change.HISTORY, app.familychat.core.msg.historyValue(by, text), System.currentTimeMillis(), groupId = g.id)
        }
        // B may add in this group, but it was not B who brought C in: B cannot make up what A said.
        b.forge(c, made(a.userId, "A never said this"))
        repeat(52) { a.forge(c, made(b.userId, "old $it")) }
        eventually { assertEquals(50, c.inChat(g).count { it.sharedBy != null }) }
        settled(a, g, c); delay(300)
        assertEquals(50, c.inChat(g).count { it.sharedBy != null }, "as many as are ever passed on, and no more")
        assertTrue(c.inChat(g).none { it.body == "A never said this" })
    }
}
