package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** A group's rules and the people a message calls by name, as they travel. */
class GroupRulesContentTest {
    private fun update(settings: GroupSettings? = null, kind: String? = null) =
        Content.GroupUpdate("n1", "gid", 2, "Family", "", null, listOf(GroupMemberWire("anna", true)), GroupAction.DESCRIPTION, emptyList(), 1000, settings = settings, kind = kind)

    @Test fun `rules that make no sense fall back to the careful side`() {
        val odd = GroupSettings(edit = "everybody", send = "nobody", add = "", approve = true, link = "short").sanitized()
        assertEquals(GroupSettings(GroupSettings.ADMINS, GroupSettings.ALL, GroupSettings.ADMINS, true, null), odd)
        val fine = GroupSettings(GroupSettings.ALL, GroupSettings.ADMINS, GroupSettings.ALL, false, "abcdefghijklmnop-_AZ09")
        assertEquals(fine, fine.sanitized())
        assertNull(GroupSettings(link = "has spaces in it, sixteen").sanitized().link)
        assertNull(GroupSettings(link = "x".repeat(65)).sanitized().link)
    }

    @Test fun `an update without rules is written as it always was, and one from before is read`() {
        val plain = update().toJson()
        assertFalse(plain.contains("settings") || plain.contains("\"kind\""), plain)
        val back = contentFromJson(plain) as Content.GroupUpdate
        assertNull(back.settings); assertNull(back.kind)
    }

    @Test fun `rules and the kind of change travel with an update`() {
        val sent = update(GroupSettings.OPEN.copy(send = GroupSettings.ADMINS), Content.GroupUpdate.RULES)
        val back = contentFromJson(sent.toJson()) as Content.GroupUpdate
        assertEquals(GroupSettings(GroupSettings.ALL, GroupSettings.ADMINS, GroupSettings.ALL), back.settings)
        assertEquals("rules", back.kind)
    }

    private val anna = "11111111-2222-3333-4444-555555555555"
    private val ben = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

    @Test fun `the people a message calls are a short clean list of members or everyone`() {
        assertEquals(listOf(anna, ben), cleanMentions(listOf(anna, ben, anna, "", " ", "not an id", "ALL")))
        assertEquals(emptyList(), cleanMentions(null))
        assertEquals(listOf(MENTION_ALL), cleanMentions(listOf("all")))
        val many = List(2000) { "00000000-0000-0000-0000-%012d".format(it) }
        assertEquals(MAX_GROUP_MEMBERS, cleanMentions(many).size, "not a list without end")
    }

    @Test fun `a message without mentions is written as it always was`() {
        val plain = Content.Text("m1", "hello", 1000).toJson()
        assertFalse(plain.contains("mentions"), plain)
        val called = contentFromJson(Content.Text("m1", "hi @Anna", 1000, mentions = listOf(anna)).toJson()) as Content.Text
        assertEquals(listOf(anna), called.mentions)
    }
}
