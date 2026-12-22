package app.familychat.core.msg

import app.familychat.protocol.GroupSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A group's invitation: what its link carries. */
class GroupInviteTest {
    private fun id(n: Int) = "00000000-0000-0000-0000-%012d".format(n)
    private val token = "abcdefghijklmnopqrstuv"
    private val invite = GroupInvite(id(1), token, "Family & friends ❤", listOf(id(2), id(3)))

    @Test fun `what the link carries is read back, from the link in any of its forms`() {
        val code = invite.encode()
        assertTrue(code.all { it.isLetterOrDigit() || it == '-' || it == '_' }, "safe in a link: $code")
        assertEquals(invite, decodeGroupInvite(code))
        assertEquals(invite, decodeGroupInvite("https://chat.example.org/g/#$code"))
        assertEquals(invite, decodeGroupInvite("familychat://group#$code"))
        assertEquals(invite, decodeGroupInvite("familychat://group/$code"))
        assertEquals(invite, decodeGroupInvite("  https://chat.example.org/g/#$code \n"))
        assertEquals("https://chat.example.org/g/#$code", invite.link("https://chat.example.org/"))
    }

    @Test fun `a link in a chat is a group's invitation only if it is one of this server`() {
        val link = invite.link("https://chat.example.org")
        assertEquals(invite, ownGroupLink(link, "https://chat.example.org/"))
        assertEquals(invite, ownGroupLink("familychat://group/${invite.encode()}", "https://chat.example.org"))
        assertNull(ownGroupLink(link, "https://other.example.org"))
        assertNull(ownGroupLink("https://chat.example.org/i/ABCD-EFGH", "https://chat.example.org"))
        assertNull(ownGroupLink("https://chat.example.org.evil.example/g/#${invite.encode()}", "https://chat.example.org"))
    }

    @Test fun `nonsense is not an invitation`() {
        for (bad in listOf("", "hello", "https://chat.example.org/i/ABCD", "https://chat.example.org/g/#", "#####", "e30", "a".repeat(5000)))
            assertNull(decodeGroupInvite(bad), bad)
        assertNull(decodeGroupInvite(invite.copy(groupId = "nope").encode()))
        assertNull(decodeGroupInvite(invite.copy(token = "short").encode()))
        assertNull(decodeGroupInvite(invite.copy(admins = emptyList()).encode()))
        assertNull(decodeGroupInvite(invite.copy(admins = listOf("x")).encode()))
        assertNull(decodeGroupInvite(invite.copy(name = "").encode()))
        assertEquals(MAX_INVITE_ADMINS, decodeGroupInvite(invite.copy(admins = (10..30).map(::id)).encode())!!.admins.size, "no more than can be asked")
    }

    @Test fun `a group's invitation names its link and some of its admins`() {
        val members = listOf(GroupMember(id(2), admin = true, since = 1), GroupMember(id(3), since = 1), GroupMember(id(4), admin = true, since = 1))
        val g = Group(id(1), "Family", members = members, revision = 3, lastEditor = id(2), createdAt = 1, settings = GroupSettings.OPEN.copy(link = token))
        assertEquals(GroupInvite(id(1), token, "Family", listOf(id(2), id(4))), g.invite())
        assertNull(g.copy(settings = GroupSettings.OPEN).invite(), "no link, no invitation")
    }

    @Test fun `every new link is another one, and one that passes the checks`() {
        val a = newLinkToken(); val b = newLinkToken()
        assertNotEquals(a, b)
        assertEquals(a, GroupSettings(link = a).sanitized().link)
    }
}
