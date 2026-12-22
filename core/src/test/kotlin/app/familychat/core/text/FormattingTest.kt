package app.familychat.core.text

import kotlin.test.Test
import kotlin.test.assertEquals

/** The marks people type around words, as WhatsApp reads them. */
class FormattingTest {
    private fun spans(raw: String) = styled(raw).spans.map { Triple(it.style, it.start, it.end) }.toSet()
    private fun plain(raw: String) = assertEquals(raw, styled(raw).also { assertEquals(emptyList(), it.spans, raw) }.text)

    @Test fun `stars make bold, and are not shown`() {
        val s = styled("*hi*")
        assertEquals("hi", s.text)
        assertEquals(setOf(Triple(Style.BOLD, 0, 2)), spans("*hi*"))
        assertEquals("a b c", styled("a *b* c").text)
        assertEquals(setOf(Triple(Style.BOLD, 2, 3)), spans("a *b* c"))
    }

    @Test fun `underscores, tildes and backticks`() {
        assertEquals("x y z", styled("_x_ ~y~ `z`").text)
        assertEquals(setOf(Triple(Style.ITALIC, 0, 1), Triple(Style.STRIKE, 2, 3), Triple(Style.MONO, 4, 5)), spans("_x_ ~y~ `z`"))
    }

    @Test fun `marks can sit inside each other`() {
        assertEquals("both", styled("*_both_*").text)
        assertEquals(setOf(Triple(Style.BOLD, 0, 4), Triple(Style.ITALIC, 0, 4)), spans("*_both_*"))
        assertEquals("one two three", styled("*one _two_ three*").text)
        assertEquals(setOf(Triple(Style.BOLD, 0, 13), Triple(Style.ITALIC, 4, 7)), spans("*one _two_ three*"))
    }

    @Test fun `several words, and punctuation around them`() {
        assertEquals("(really important!)", styled("(*really important*!)").text)
        assertEquals(setOf(Triple(Style.BOLD, 1, 17)), spans("(*really important*!)"))
        assertEquals("yes, no", styled("*yes*, _no_").text)
    }

    @Test fun `what only looks like a mark stays as it is`() {
        plain("snake_case_name")
        plain("2*3*4")
        plain("* not bold *")
        plain("*open")
        plain("closed*")
        plain("**")
        plain("* *")
        plain("a*b* c")       // a mark in the middle of a word opens nothing
        plain("*a*b")         // …and closes nothing
        plain("*a\nb*")       // not across lines
        plain("")
    }

    @Test fun `inside code nothing else is read`() {
        assertEquals("*a* _b_", styled("`*a* _b_`").text)
        assertEquals(setOf(Triple(Style.MONO, 0, 7)), spans("`*a* _b_`"))
    }

    @Test fun `three backticks keep a block as typed, over lines too`() {
        val s = styled("see:\n```val x = 1\n*y*```")
        assertEquals("see:\nval x = 1\n*y*", s.text)
        assertEquals(setOf(Triple(Style.MONO, 5, 18)), spans("see:\n```val x = 1\n*y*```"))
    }

    @Test fun `an unfinished mark does not hide a later finished one`() {
        assertEquals("a *b", styled("*a *b*").text)   // the first star finds the last: one bold run
        assertEquals(setOf(Triple(Style.BOLD, 0, 4)), spans("*a *b*"))
        assertEquals("_a b", styled("_a *b*").text)
        assertEquals(setOf(Triple(Style.BOLD, 3, 4)), spans("_a *b*"))
    }

    @Test fun `emoji and other long characters keep their place`() {
        val s = styled("😀 *ok* 👍")
        assertEquals("😀 ok 👍", s.text)
        assertEquals(setOf(Triple(Style.BOLD, 3, 5)), spans("😀 *ok* 👍"))
    }

    @Test fun `web addresses are found, without what follows them`() {
        assertEquals(listOf("https://example.org/a?b=1"), links("look: https://example.org/a?b=1, nice").map { it.url })
        assertEquals(listOf("https://www.example.org"), links("www.example.org.").map { it.url })
        assertEquals(listOf(6 to 25), links("look: https://example.org now").map { it.start to it.end })
        assertEquals(emptyList(), links("no.dots here, v1.2 and e.g. this").map { it.url })
        assertEquals(emptyList(), links("javascript:alert(1) file:///etc/passwd").map { it.url })
        assertEquals(listOf("http://a.example/x_(y)"), links("(http://a.example/x_(y))").map { it.url })
    }

