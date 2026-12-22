package app.familychat.core.geo

import app.familychat.protocol.Position
/** A message of one's own in which one shares where one is, until [until]. */
data class LiveShare(val chatId: String, val messageId: String, val until: Long)

fun List<LiveShare>.activeAt(now: Long): List<LiveShare> = filter { it.until > now }
/** When the next of the sharings that still run ends; null if none runs. */
fun List<LiveShare>.nextEnd(now: Long): Long? = activeAt(now).minOfOrNull { it.until }

/** The sharings as text, one to a line, for keeping them while the app is not running. */
fun liveSharesText(list: List<LiveShare>): String = list.joinToString("\n") { "${it.until}\t${it.chatId}\t${it.messageId}" }
fun liveSharesFrom(text: String): List<LiveShare> = text.lines().mapNotNull { line ->
    val parts = line.split('\t')
    val until = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
    if (parts.size != 3 || parts[1].isEmpty() || parts[2].isEmpty()) null else LiveShare(parts[1], parts[2], until)
}

/**
 * Passes each new position on to the chats it is shared with: to each when it says something new there
 * ([liveDue]), and again with the next position if it did not go out. [send] says whether it went out.
 */
class LiveSender(private val clock: () -> Long, private val send: suspend (LiveShare, Position) -> Boolean) {
    private val last = HashMap<String, Pair<Position, Long>>()
    suspend fun onFix(shares: List<LiveShare>, position: Position) {
        val now = clock()
        last.keys.retainAll(shares.map { it.messageId }.toSet())
        for (s in shares.activeAt(now)) {
            val before = last[s.messageId]
            if (liveDue(before?.first, before?.second ?: 0, now, position) && send(s, position)) last[s.messageId] = position to now
        }
    }
}
