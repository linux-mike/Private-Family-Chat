package app.familychat.core.media

/**
 * The viewer leafs through the photos and videos of a chat, and that list changes while it is open (something
 * arrives, something is deleted). This is the page to be on afterwards: the one with the picture shown before
 * ([shownKey], then on page [shownIndex]), or, if that has gone, the one that took its place.
 */
fun pageAfterChange(keys: List<String>, shownKey: String?, shownIndex: Int): Int {
    val same = keys.indexOf(shownKey)
    return if (same >= 0) same else shownIndex.coerceIn(0, (keys.size - 1).coerceAtLeast(0))
}

/**
 * Whether a touch on a photo in the viewer belongs to the photo (zooming it, moving it around while zoomed) and
 * not to leafing on to the next one.
 */
fun pictureTakesTouch(scale: Float, fingers: Int): Boolean = scale > 1f || fingers > 1

enum class SaveOutcome { ALL, SOME, NONE }

/** What saving several files to the phone's gallery came to. [notHere]: not loaded onto this phone yet. */
data class SaveCount(val saved: Int, val failed: Int, val notHere: Int) {
    val asked: Int get() = saved + failed + notHere
    val outcome: SaveOutcome get() = when (saved) { 0 -> SaveOutcome.NONE; asked -> SaveOutcome.ALL; else -> SaveOutcome.SOME }
}
