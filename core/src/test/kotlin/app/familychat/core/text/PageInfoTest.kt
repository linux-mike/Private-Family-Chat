package app.familychat.core.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a web page says about itself, for the small preview under a link. */
class PageInfoTest {
    private val url = "https://www.example.org/news/today.html"

    @Test fun `open graph tags are read, whatever the order of their attributes and quotes`() {
        val html = """
            <html><head>
            <meta property="og:title" content="Cake &amp; Coffee">
            <meta content='The best &quot;Sunday&quot; cake' property='og:description'/>
            <META PROPERTY="og:image" CONTENT="https://img.example.org/cake.jpg">
            <meta property="og:site_name" content="Example News">
            <title>ignored when og:title is there</title>
            </head><body></body></html>
        """.trimIndent()
        assertEquals(PageInfo("Cake & Coffee", "The best \"Sunday\" cake", "https://img.example.org/cake.jpg", "Example News"), pageInfo(html, url))
    }

    @Test fun `without open graph the title and the description of the page are taken`() {
        val html = "<head><title>\n  Plain &#39;old&#x27; page \n</title><meta name=\"description\" content=\"Says what it is\"></head>"
        assertEquals(PageInfo("Plain 'old' page", "Says what it is", null, "www.example.org"), pageInfo(html, url))
    }

    @Test fun `twitter tags are a second choice`() {
        val html = "<meta name=\"twitter:title\" content=\"Tweeted\"><meta name=\"twitter:image\" content=\"/pic.png\">"
        assertEquals(PageInfo("Tweeted", "", "https://www.example.org/pic.png", "www.example.org"), pageInfo(html, url))
    }

    @Test fun `a picture's address is completed from the page's own`() {
        fun image(src: String) = pageInfo("<title>t</title><meta property=\"og:image\" content=\"$src\">", url)?.imageUrl
        assertEquals("https://www.example.org/img/a.jpg", image("/img/a.jpg"))
        assertEquals("https://www.example.org/news/a.jpg", image("a.jpg"))
        assertEquals("https://cdn.example.org/a.jpg", image("//cdn.example.org/a.jpg"))
        assertNull(image("data:image/png;base64,AAAA"))
        assertNull(image("javascript:alert(1)"))
        assertNull(image("file:///etc/passwd"))
        assertNull(image("ht tp://broken"))
    }

    @Test fun `a page that says nothing gives no preview`() {
        assertNull(pageInfo("<html><body>hello</body></html>", url))
        assertNull(pageInfo("", url))
        assertNull(pageInfo("<title>   </title>", url))
    }

    @Test fun `long texts are cut and line breaks removed`() {
        val info = pageInfo("<title>${"word ".repeat(100)}</title><meta name=\"description\" content=\"line one\nline   two\">", url)!!
        assertEquals(120, info.title.length)
        assertEquals(true, info.title.endsWith("…"))
        assertEquals("line one line two", info.description)
    }

    @Test fun `tags in the body are not read, and markup inside a title is not shown`() {
        val html = "<head><title>Real <b>title</b></title></head><body><meta property=\"og:title\" content=\"Planted in a comment\"></body>"
        assertEquals("Real title", pageInfo(html, url)?.title)
    }

    @Test fun `only web pages have a preview`() {
        assertNull(pageInfo("<title>t</title>", "ftp://example.org/x"))
        assertNull(pageInfo("<title>t</title>", "not a url"))
    }

    @Test fun `a huge or broken page does not hang or throw`() {
        val junk = "<meta ".repeat(50_000) + "<title>still fine</title>"
        assertEquals("still fine", pageInfo(junk, url)?.title)
        assertNull(pageInfo("<title>never closed", url))
        assertNull(pageInfo("<meta property=\"og:title\" content=\"unterminated", url))
    }
}
