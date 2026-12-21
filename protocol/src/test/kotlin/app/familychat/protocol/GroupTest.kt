package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupTest {
    private val a = "11111111-1111-1111-1111-111111111111"
    private val b = "22222222-2222-2222-2222-222222222222"
    private val gid = "99999999-9999-9999-9999-999999999999"
    private fun update(
        name: String = "Family", members: List<GroupMemberWire> = listOf(GroupMemberWire(a, true), GroupMemberWire(b)),
        description: String = "", photo: B64? = null, groupId: String = gid, subjects: List<String> = listOf(b), id: String = "m1", revision: Long = 1,
    ) = Content.GroupUpdate(id, groupId, revision, name, description, photo, members, GroupAction.CREATED, subjects, 1000)

    @Test fun `a group update survives the trip through padding`() {
        val u = update(photo = ByteArray(300) { 3 }.b64(), description = "all of us")
        assertEquals(u, contentFromPaddedBytes(u.toPaddedBytes()))
    }

    @Test fun `a text message can name its group, and old messages still read as one-to-one`() {
        val t = Content.Text("m", "hi", 5, groupId = gid)
        assertEquals(gid, assertIs<Content.Text>(contentFromPaddedBytes(t.toPaddedBytes())).groupId)
        val old = """{"t":"text","id":"m","body":"hi","sentAt":5}"""
        val padded = old.toByteArray() + byteArrayOf(0x80.toByte()) + ByteArray(160 - old.length - 1)
        assertNull(assertIs<Content.Text>(contentFromPaddedBytes(padded)).groupId)
    }

    @Test fun `chat ids tell groups from people`() {
        assertEquals("g:$gid", groupChatId(gid))
        assertTrue(isGroupChat("g:$gid")); assertFalse(isGroupChat(a))
        assertEquals(gid, groupIdOf("g:$gid")); assertNull(groupIdOf(a))
    }

    @Test fun `a sound update is kept as it is, trimmed`() {
        val s = assertNotNull(update(name = "  Family  ", description = " d ").sanitized())
        assertEquals("Family", s.name); assertEquals("d", s.description)
        assertEquals(2, s.members.size)
    }

    @Test fun `what cannot be a group update is refused`() {
        assertNull(update(name = "   ").sanitized(), "no name")
        assertNull(update(name = "x".repeat(MAX_GROUP_NAME + 1)).sanitized())
        assertNull(update(groupId = "../etc").sanitized(), "the id becomes part of a chat id")
        assertNull(update(id = "").sanitized())
        assertNull(update(revision = 0).sanitized())
        assertNull(update(members = emptyList()).sanitized())
        assertNull(update(members = listOf(GroupMemberWire("not-an-id", true))).sanitized())
        assertNull(update(members = List(MAX_GROUP_MEMBERS + 1) { GroupMemberWire("%08d-1111-1111-1111-111111111111".format(it), it == 0) }).sanitized())
        assertNull(update(subjects = List(MAX_GROUP_MEMBERS + 1) { a }).sanitized())
    }

    @Test fun `oversized or doubled parts are cut, not trusted`() {
        val s = assertNotNull(update(
            description = "d".repeat(MAX_GROUP_DESCRIPTION + 50),
            photo = ByteArray(MAX_GROUP_PHOTO_BYTES + 1).b64(),
            members = listOf(GroupMemberWire(a, true), GroupMemberWire(b), GroupMemberWire(b, true)),
            subjects = listOf(b, "rubbish"),
        ).sanitized())
        assertEquals(MAX_GROUP_DESCRIPTION, s.description.length)
        assertNull(s.photo, "a photo that is too large is dropped")
        assertEquals(listOf(GroupMemberWire(a, true), GroupMemberWire(b)), s.members, "a person is in a group once; the first mention counts")
        assertEquals(listOf(b), s.subjects)
        assertNull(update(photo = "not base64 !!").sanitized()!!.photo)
    }
}
