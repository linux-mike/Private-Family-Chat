package app.familychat.e2e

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
}
