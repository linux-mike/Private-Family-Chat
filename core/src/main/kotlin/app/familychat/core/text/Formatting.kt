package app.familychat.core.text

/** How a stretch of a message is shown. */
enum class Style { BOLD, ITALIC, STRIKE, MONO }

/** [style] for the characters from [start] (included) to [end] (not included) of [Styled.text]. */
data class Span(val start: Int, val end: Int, val style: Style)

/** A message as it is shown: the marks are gone, [spans] say what they meant. */
data class Styled(val text: String, val spans: List<Span>)

/** A web address in a text: [url] is what to open, [start] and [end] where it stands. */
data class Link(val start: Int, val end: Int, val url: String)

/**
 * Reads the marks people type around words, as WhatsApp does: `*bold*`, `_italic_`, `~struck~`, `` `code` `` and a
 * block between three backticks. A mark counts only where it hugs the words (no space right inside it) and stands
 * free of them outside (not in the middle of a word), and not across lines; inside code nothing else is read.
 * Everything else, and every mark without its partner, is shown as typed.
 */
fun styled(raw: String): Styled {
    if (raw.none { it == '*' || it == '_' || it == '~' || it == '`' }) return Styled(raw, emptyList())
    val out = StringBuilder(raw.length)
    val spans = ArrayList<Span>()
    // Marks inside a web address belong to the address.
    val keep = links(raw)
    parse(raw, 0, raw.length, out, spans, keep, 0)
    return Styled(out.toString(), spans)
}

private const val MAX_DEPTH = 8

private fun styleOf(c: Char) = when (c) { '*' -> Style.BOLD; '_' -> Style.ITALIC; '~' -> Style.STRIKE; else -> null }

private fun parse(raw: String, from: Int, to: Int, out: StringBuilder, spans: MutableList<Span>, keep: List<Link>, depth: Int) {
    var i = from
    while (i < to) {
        val c = raw[i]
        val inLink = keep.firstOrNull { i >= it.start && i < it.end }
        if (inLink != null) { val end = minOf(inLink.end, to); out.append(raw, i, end); i = end; continue }
        if (c == '`') {
            val fence = raw.startsWith("```", i)
            val mark = if (fence) "```" else "`"
            val close = raw.indexOf(mark, i + mark.length).takeIf { it in (i + mark.length + 1)..(to - mark.length) }
            if (close != null && (fence || '\n' !in raw.substring(i, close)) && opens(raw, i, i + mark.length, from)) {
                val at = out.length
                out.append(raw, i + mark.length, close)
                spans += Span(at, out.length, Style.MONO)
                i = close + mark.length
                continue
            }
        } else {
            val style = styleOf(c)
            if (style != null && depth < MAX_DEPTH && (i == from || free(raw[i - 1])) && i + 1 < to && !raw[i + 1].isWhitespace()) {
                val close = closing(raw, c, i + 1, to, keep)
                if (close != null && hasWords(raw, i + 1, close)) {
                    val at = out.length
                    parse(raw, i + 1, close, out, spans, keep, depth + 1)
                    spans += Span(at, out.length, style)
                    i = close + 1
                    continue
                }
            }
        }
        out.append(c); i++
    }
}

/** Code may open where it does not follow a letter or digit (the edge of what is being read counts as free). */
private fun opens(raw: String, at: Int, after: Int, from: Int): Boolean =
    (at == from || !raw[at - 1].isLetterOrDigit()) && after < raw.length

/** The partner of the mark [c] opened before [from]: hugging the words before it, free after it, on the same line. */
private fun closing(raw: String, c: Char, from: Int, to: Int, keep: List<Link>): Int? {
    var j = from
    while (j < to) {
        val ch = raw[j]
        if (ch == '\n') return null
        if (ch == c && j > from && !raw[j - 1].isWhitespace() && (j + 1 >= raw.length || free(raw[j + 1])) &&
            keep.none { j >= it.start && j < it.end }) return j
        j++
    }
    return null
}

