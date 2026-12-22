package app.familychat.core.media

import app.familychat.protocol.AttachmentKind

/** How the phone is connected right now. */
enum class NetworkKind { WIFI, MOBILE, ROAMING, NONE }

/** The kinds of files a person can let load by themselves. */
enum class MediaClass { PHOTOS, AUDIO, VIDEOS, DOCUMENTS }

/** A file larger than this never loads by itself, whatever the rules say: it waits for a tap. */
const val AUTO_DOWNLOAD_MAX_BYTES = 100L * 1024 * 1024
/** Voice messages and video notes load whatever the rules say, up to this size (an hour of voice is about 11 MB). */
const val ALWAYS_LOADED_MAX_BYTES = 16L * 1024 * 1024

/**
 * Which received files load without a tap, per kind of connection. As it comes: photos on mobile data, everything
 * on Wi-Fi, nothing while roaming.
 */
data class AutoDownloadRules(
    val mobile: Set<MediaClass> = setOf(MediaClass.PHOTOS),
    val wifi: Set<MediaClass> = MediaClass.entries.toSet(),
    val roaming: Set<MediaClass> = emptySet(),
) {
    fun on(network: NetworkKind): Set<MediaClass> = when (network) {
        NetworkKind.WIFI -> wifi
        NetworkKind.MOBILE -> mobile
        NetworkKind.ROAMING -> roaming
        NetworkKind.NONE -> emptySet()
    }

    fun with(network: NetworkKind, classes: Set<MediaClass>): AutoDownloadRules = when (network) {
        NetworkKind.WIFI -> copy(wifi = classes)
        NetworkKind.MOBILE -> copy(mobile = classes)
        NetworkKind.ROAMING -> copy(roaming = classes)
        NetworkKind.NONE -> this
    }

    /** One line to keep in the settings: mobile|wifi|roaming, each a list of names. */
    fun written(): String = listOf(mobile, wifi, roaming).joinToString("|") { set -> set.sortedBy { it.ordinal }.joinToString(",") { it.name } }

    companion object {
        /** Reads what [written] wrote. Anything else gives the rules as they come. */
        fun parse(text: String?): AutoDownloadRules {
            val parts = text?.split('|') ?: return AutoDownloadRules()
            if (parts.size != 3) return AutoDownloadRules()
            fun classes(s: String) = s.split(',').mapNotNull { name -> MediaClass.entries.firstOrNull { it.name == name } }.toSet()
            return AutoDownloadRules(classes(parts[0]), classes(parts[1]), classes(parts[2]))
        }
    }
}

/** The kind a file counts as in the rules. A voice message or video note is none of them: those always load. */
fun mediaClass(kind: AttachmentKind, round: Boolean, mime: String): MediaClass? = when {
    kind == AttachmentKind.VOICE || round -> null
    kind == AttachmentKind.IMAGE -> MediaClass.PHOTOS
    kind == AttachmentKind.VIDEO -> MediaClass.VIDEOS
    mime.trim().lowercase().startsWith("audio/") -> MediaClass.AUDIO
    else -> MediaClass.DOCUMENTS
}

/** Whether a received file is fetched without a tap. */
fun downloadsByItself(kind: AttachmentKind, round: Boolean, mime: String, size: Long, network: NetworkKind, rules: AutoDownloadRules): Boolean {
    if (network == NetworkKind.NONE || size > AUTO_DOWNLOAD_MAX_BYTES) return false
    val cls = mediaClass(kind, round, mime)
        // A voice message or video note — unless it is far larger than any real one: then it is what it weighs.
        ?: if (size <= ALWAYS_LOADED_MAX_BYTES) return true else if (kind == AttachmentKind.VOICE) MediaClass.AUDIO else MediaClass.VIDEOS
    return cls in rules.on(network)
}
