package app.familychat.core.text

/** Calling someone by name in a group: "@Anna". People are given as (user id, name as shown). */
private const val MAX_QUERY = 30

/** Where the "@" stands that the end of [draft] is still being typed after; -1 if there is none. */
private fun openAt(draft: String): Int {
    val at = draft.lastIndexOf('@')
    if (at < 0 || (at > 0 && !draft[at - 1].isWhitespace())) return -1   // "a@b" is an address, not a call
    val typed = draft.substring(at + 1)
    return if (typed.length > MAX_QUERY || typed.contains('\n')) -1 else at
}

/** What has been typed after an "@" at the end of [draft] — the beginning of a name, possibly nothing yet. Null: no name is being typed. */
fun mentionQuery(draft: String): String? = openAt(draft).takeIf { it >= 0 }?.let { draft.substring(it + 1) }

/** Those of [people] whose name, or a later part of it, begins with [query]. */
fun mentionCandidates(query: String, people: List<Pair<String, String>>): List<Pair<String, String>> {
    val q = query.trimStart()
    if (q.isEmpty()) return people
    // A whole name and a space after it: that person is written. (Going on with a longer name offers it again.)
    if (q.last() == ' ' && people.any { it.second.equals(q.trimEnd(), ignoreCase = true) }) return emptyList()
    return people.filter { (_, name) -> name.startsWith(q, ignoreCase = true) || name.split(' ').drop(1).any { it.startsWith(q, ignoreCase = true) } }
}

/** [draft] with [name] written where the "@" and the beginning of a name stood. */
fun withMention(draft: String, name: String): String {
    val at = openAt(draft)
    return if (at < 0) draft else draft.substring(0, at) + "@" + name + " "
}

/**
 * Whom a member of [group] can call by name: everybody at once ([everyone] is the word for that), and each of the
 * others whose name ([nameOf]) is known.
 */
fun mentionable(group: app.familychat.core.msg.Group, selfId: String, everyone: String, nameOf: (String) -> String?): List<Pair<String, String>> =
    listOf(app.familychat.protocol.MENTION_ALL to everyone) +
        group.members.filter { it.userId != selfId }.mapNotNull { m -> nameOf(m.userId)?.takeIf { it.isNotBlank() }?.let { m.userId to it } }

private fun Char.partOfName() = isLetterOrDigit() || this == '_'

/** Where "@name" stands in [text], for each of [names], the longest first: "@Anna Maria" is not "@Anna". */
private fun found(text: String, names: List<String>): List<Pair<IntRange, String>> {
    val out = ArrayList<Pair<IntRange, String>>()
    val byLength = names.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    var i = text.indexOf('@')
    while (i >= 0) {
        val free = i == 0 || !text[i - 1].partOfName()
        val name = if (!free) null else byLength.firstOrNull { n ->
            text.regionMatches(i + 1, n, 0, n.length, ignoreCase = true) && (i + 1 + n.length == text.length || !text[i + 1 + n.length].partOfName())
        }
        if (name != null) { out += (i..i + name.length) to name; i = text.indexOf('@', i + 1 + name.length) } else i = text.indexOf('@', i + 1)
    }
    return out
}

/** The ids of those of [people] whom [text] calls by name, in the order they are first called. */
fun mentionedIn(text: String, people: List<Pair<String, String>>): List<String> {
    val idOf = people.associate { (id, name) -> name.lowercase() to id }
    return found(text, people.map { it.second }).mapNotNull { idOf[it.second.lowercase()] }.distinct()
}

/** Where [text] calls one of [names] ("@" included), to show those places as names. */
fun mentionRanges(text: String, names: List<String>): List<IntRange> = found(text, names).map { it.first }
