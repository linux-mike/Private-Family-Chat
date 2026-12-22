package app.familychat.core.net

import app.familychat.core.msg.shownPreview
import app.familychat.protocol.LinkPreview
import app.familychat.protocol.b64
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreviewFetcherTest {
    private val asked = ArrayList<String>()
    private val web = HashMap<String, Fetched>()
    private fun html(s: String, type: String = "text/html; charset=utf-8") = Fetched.Body(type, s.toByteArray())
    private val page = """<html><head><title>Plum cake</title><meta property="og:description" content="Grandma's recipe.">
        <meta property="og:image" content="/img/cake.jpg"><meta property="og:site_name" content="Recipes"></head><body>…</body></html>"""
    private val fetcher = PreviewFetcher(get = { url, _ -> asked += url; web[url] }, thumbnail = { bytes -> thumb(bytes) })
    private fun thumb(of: ByteArray) = ByteArray(of.size / 100) { 7 }.b64()
    private fun preview(url: String) = runBlocking { fetcher.preview(url) }

    @Test fun `a page becomes a preview with its title, description, site and a small picture`() {
        web["https://example.org/cake"] = html(page)
        web["https://example.org/img/cake.jpg"] = Fetched.Body("image/jpeg", ByteArray(5000))
        assertEquals(LinkPreview("https://example.org/cake", "Plum cake", "Grandma's recipe.", "Recipes", thumb(ByteArray(5000))), preview("https://example.org/cake"))
    }

    @Test fun `without a picture, or with one that is no picture, the preview has none`() {
        web["https://example.org/cake"] = html(page)
        assertNull(preview("https://example.org/cake")!!.image)
        web["https://example.org/img/cake.jpg"] = html("<html>not found</html>")
        assertNull(preview("https://example.org/cake")!!.image)
    }

    @Test fun `no preview for what is not a page, has no title, or cannot be fetched`() {
        web["https://example.org/file.pdf"] = Fetched.Body("application/pdf", ByteArray(100))
        web["https://example.org/empty"] = html("<html><head></head><body>hello</body></html>")
        assertNull(preview("https://example.org/file.pdf"))
        assertNull(preview("https://example.org/empty"))
        assertNull(preview("https://example.org/gone"))
    }

    @Test fun `a page moved elsewhere is followed, and the preview still names the address that was written`() {
        web["http://example.org/c"] = Fetched.Moved("https://example.org/cake")
        web["https://example.org/cake"] = Fetched.Moved("/cake/")
        web["https://example.org/cake/"] = html(page)
        val p = preview("http://example.org/c")!!
        assertEquals("http://example.org/c", p.url)
        assertEquals("Plum cake", p.title)
        // the picture's address is read against where the page really is
        assertTrue("https://example.org/img/cake.jpg" in asked)
    }

    @Test fun `being sent round in circles ends after a few steps`() {
        for (i in 0..20) web["https://example.org/$i"] = Fetched.Moved("https://example.org/${i + 1}")
        assertNull(preview("https://example.org/0"))
        assertTrue(asked.size <= 6, "asked ${asked.size} times")
    }

    @Test fun `nothing inside the home network is fetched, not directly and not by being sent there`() {
        for (inside in listOf("http://localhost/admin", "http://127.0.0.1:8080/", "http://192.168.1.1/", "http://10.0.0.7/x", "http://172.16.5.5/", "http://169.254.169.254/latest",
            "http://[::1]/", "http://router.local/", "http://nas.lan/", "http://printer/", "http://0.0.0.0/", "http://100.64.1.1/", "http://2130706433/", "http://0x7f.0.0.1/", "http://017700000001/", "http://0177.0.0.1/", "http://127.1/", "http://1.2.3.4.5/", "ftp://example.org/x", "http://user:pw@example.org/")) {
            assertFalse(mayFetch(inside), inside)
            assertNull(preview(inside), inside)
        }
        assertTrue(asked.isEmpty())
        web["https://example.org/trap"] = Fetched.Moved("http://192.168.1.1/reboot")
        assertNull(preview("https://example.org/trap"))
        assertEquals(listOf("https://example.org/trap"), asked)
        assertTrue(mayFetch("https://example.org/cake")); assertTrue(mayFetch("http://172.32.0.1/")); assertTrue(mayFetch("https://www.exämple.org/"))
    }

    @Test fun `a name that leads into the home network is refused, whatever kind of address it has`() {
        fun addr(s: String) = java.net.InetAddress.getByName(s)   // numbers only: nothing is looked up
        for (inside in listOf("10.1.2.3", "192.168.1.1", "172.20.0.1", "127.0.0.1", "169.254.1.1", "100.100.1.5", "0.0.0.0", "224.0.0.1", "255.255.255.255",
            "::1", "::", "fe80::1", "fd00::1", "fc00::1", "fec0::1", "ff02::1", "::ffff:192.168.1.1", "64:ff9b::c0a8:101")) assertTrue(isInside(addr(inside)), inside)
        for (outside in listOf("93.184.216.34", "172.32.0.1", "100.128.0.1", "2606:2800:220:1::1", "64:ff9b::5db8:d822")) assertFalse(isInside(addr(outside)), outside)
    }

    @Test fun `a picture that cannot be made small costs the picture, not the preview`() {
        web["https://example.org/cake"] = html(page)
        web["https://example.org/img/cake.jpg"] = Fetched.Body("image/png", ByteArray(5000))
        val running = PreviewFetcher(get = { url, _ -> web[url] }, thumbnail = { throw OutOfMemoryError("a picture a million pixels long") })
        val p = runBlocking { running.preview("https://example.org/cake") }!!
        assertEquals("Plum cake", p.title)
        assertNull(p.image)
    }

    @Test fun `reading a page is not done on the thread that asked`() {
        web["https://example.org/cake"] = html(page)
        web["https://example.org/img/cake.jpg"] = Fetched.Body("image/jpeg", ByteArray(5000))
        var worker: Thread? = null
        val running = PreviewFetcher(get = { url, _ -> web[url] }, thumbnail = { worker = Thread.currentThread(); null })
        runBlocking { running.preview("https://example.org/cake") }
        assertTrue(worker != null && worker != Thread.currentThread(), "a large page must not hold up the screen")
    }

    @Test fun `a page says in which letters it is written`() {
        web["https://example.org/de"] = Fetched.Body("text/html; charset=ISO-8859-1", "<html><head><title>Käsekuchen</title></head></html>".toByteArray(Charsets.ISO_8859_1))
        web["https://example.org/odd"] = Fetched.Body("text/html; charset=no-such-letters", "<html><head><title>Käsekuchen</title></head></html>".toByteArray())
        assertEquals("Käsekuchen", preview("https://example.org/de")!!.title)
        assertEquals("Käsekuchen", preview("https://example.org/odd")!!.title)
    }
}

class ShownPreviewTest {
    private val p = LinkPreview("https://example.org/cake", "Plum cake")
    private fun msg(body: String, deleted: Boolean = false) =
        app.familychat.core.msg.ChatMessage("m", "bob", true, body, 1, null, app.familychat.core.msg.MsgStatus.SENT, preview = p, deleted = deleted)

    @Test fun `a preview shows while its address stands in the words`() {
        assertEquals(p, msg("Look: https://example.org/cake !").shownPreview())
    }

    @Test fun `after an edit that took the address out, or for another address, nothing shows`() {
        assertNull(msg("Look, no address").shownPreview())
        assertNull(msg("https://example.org/pie").shownPreview())
        assertNull(msg("https://example.org/cake", deleted = true).shownPreview())
    }
}