    @Test fun `a web address is not torn apart by marks`() {
        val s = styled("https://example.org/a_b_c and _it_")
        assertEquals("https://example.org/a_b_c and it", s.text)
        assertEquals(setOf(Triple(Style.ITALIC, 30, 32)), spans("https://example.org/a_b_c and _it_"))
    }

    @Test fun `a search finds words whatever their case, in what is shown`() {
        assertEquals(true, matches("Wir essen um Sieben", "sieben"))
        assertEquals(true, matches("Até AMANHÃ, mãe", "amanhã"))
        assertEquals(true, matches("Ärger mit dem Öl", "ärger"))
        assertEquals(true, matches("so *very* nice", "very nice"))   // the stars are not part of the words
        assertEquals(false, matches("so *very* nice", "*very*"))
        assertEquals(false, matches("anything", "  "))
        assertEquals(false, matches("", "x"))
        assertEquals(listOf(0..1, 6..7), occurrences("ab cd AB", "ab"))
        assertEquals(emptyList(), occurrences("ab", ""))
    }

    @Test fun `a hit far into a long message is shown with the words just before it`() {
        assertEquals("short and sweet", snippet("short and sweet", "sweet"))
        val long = "We talked about so many things on Sunday and in the end the cake was the best part"
        assertEquals("…and in the end the cake was the best part", snippet(long, "CAKE"))
        assertEquals("line one line two", snippet("line one\nline two", "two"))
        assertEquals("no hit here", snippet("no hit here", "zzz"))
        assertEquals("…😀😀😀😀😀😀😀😀😀😀😀😀needle", snippet("😀".repeat(30) + "needle", "needle"))
        // the cut would fall into the middle of a face: it moves on to the next whole one
        assertEquals("…" + "😀".repeat(11) + "xneedle", snippet("😀".repeat(30) + "xneedle", "needle"))
    }

    @Test fun `a mark right after a web address closes, and is not part of the address`() {
        val s = styled("*https://example.org*")
        assertEquals("https://example.org", s.text)
        assertEquals(setOf(Triple(Style.BOLD, 0, 19)), spans("*https://example.org*"))
        assertEquals(listOf("https://example.org"), links(s.text).map { it.url })
        assertEquals("Termin morgen https://example.org", styled("*Termin morgen https://example.org*").text)
        assertEquals("https://old.example", styled("~https://old.example~").text)
        assertEquals(listOf("https://example.org"), links("see https://example.org* and").map { it.url })
    }

    @Test fun `faces made of marks stay faces`() {
        plain("*_*")
        plain("*-*")
        plain("^_^ ja ^_^")
        plain(":*:*")
        plain("-_- no _-_")
        plain("a/*b*/c")
        // but a face inside real marks is fine
        assertEquals("😀", styled("*😀*").text)
        assertEquals("so ^_^", styled("*so ^_^*").text)
    }

    @Test fun `marks stand free after brackets, quotes and faces too`() {
        assertEquals("\"no\"", styled("\"*no*\"").text)
        assertEquals("¿qué?", styled("¿*qué*?").text)
        assertEquals("😀hi", styled("😀*hi*").text)
        assertEquals("a: b", styled("a: *b*").text)
    }

    @Test fun `the kind of address is read whatever its case`() {
        assertEquals(listOf("http://example.org/Path"), links("Http://example.org/Path").map { it.url })
        assertEquals(listOf("https://Example.org"), links("HTTPS://Example.org").map { it.url })
        assertEquals(listOf("https://WWW.example.org"), links("WWW.example.org").map { it.url })
    }

    @Test fun `a message built to be slow is read quickly`() {
        val brackets = "http://a.b" + ")".repeat(16_000)
        val stars = "*a ".repeat(5_000)
        val start = System.nanoTime()
        repeat(3) { links(brackets); styled(brackets); styled(stars) }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(true, ms < 1500, "took $ms ms")
        assertEquals(listOf("http://a.b"), links(brackets).map { it.url })
    }
}
