package app.familychat.core.msg

import app.familychat.protocol.GroupAction
import app.familychat.protocol.GroupSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupHelpersTest {
    private fun group(name: String, vararg ids: String, settings: GroupSettings = GroupSettings()) =
        Group("id-$name", name, members = ids.mapIndexed { i, id -> GroupMember(id, admin = i == 0, since = 1) }, revision = 1, lastEditor = ids[0], createdAt = 1, settings = settings)

    @Test fun `the groups two people share are listed by name`() {
        val all = listOf(group("work", "me", "bob"), group("Family", "anna", "me", "bob"), group("alone", "me"), group("theirs", "bob", "anna"))
        assertEquals(listOf("Family", "work"), groupsInCommon(all, "me", "bob").map { it.name })
        assertEquals(listOf("Family"), groupsInCommon(all, "me", "anna").map { it.name })
        assertEquals(emptyList(), groupsInCommon(all, "me", "zoe")); assertEquals(emptyList(), groupsInCommon(all, "me", "me"))
    }

    @Test fun `whom one can call by name in a group`() {
        val g = group("Family", "anna", "me", "ben", "nameless")
        val names = mapOf("anna" to "Anna", "ben" to "Ben", "me" to "Myself", "nameless" to " ")
        assertEquals(listOf("all" to "everyone", "anna" to "Anna", "ben" to "Ben"), app.familychat.core.text.mentionable(g, "me", "everyone") { names[it] },
            "everyone first, then the others whose name is known: not oneself")
        assertEquals(listOf("all" to "everyone"), app.familychat.core.text.mentionable(g, "me", "everyone") { null })
    }

    @Test fun `what a member may do follows the rules of the group, an admin may do all of it`() {
        val old = group("old", "admin", "member")
        assertTrue(old.maySend("member")); assertFalse(old.mayEdit("member")); assertFalse(old.mayAdd("member"))
        assertTrue(old.mayEdit("admin") && old.mayAdd("admin") && old.maySend("admin"))
        val open = group("open", "admin", "member", settings = GroupSettings.OPEN)
        assertTrue(open.mayEdit("member") && open.mayAdd("member") && open.maySend("member"))
        assertFalse(open.mayEdit("stranger") || open.mayAdd("stranger") || open.maySend("stranger"))
        val quiet = group("quiet", "admin", "member", settings = GroupSettings.OPEN.copy(send = GroupSettings.ADMINS, approve = true))
        assertFalse(quiet.maySend("member")); assertTrue(quiet.maySend("admin"))
        assertFalse(quiet.mayAdd("member"), "where newcomers wait for a yes, admins add")
    }

    @Test fun `a member's change is what it names and nothing more`() {
        val g = group("open", "admin", "member", "third", settings = GroupSettings.OPEN).copy(revision = 5, description = "ours")
        fun change(by: String, action: GroupAction, announced: List<GroupMember> = g.members, subjects: List<String> = emptyList(), revision: Long = 6, kind: String? = null,
                   of: Group = g) = of.afterMemberChange(by, action, kind, "New name", "New words", "pic", announced, subjects, revision)

        assertEquals(g.copy(name = "New name", revision = 6, lastEditor = "member"), change("member", GroupAction.RENAMED))
        assertEquals(g.copy(description = "New words", revision = 6, lastEditor = "member"), change("member", GroupAction.DESCRIPTION))
        assertEquals(g.copy(photo = "pic", revision = 6, lastEditor = "member"), change("member", GroupAction.PHOTO))
        // Whatever the change lists besides: who is in the group, as what and since when stays as this phone has it.
        val lying = listOf(GroupMember("member", admin = true, since = 9), GroupMember("new", admin = true, since = 77), GroupMember("other", since = 6))
        assertEquals(g.copy(members = g.members + GroupMember("new", admin = false, since = 6), revision = 6, lastEditor = "member"),
            change("member", GroupAction.ADDED, lying, listOf("new")), "only the one who is named, as a member, from this change on")
        assertEquals(g.members, change("member", GroupAction.RENAMED, lying)!!.members)

        assertNull(change("member", GroupAction.ADDED, g.members, emptyList()), "nobody added")
        assertNull(change("member", GroupAction.ADDED, g.members + GroupMember("third", since = 6), listOf("third")), "already in it")
        assertNull(change("member", GroupAction.REMOVED, g.members, listOf("third")))
        assertNull(change("member", GroupAction.PROMOTED, g.members, listOf("member")))
        assertNull(change("member", GroupAction.RENAMED, kind = "rules"), "rules are the admins'")
        assertNull(change("stranger", GroupAction.RENAMED))
        assertNull(change("member", GroupAction.RENAMED, revision = 4), "behind")
        assertNull(change("member", GroupAction.RENAMED, revision = 5 + MAX_REVISION_JUMP + 1), "too far ahead to be honest")
        assertNull(change("member", GroupAction.RENAMED, revision = Long.MAX_VALUE))
        assertEquals(5 + MAX_REVISION_JUMP, change("member", GroupAction.RENAMED, revision = 5 + MAX_REVISION_JUMP)!!.revision)

        val strict = g.copy(settings = GroupSettings())
        assertNull(change("member", GroupAction.RENAMED, of = strict)); assertNull(change("member", GroupAction.ADDED, lying, listOf("new"), of = strict))
        val addOnly = g.copy(settings = GroupSettings.OPEN.copy(edit = GroupSettings.ADMINS))
        assertNull(change("member", GroupAction.RENAMED, of = addOnly))
        assertEquals("open", change("member", GroupAction.ADDED, lying, listOf("new"), of = addOnly)!!.name, "an add renames nothing")
    }
}