/**
 * Whether a mark may stand next to [c] on its outer side: a blank, another mark, a bracket, a quote, a full stop and
 * the like, or a picture character. Not a letter or digit (`snake_case`, `2*3`), and not the signs that faces and
 * formulas are made of (`^_^`, `-_-`, a slash).
 */
private fun free(c: Char): Boolean {
    if (c.isWhitespace() || c == '*' || c == '_' || c == '~' || c.isSurrogate()) return true
    if (c == '/' || c == '\\' || c == '@' || c == '#' || c == '&' || c == '%') return false
    return when (Character.getType(c).toByte()) {
        Character.START_PUNCTUATION, Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION, Character.OTHER_SYMBOL -> true
        else -> false
    }
}

/** Marks need something between them that is more than signs: a letter, a digit or a picture character. */
private fun hasWords(raw: String, from: Int, to: Int): Boolean {
    for (i in from until to) { val c = raw[i]; if (c.isLetterOrDigit() || c.isSurrogate() || Character.getType(c).toByte() == Character.OTHER_SYMBOL) return true }
    return false
}

private val LINK = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"']+""")
private const val TRAILING = ".,;:!?)]}'\"…*~_"

/**
 * The web addresses in [text]: what starts with `http://`, `https://` or `www.`. Nothing else is ever made a link —
 * no other schemes, and no bare names that merely contain a dot.
 */
fun links(text: String): List<Link> {
    if (!text.contains("://") && !text.contains("www.", ignoreCase = true)) return emptyList()
    return LINK.findAll(text).mapNotNull { m ->
        var end = m.range.last + 1
        // What ends the sentence — or closes a mark — is not part of the address; a closing bracket is, if the
        // address opened one. (Counted once: nothing that is taken off here is an opening bracket.)
        val opened = m.value.count { it == '(' }
        var closed = m.value.count { it == ')' }
        while (end > m.range.first) {
            val last = text[end - 1]
            if (last !in TRAILING) break
            if (last == ')') { if (opened >= closed) break; closed-- }
            end--
        }
        val shown = text.substring(m.range.first, end)
        // "Http://" at the start of a sentence is the keyboard's doing; phones only open the kind written small
        val url = if (shown.startsWith("www.", ignoreCase = true)) "https://$shown" else shown.substringBefore("://").lowercase() + "://" + shown.substringAfter("://")
        val host = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.isEmpty() || (!host.contains('.') && !host.startsWith("localhost"))) null else Link(m.range.first, end, url)
    }.toList()
}

/** Whether a message with these words is a hit for what someone searches: in the words as shown, whatever the case. */
fun matches(body: String, query: String): Boolean {
    val q = query.trim()
    return q.isNotEmpty() && body.isNotEmpty() && styled(body).text.contains(q, ignoreCase = true)
}

/** Where [query] stands in [shown] (a text as it is shown), whatever the case; none for an empty query. */
fun occurrences(shown: String, query: String): List<IntRange> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    val found = ArrayList<IntRange>()
    var from = 0
    while (found.size < 200) {
        val at = shown.indexOf(q, from, ignoreCase = true)
        if (at < 0) break
        found += at until at + q.length
        from = at + q.length
    }
    return found
}

/**
 * A stretch of [shown] around the first place [query] stands in it, for a line in a list of hits: from a few words
 * before it, on one line, with "…" where the beginning was left out. The whole text if the hit is near its start.
 */
fun snippet(shown: String, query: String, lead: Int = 24): String {
    val flat = shown.replace('\n', ' ')
    val at = occurrences(flat, query).firstOrNull()?.first ?: return flat
    if (at <= lead) return flat
    var from = at - lead
    // not in the middle of a word, nor of a character that takes two places
    val space = flat.indexOf(' ', from)
    if (space in from until at) from = space + 1
    else if (Character.isLowSurrogate(flat[from])) from++
    return "…" + flat.substring(from)
}
