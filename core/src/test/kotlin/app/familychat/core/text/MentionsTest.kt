package app.familychat.core.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Calling someone by name in a group: "@Anna". */
class MentionsTest {
    private val people = listOf("a" to "Anna", "am" to "Anna Maria", "b" to "Ben", "all" to "all")

    @Test fun `what is typed after an at sign at the end is what is looked for`() {
        assertEquals("", mentionQuery("@"))
        assertEquals("An", mentionQuery("hello @An"))
        assertEquals("Anna M", mentionQuery("hello @Anna M"))
        assertEquals("b", mentionQuery("first line\n@b"))
        assertNull(mentionQuery("hello"))
        assertNull(mentionQuery("mail me at a@b"), "inside a word it is an address")
        assertNull(mentionQuery("@Anna\nnext line"), "the line is over")
        assertNull(mentionQuery("@" + "x".repeat(40)), "nobody is called that")
        assertNull(mentionQuery(""))
    }

    @Test fun `those whose name begins like that are offered`() {
        assertEquals(listOf("a", "am", "all"), mentionCandidates("a", people).map { it.first })
        assertEquals(listOf("am"), mentionCandidates("anna m", people).map { it.first })
        assertEquals(listOf("am"), mentionCandidates("mar", people).map { it.first }, "a later part of the name counts too")
        assertEquals(people, mentionCandidates("", people))
        assertEquals(emptyList(), mentionCandidates("zo", people))
        assertEquals(emptyList(), mentionCandidates("Anna Maria is", people))
        assertEquals(emptyList(), mentionCandidates("Anna ", people), "a whole name and a space: that one is written, nobody else is offered")
        assertEquals(listOf("am"), mentionCandidates("Anna M", people).map { it.first }, "going on with the longer name brings it back")
    }

    @Test fun `picking someone writes their name where the at sign was`() {
        assertEquals("hello @Anna Maria ", withMention("hello @An", "Anna Maria"))
        assertEquals("@Ben ", withMention("@", "Ben"))
        assertEquals("a@b and @Ben ", withMention("a@b and @be", "Ben"))
        assertEquals("no at sign", withMention("no at sign", "Ben"))
    }

    @Test fun `who is meant is read from the words as they are sent`() {
        assertEquals(listOf("am", "b"), mentionedIn("@Anna Maria and @Ben, look", people))
        assertEquals(listOf("a"), mentionedIn("@Anna, and Maria", people), "the longer name is not there")
        assertEquals(listOf("a"), mentionedIn("@anna is written small", people))
        assertEquals(listOf("all"), mentionedIn("@all dinner!", people))
        assertEquals(emptyList(), mentionedIn("Anna without the sign, mail@Ben.example, @Benny", people))
        assertEquals(listOf("b"), mentionedIn("@Ben @Ben @Ben", people), "once")
        assertEquals(emptyList(), mentionedIn("", people))
    }

    @Test fun `the names are found again where they stand, to be shown as names`() {
        assertEquals(listOf(0..10, 16..19), mentionRanges("@Anna Maria and @Ben, look", listOf("Anna", "Anna Maria", "Ben")))
        assertEquals(listOf(7..10), mentionRanges("@Benny @Ben", listOf("Ben")))
        assertEquals(emptyList(), mentionRanges("nothing here", listOf("Ben")))
        assertEquals(emptyList(), mentionRanges("@Ben", emptyList()))
    }
}
