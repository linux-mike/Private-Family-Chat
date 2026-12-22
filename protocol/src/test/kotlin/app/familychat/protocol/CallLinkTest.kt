package app.familychat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A call link: what it carries, and what the server is told of it. */
class CallLinkTest {
    @Test fun `whoever is in a room shows that they have its link, and only they are believed`() {
        val link = CallLink("3f2a9c1e-5b7d-4e8a-9f01-23456789abcd", video = true)
        val anna = "11111111-1111-4111-8111-111111111111"; val ben = "22222222-2222-4222-8222-222222222222"; val cleo = "33333333-3333-4333-8333-333333333333"
        assertTrue(Regex("[0-9a-f]{64}").matches(link.proof(anna)), link.proof(anna))
        assertEquals(link.proof(anna), link.copy(video = false).proof(anna.uppercase()), "the same room, the same person")
        assertNotEquals(link.proof(anna), link.proof(ben), "it fits one person only")
        assertNotEquals(link.proof(anna), CallLink.new(true).proof(anna), "and one room only")
        assertNotEquals(link.key(), link.proof(anna))
        val here = RoomPresence("c", listOf(anna, ben, cleo, "dora"), mapOf(anna to link.proof(anna), ben to link.proof(anna), cleo to "", "dora" to "x"))
        assertEquals(listOf(anna), here.proven(link))
        assertEquals(emptyList(), RoomPresence("c", listOf(anna)).proven(link), "listed by the server, and nothing to show for it")
    }

    private val room = "3f2a9c1e-5b7d-4e8a-9f01-23456789abcd"
    private val video = CallLink(room, video = true)
    private val voice = CallLink(room, video = false)

    @Test fun `the link carries the room and the kind of call, and is read back in any of its forms`() {
        assertEquals("3f2a9c1e5b7d4e8a9f0123456789abcdv", video.code())
        assertEquals("3f2a9c1e5b7d4e8a9f0123456789abcda", voice.code())
        assertEquals("https://chat.example.org/c/#3f2a9c1e5b7d4e8a9f0123456789abcdv", video.link("https://chat.example.org/"))
        for (form in listOf(video.code(), video.link("https://chat.example.org"), "familychat://call/${video.code()}", "familychat://call#${video.code()}",
            "  ${video.link("https://chat.example.org")} \n", video.code().uppercase().dropLast(1) + "v"))
            assertEquals(video, CallLink.decode(form), form)
        assertEquals(voice, CallLink.decode(voice.code()))
    }

    @Test fun `nonsense is no call link`() {
        for (bad in listOf("", "hello", "https://chat.example.org/c/#", "3f2a9c1e5b7d4e8a9f0123456789abcd", "3f2a9c1e5b7d4e8a9f0123456789abcdx",
            "3f2a9c1e5b7d4e8a9f0123456789abcgv", "3f2a9c1e5b7d4e8a9f0123456789abcdvv", "v".repeat(33), "a".repeat(5000)))
            assertNull(CallLink.decode(bad), bad)
    }

    @Test fun `a link in a chat is a call link only if it is one of this server`() {
        val link = video.link("https://chat.example.org")
        assertEquals(video, CallLink.own(link, "https://chat.example.org/"))
        assertEquals(video, CallLink.own("familychat://call/${video.code()}", "https://chat.example.org"))
        assertNull(CallLink.own(link, "https://other.example.org"))
        assertNull(CallLink.own("https://chat.example.org.evil.example/c/#${video.code()}", "https://chat.example.org"))
        assertNull(CallLink.own("https://chat.example.org/g/#${video.code()}", "https://chat.example.org"))
        assertNull(CallLink.own(video.code(), "https://chat.example.org"), "a bare code in a chat is just letters")
    }

    @Test fun `the server is told a name for the room that does not give the room away`() {
        val key = video.key()
        assertTrue(Regex("[0-9a-f]{64}").matches(key), key)
        assertEquals(key, voice.key(), "the same room, with or without picture")
        assertTrue(!key.contains(room.replace("-", "").take(12)))
        assertNotEquals(key, CallLink("3f2a9c1e-5b7d-4e8a-9f01-23456789abce", true).key())
    }

    @Test fun `every new link is another room, and one that is read back`() {
        val a = CallLink.new(video = true); val b = CallLink.new(video = false)
        assertNotEquals(a.roomId, b.roomId)
        assertTrue(a.video && !b.video)
        assertEquals(a, CallLink.decode(a.code()))
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(a.roomId), a.roomId)
    }
}
