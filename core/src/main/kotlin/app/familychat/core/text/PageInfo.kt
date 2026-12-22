package app.familychat.core.text

import java.net.URI
import java.net.URISyntaxException

/** What a web page says about itself. [imageUrl] is always an http(s) address; [siteName] falls back to the host. */
data class PageInfo(val title: String, val description: String, val imageUrl: String?, val siteName: String)

private const val MAX_TITLE = 120
private const val MAX_DESCRIPTION = 200
private const val MAX_SCAN = 512 * 1024

private val META = Regex("""<meta\b([^>]{0,2000})>""", RegexOption.IGNORE_CASE)
private val ATTR = Regex("""([a-zA-Z:_-]{1,40})\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
private val TITLE = Regex("""<title\b[^>]{0,200}>(.{0,2000}?)</title\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val TAG = Regex("""<[^>]{0,500}>""")
private val ENTITY = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});""")
private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ndash" to "–", "mdash" to "—",
    "hellip" to "…", "auml" to "ä", "ouml" to "ö", "uuml" to "ü", "Auml" to "Ä", "Ouml" to "Ö", "Uuml" to "Ü", "szlig" to "ß",
    "ccedil" to "ç", "atilde" to "ã", "otilde" to "õ", "aacute" to "á", "eacute" to "é", "iacute" to "í", "oacute" to "ó", "uacute" to "ú",
    "acirc" to "â", "ecirc" to "ê", "ocirc" to "ô", "agrave" to "à", "laquo" to "«", "raquo" to "»", "copy" to "©", "reg" to "®")

/**
 * Reads from [html] (the page at [pageUrl]) what goes into the small preview under a link: Open Graph tags first,
 * then Twitter's, then the page's own title and description. Only the page's head is read. Null if the page has no
 * title or [pageUrl] is not a web address. Never fetches anything.
 */
fun pageInfo(html: String, pageUrl: String): PageInfo? {
    val page = try { URI(pageUrl.trim()) } catch (e: URISyntaxException) { return null }
    val scheme = page.scheme?.lowercase()
    val host = page.host ?: return null
    if (scheme != "http" && scheme != "https") return null

    val bodyAt = html.indexOf("<body", ignoreCase = true).let { if (it < 0) html.length else it }
    val head = html.substring(0, minOf(bodyAt, MAX_SCAN))
    val meta = HashMap<String, String>()
    for (m in META.findAll(head)) {
        var key: String? = null; var content: String? = null
        for (a in ATTR.findAll(m.groupValues[1])) {
            val value = a.groupValues[2].ifEmpty { a.groupValues[3].ifEmpty { a.groupValues[4] } }
            when (a.groupValues[1].lowercase()) {
                "property", "name" -> if (key == null) key = value.trim().lowercase()
                "content" -> content = value
            }
        }
        if (key != null && content != null && key !in meta) meta[key] = content
    }
    fun text(vararg keys: String): String = keys.firstNotNullOfOrNull { k -> meta[k]?.let(::clean)?.takeIf { it.isNotEmpty() } }.orEmpty()

    val title = text("og:title", "twitter:title").ifEmpty { TITLE.find(head)?.groupValues?.get(1)?.let { clean(TAG.replace(it, "")) }.orEmpty() }
    if (title.isEmpty()) return null
    val image = sequenceOf("og:image", "og:image:url", "og:image:secure_url", "twitter:image").mapNotNull { meta[it] }.mapNotNull { resolve(page, unescape(it).trim()) }.firstOrNull()
    return PageInfo(cut(title, MAX_TITLE), cut(text("og:description", "twitter:description", "description"), MAX_DESCRIPTION), image, text("og:site_name").let { cut(it, 60) }.ifEmpty { host })
}

private fun clean(raw: String): String = unescape(raw).replace(Regex("""\s+"""), " ").trim()

/** At most [max] places, with "…" where something was left off; never half of a character that takes two. */
private fun cut(s: String, max: Int): String {
    if (s.length <= max) return s
    var end = max - 1
    if (Character.isHighSurrogate(s[end - 1])) end--
    return s.substring(0, end) + "…"
}

private fun unescape(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
    val e = m.groupValues[1]
    when {
        e.startsWith("#x") || e.startsWith("#X") -> codePoint(e.substring(2).toIntOrNull(16))
        e.startsWith("#") -> codePoint(e.substring(1).toIntOrNull())
        else -> NAMED[e]
    } ?: m.value
}

private fun codePoint(cp: Int?): String? =
    if (cp == null || cp < 0x20 && cp != 0x0A && cp != 0x09 || cp in 0xD800..0xDFFF || cp > 0x10FFFF) null else String(Character.toChars(cp))

private fun resolve(page: URI, src: String): String? {
    if (src.isEmpty() || src.length > 2000) return null
    val uri = try { page.resolve(src) } catch (e: IllegalArgumentException) { return null }
    val scheme = uri.scheme?.lowercase()
    return if ((scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()) uri.toString() else null
}
