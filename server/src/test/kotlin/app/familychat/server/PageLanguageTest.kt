package app.familychat.server

import app.familychat.protocol.AppRelease
import app.familychat.server.http.InvitePage
import app.familychat.server.http.pageLanguage
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The pages a browser shows — the invitation, a group's link, a call link, the download — speak the browser's language. */
class PageLanguageTest {
    private val release = AppRelease(26, "0.12.0", "ab".repeat(32), 111_000_000)
    private fun pages(lang: String) = listOf(
        InvitePage.render("ABCD-EFGH", release, lang), InvitePage.render("ABCD-EFGH", null, lang),
        InvitePage.group(release, lang), InvitePage.group(null, lang),
        InvitePage.call(release, lang), InvitePage.call(null, lang), InvitePage.download(release, lang))

    @Test fun `the language of a page is the first of the browser's that the pages have`() {
        assertEquals("pt", pageLanguage("pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7"))
        assertEquals("de", pageLanguage("de-AT"))
        assertEquals("de", pageLanguage("fr-FR,fr;q=0.9,de;q=0.8,en;q=0.7"))
        assertEquals("en", pageLanguage("en-GB,de;q=0.5"))
        assertEquals("pt", pageLanguage("de;q=0.3, PT-br;q=0.8"), "the one wanted most, not the one named first")
        assertEquals("en", pageLanguage("de;q=0, fr"), "a language that is ruled out is not taken")
        for (nothing in listOf(null, "", "*", "fr,ja;q=0.4", ";;;,,,", "x".repeat(100_000), "de".padStart(5000, ','))) assertEquals("en", pageLanguage(nothing), nothing?.take(20))
        assertEquals("de", pageLanguage("de;q=abc"), "a weight that cannot be read counts as none given")
    }

    @Test fun `the invitation is there in German and in Portuguese`() {
        val de = InvitePage.render("ABCD-EFGH", release, "de")
        for (words in listOf("<html lang=\"de\">", "Du bist zu Family Chat eingeladen", "In Family Chat öffnen", "Trotzdem installieren", "ABCD-EFGH", "familychat://invite/ABCD-EFGH", "href=\"/app/familychat.apk\"", "0.12.0"))
            assertTrue(de.contains(words), words)
        val pt = InvitePage.render("ABCD-EFGH", release, "pt")
        for (words in listOf("<html lang=\"pt-BR\">", "Você recebeu um convite para o Family Chat", "Abrir no Family Chat", "Instalar mesmo assim", "ABCD-EFGH"))
            assertTrue(pt.contains(words), words)
        val en = InvitePage.render("ABCD-EFGH", release)
        assertEquals(en, InvitePage.render("ABCD-EFGH", release, "en"))
        assertEquals(en, InvitePage.render("ABCD-EFGH", release, "xx"), "an unknown language is English")
        assertTrue(en.contains("<html lang=\"en\">")); assertTrue(en.contains("You are invited to Family Chat"))
    }

    @Test fun `no page is left half English`() {
        val english = listOf("You are invited", "Open in Family Chat", "You need the Family Chat app", "Download Family Chat", "Tap <b>", "This link is not complete",
            "Get Family Chat", "A private messenger", "Already installed", "Come back to this page", "Nobody is rung", "To join you need", "No app yet", ">Group<", ">Call<",
            "Video call", "Voice call", "Get the app", "is not in an app store", "ask the person who invited you")
        for (lang in listOf("de", "pt")) pages(lang).forEachIndexed { i, page -> for (e in english) assertFalse(page.contains(e), "$lang, page $i: $e") }
        // and the list is a true one: each of these is on some English page
        for (e in english) assertTrue(pages("en").any { it.contains(e) }, e)
    }

    @Test fun `the few lines a link's page runs are the same in every language`() {
        fun script(page: String) = page.substringAfter("<script>").substringBefore("</script>")
        for (lang in listOf("de", "pt")) {
            assertEquals(InvitePage.CALL_SCRIPT, script(InvitePage.call(release, lang)))
            assertEquals(InvitePage.GROUP_SCRIPT, script(InvitePage.group(release, lang)))
        }
        // which kind of call it is, is said in the page's language: the words wait in the page for the lines to pick one
        assertTrue(InvitePage.call(null, "de").contains("data-v=\"Videoanruf\"")); assertTrue(InvitePage.call(null, "de").contains("data-a=\"Sprachanruf\""))
        assertTrue(InvitePage.call(null, "en").contains("data-v=\"Video call\"")); assertTrue(InvitePage.call(null, "en").contains("data-a=\"Voice call\""))
        assertFalse(InvitePage.CALL_SCRIPT.contains("Video call"))
    }

    @Test fun `a browser set to German gets German, and whoever keeps a copy is told that it depends on that`() = withApp { h ->
        val de = h.http.get("/i/ABCD-EFGH") { header("Accept-Language", "de-DE,de;q=0.9,en;q=0.8") }
        assertTrue(de.bodyAsText().contains("Du bist zu Family Chat eingeladen"))
        assertEquals("de", de.headers["Content-Language"]); assertEquals("Accept-Language", de.headers["Vary"])
        val pt = h.http.get("/g/") { header("Accept-Language", "pt-BR") }
        assertTrue(pt.bodyAsText().contains("grupo do Family Chat")); assertEquals("pt-BR", pt.headers["Content-Language"])
        assertTrue(pt.headers["Content-Security-Policy"].orEmpty().contains("script-src 'sha256-${InvitePage.GROUP_SCRIPT_HASH}'"))
        val call = h.http.get("/c/") { header("Accept-Language", "de") }
        assertTrue(call.bodyAsText().contains("Family-Chat-Anruf"))
        val plain = h.http.get("/i/ABCD-EFGH")
        assertTrue(plain.bodyAsText().contains("You are invited to Family Chat")); assertEquals("en", plain.headers["Content-Language"])
    }
}
