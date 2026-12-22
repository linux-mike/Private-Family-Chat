package app.familychat.core.chats

/**
 * What its owner has set for one chat. All of it stays on this phone: nobody else learns that a chat was archived,
 * pinned, muted or marked unread.
 */
data class ChatPrefs(
    /** Out of the list, under "Archived" — and it stays there when a message arrives. */
    val archived: Boolean = false,
    /** When it was pinned to the top of the list; null if it is not. */
    val pinnedAt: Long? = null,
    /** No notifications until then; [MUTED_ALWAYS] for good. Null: not muted. */
    val mutedUntil: Long? = null,
    /** Marked by hand as "read it later"; opening the chat takes the mark off. */
    val markedUnread: Boolean = false,
)

const val MUTED_ALWAYS = Long.MAX_VALUE
const val MAX_PINNED_CHATS = 3
/** The list every phone has from the start; its chats are picked like those of any other list. */
const val FAVOURITES = "favourites"

enum class Mute(val millis: Long?) { EIGHT_HOURS(8 * 3_600_000L), ONE_WEEK(7 * 24 * 3_600_000L), ALWAYS(null) }

fun muteUntil(choice: Mute, now: Long): Long = choice.millis?.let { now + it } ?: MUTED_ALWAYS

fun ChatPrefs.muted(now: Long): Boolean = mutedUntil != null && mutedUntil > now
/** Whether a message in this chat makes the phone ring or show a notification. */
/** [mentioned]: the message calls this phone's owner by name — that gets through a muted chat (not an archived one). */
fun ChatPrefs.notifies(now: Long, mentioned: Boolean = false): Boolean = !archived && (mentioned || !muted(now))
/** Pinned to the top. An archived chat is not: it is not in the list at all. */
val ChatPrefs.pinned: Boolean get() = pinnedAt != null && !archived

fun pinnedCount(all: Collection<ChatPrefs>): Int = all.count { it.pinned }
fun mayPin(all: Collection<ChatPrefs>): Boolean = pinnedCount(all) < MAX_PINNED_CHATS

/** What the list is narrowed to. */
sealed interface ChatFilter {
    data object All : ChatFilter
    data object Unread : ChatFilter
    data object Groups : ChatFilter
    /** One of the owner's lists, or [FAVOURITES]. */
    data class InList(val id: String) : ChatFilter
}

/** One chat with what the list needs to know to place it. [order] grows with every message. */
data class ListedChat<T>(val chat: T, val id: String, val order: Long, val unread: Int, val isGroup: Boolean, val prefs: ChatPrefs, val lists: Set<String>) {
    val showsUnread: Boolean get() = unread > 0 || prefs.markedUnread
}

/** The list as shown: [chats] in order, and what is archived (newest first) with how many of those have something unread. */
data class Arranged<T>(val chats: List<ListedChat<T>>, val archived: List<ListedChat<T>>, val archivedUnread: Int)

fun <T> arrange(all: List<ListedChat<T>>, filter: ChatFilter): Arranged<T> {
    val (archived, listed) = all.partition { it.prefs.archived }
    val shown = listed.filter {
        when (filter) {
            ChatFilter.All -> true
            ChatFilter.Unread -> it.showsUnread
            ChatFilter.Groups -> it.isGroup
            is ChatFilter.InList -> filter.id in it.lists
        }
    }
    val (pinned, others) = shown.partition { it.prefs.pinned }
    return Arranged(
        chats = pinned.sortedByDescending { it.prefs.pinnedAt } + others.sortedByDescending { it.order },
        archived = archived.sortedByDescending { it.order },
        archivedUnread = archived.count { it.showsUnread },
    )
}

/** How many chats have something unread — the number on the Chats tab. Archived ones are not counted. */
fun unreadChats(all: List<ListedChat<*>>): Int = all.count { !it.prefs.archived && it.showsUnread }

/** The chats on screen: in the archive the archived ones, otherwise those the filter lets through. Only these can be picked. */
fun <T> Arranged<T>.shown(archivedView: Boolean): List<ListedChat<T>> = if (archivedView) archived else chats

/** Of the chats that were [picked], those that are still on screen. */
fun <T> stillPicked(picked: Set<String>, shown: List<ListedChat<T>>): Set<String> = shown.mapNotNullTo(HashSet()) { it.id.takeIf { id -> id in picked } }
