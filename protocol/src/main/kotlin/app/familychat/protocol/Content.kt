package app.familychat.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable enum class ReceiptKind { DELIVERED, READ }

@Serializable enum class AttachmentKind { IMAGE, VIDEO, VOICE, FILE }

/**
 * Where an encrypted file is and how to open it. Travels inside the encrypted message; the server only ever sees [mediaId].
 * Everything here is written by the sender, so a receiver uses [sanitized] and never the raw value.
 */
@Serializable
data class Attachment(
    val mediaId: String,
    /** 64 bytes: AES-256 key, then HMAC-SHA-256 key. */
    val key: B64,
    /** SHA-256 of the encrypted file as stored on the server. */
    val digest: B64,
    /** Size of the original file in bytes. */
    val size: Long,
    val kind: AttachmentKind,
    val mime: String,
    val fileName: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    /** A very small JPEG shown until the file is loaded. */
    val preview: B64? = null,
    /**
     * A short round video recorded in the chat, since 0.9.2. Older apps do not know it and show an ordinary video.
     * Left out of everything else, so that other files are written exactly as before.
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val round: Boolean = false,
    /**
     * A voice message's sound as a row of bars, one byte each (0 silent to 255 loudest), since 0.9.5. Older apps
     * leave it aside and draw a plain line.
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val waveform: B64? = null,
) {
    /** A copy that is safe to store and show, or null if the attachment cannot be used at all. */
    fun sanitized(): Attachment? {
        if (!MEDIA_ID.matches(mediaId)) return null
        if (size < 0 || size > MAX_ATTACHMENT_BYTES) return null
        if (decodedSize(key) != 64 || decodedSize(digest) != 32) return null
        val cleanMime = mime.trim().lowercase().takeIf { it.length <= MAX_MIME && MIME.matches(it) } ?: "application/octet-stream"
        val cleanName = fileName
            ?.filterNot { it == '/' || it == '\\' || it.isISOControl() }?.trim()?.take(MAX_FILE_NAME)
            ?.takeIf { name -> name.any { it != '.' && it != ' ' } }
        return copy(
            mime = cleanMime,
            fileName = cleanName,
            width = width?.takeIf { it in 1..MAX_DIMENSION },
            height = height?.takeIf { it in 1..MAX_DIMENSION },
            durationMs = durationMs?.takeIf { it in 0..MAX_DURATION_MS },
            preview = preview?.takeIf { decodedSize(it) in 1..MAX_PREVIEW_BYTES },
            round = round && kind == AttachmentKind.VIDEO,
            waveform = waveform?.takeIf { kind == AttachmentKind.VOICE && decodedSize(it) in 1..MAX_WAVEFORM_BYTES },
        )
    }

    private companion object {
        val MEDIA_ID = Regex("[A-Za-z0-9-]{1,64}")
        val MIME = Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
        const val MAX_DIMENSION = 20_000
        const val MAX_DURATION_MS = 24L * 3600 * 1000
    }
}

/** Decoded length, or -1 if the text is not base64. */
private fun decodedSize(b: B64): Int = try { b.unb64().size } catch (e: IllegalArgumentException) { -1 }

/** How much of a message is quoted above a reply to it. */
const val MAX_QUOTE_CHARS = 280

/**
 * What a reply answers: enough to show it above the reply, also when the original is not on the phone (any more).
 * [sender] is the user id of who wrote the original; [media] the kind of file it carried (an [AttachmentKind] name), if any.
 * [story] (since 0.12.0): what is answered is no message but a status of [sender]'s, and [id] is that status.
 */
@Serializable data class Quote(val id: String, val sender: String, val text: String = "", val media: String? = null, val story: Boolean = false) {
    fun sanitized(): Quote? {
        if (id.isEmpty() || id.length > 64 || sender.isEmpty() || sender.length > 64) return null
        return copy(text = text.take(MAX_QUOTE_CHARS), media = media?.takeIf { it.length <= 24 })
    }
}

/** The longest a message stays pinned. */
const val MAX_PIN_MS = 31L * 24 * 3600 * 1000

const val MAX_PREVIEW_TITLE = 120
const val MAX_PREVIEW_DESCRIPTION = 200
const val MAX_PREVIEW_SITE = 60
const val MAX_PREVIEW_URL = 2000

/**
 * What a web address in a message leads to — as the SENDER's phone found it when the message was written: the
 * phones that receive it show this and fetch nothing themselves. [url] is that address as it stands in the message,
 * [image] a small picture. All of it was written by the sender: take only what [sanitized] leaves.
 */
@Serializable data class LinkPreview(val url: String, val title: String, val description: String = "", val site: String = "", val image: B64? = null) {
    fun sanitized(): LinkPreview? {
        val web = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
        if (!web || url.length > MAX_PREVIEW_URL || title.isBlank()) return null
        return copy(title = title.trim().take(MAX_PREVIEW_TITLE), description = description.trim().take(MAX_PREVIEW_DESCRIPTION), site = site.trim().take(MAX_PREVIEW_SITE),
            image = image?.takeIf { decodedSize(it) in 1..MAX_PREVIEW_BYTES })
    }
}

/** [since]: the group revision at which this person was (last) added. A leave only counts for that membership. */
@Serializable data class GroupMemberWire(val userId: String, val admin: Boolean = false, val since: Long = 0)

/**
 * Who may do what in a group, since 0.10.0. Words, not fixed lists, so that a later version can add to them. What an
 * app does not know it reads as the stricter choice for [edit] and [add], and as the usual one for [send].
 * The values a group has when nothing was ever said are those of a group made by an older app: its admins decide.
 */
@Serializable data class GroupSettings(
    /** Who may change name, description and picture. */
    val edit: String = ADMINS,
    /** Who may write in the group. */
    val send: String = ALL,
    /** Who may add people. */
    val add: String = ADMINS,
    /** Someone who comes by the invitation link waits for an admin's yes. */
    val approve: Boolean = false,
    /** The secret of the invitation link; none: there is no link. */
    val link: String? = null,
) {
    fun sanitized(): GroupSettings = GroupSettings(if (edit == ALL) ALL else ADMINS, if (send == ADMINS) ADMINS else ALL, if (add == ALL) ALL else ADMINS,
        approve, link?.takeIf { LINK.matches(it) })

    companion object {
        const val ALL = "all"
        const val ADMINS = "admins"
        /** How a new group starts: everybody may do everything but manage people. */
        val OPEN = GroupSettings(ALL, ALL, ALL)
        private val LINK = Regex("[A-Za-z0-9_-]{16,64}")
    }
}

/** In [Content.Text.mentions]: everybody in the group is meant. */
const val MENTION_ALL = "all"
private val MENTION_ID = Regex("[0-9a-fA-F-]{36}")
/** Mentions as written by a sender, as far as they can be meant at all. */
fun cleanMentions(raw: List<String>?): List<String> = raw.orEmpty().asSequence().filter { it == MENTION_ALL || MENTION_ID.matches(it) }.distinct().take(MAX_GROUP_MEMBERS).toList()

@Serializable enum class GroupAction { CREATED, RENAMED, DESCRIPTION, PHOTO, ADDED, REMOVED, LEFT, PROMOTED, DEMOTED }

/** OFFER starts a call, RINGING says the other phone rings, MEDIA that the sender's camera went on or off. */
@Serializable enum class CallSignal { OFFER, RINGING, ANSWER, ICE, MEDIA, HANGUP }

/** An emoji sent into a call is one emoji: the longest of them (a family, a flag with its region) fit. */
const val MAX_CALL_REACTION_CHARS = 32
/** An emoji sent into a call is at most this many picture signs (a family of four is one emoji made of four). */
const val MAX_CALL_REACTION_SIGNS = 4

/**
 * Whether [s] may be sent into a call as an emoji: one to four picture signs with what belongs to them (skin tones,
 * the joiner that makes one emoji of several) and nothing else — no letters, no spaces or lines, nothing that turns
 * the writing direction around. What is shown large on everyone's call screen is kept to that.
 */
fun isCallEmoji(s: String): Boolean {
    if (s.isEmpty() || s.length > MAX_CALL_REACTION_CHARS) return false
    var signs = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        when {
            // The picture variant mark, the joiner and the skin tones only ever follow a sign.
            cp == 0xFE0F || cp == 0x200D || cp in 0x1F3FB..0x1F3FF -> if (signs == 0) return false
            Character.getType(cp) == Character.OTHER_SYMBOL.toInt() -> signs++
            else -> return false
        }
    }
    return signs in 1..MAX_CALL_REACTION_SIGNS
}

@Serializable enum class HangupReason { ENDED, DECLINED, BUSY, NO_ANSWER, FAILED }

/** One way to reach a phone, as WebRTC describes it. */
@Serializable data class IceCandidateWire(val mid: String, val index: Int, val sdp: String)

/** A chat is with a person (the chat id is their user id) or a group (the chat id is "g:" and the group's id). */
fun groupChatId(groupId: String): String = "g:$groupId"
fun isGroupChat(chatId: String): Boolean = chatId.startsWith("g:")
fun groupIdOf(chatId: String): String? = if (isGroupChat(chatId)) chatId.substring(2) else null

/** The plaintext that travels inside the end-to-end encryption. The server never sees it. */
@Serializable
sealed interface Content {
    @Serializable @SerialName("text")
    data class Text(val id: String, val body: String, val sentAt: Long, val attachment: Attachment? = null,
                    /** Set when the message belongs to a group chat. */
                    val groupId: String? = null,
                    /** The message this one answers. Older apps do not know it and show a plain message. */
                    val replyTo: Quote? = null,
                    /** Passed on from another chat, not written by the sender. */
                    val forwarded: Boolean = false,
                    /** What a web address in [body] leads to. Older apps do not know it and show the address alone. */
                    val preview: LinkPreview? = null,
                    /**
                     * A place, contact, poll or event, since 0.9.0. Older apps do not know it and show [body], which says the
                     * same in words. Left out of a message that has none, so that plain words are no longer than before.
                     */
                    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
                    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
                    @Serializable(with = ReadableShare::class)
                    val share: Share? = null,
                    /**
                     * Since 0.10.0, in a group: the people the words call by name ("@Anna"), by user id, or
                     * [MENTION_ALL]. Older apps do not know it and show the words alone.
                     */
                    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
                    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
                    val mentions: List<String>? = null) : Content

    /**
     * Something happens to a message that was sent before: someone reacts to it ([value] is the emoji, empty takes
     * the reaction back), its writer edits it ([value] is the new text) or deletes it for everyone, or someone pins
     * it to the top of the chat ([value] is until when, in milliseconds; empty takes the pin off).
     * [kind] is a word, not a fixed list, so that a later version can add kinds: see [sanitized].
     */
    @Serializable @SerialName("change")
    data class Change(val id: String, val messageId: String, val kind: String, val value: String = "", val sentAt: Long,
                      /** Set when the message belongs to a group chat. */
                      val groupId: String? = null) : Content {
        /** This change as far as it can be trusted, or null if it says nothing this version understands. */
        fun sanitized(): Change? {
            if (id.isEmpty() || id.length > 64 || messageId.isEmpty() || messageId.length > 64) return null
            if (groupId != null && !GROUP.matches(groupId)) return null
            return when (kind) {
                REACT -> takeIf { value.length <= MAX_REACTION_CHARS }
                EDIT -> this
                DELETE -> copy(value = "")
                PIN -> takeIf { value.isEmpty() || untilOf(value)?.let { it > sentAt && it - sentAt <= MAX_PIN_MS } == true }
                VOTE -> takeIf { votesOf(value) != null }
                RSVP -> takeIf { value.isEmpty() || value == GOING || value == MAYBE || value == NOT_GOING }
                CANCEL -> copy(value = "")
                MOVED -> takeIf { value.isEmpty() || positionOf(value) != null }
                PLAYED -> copy(value = "")
                JOIN -> takeIf { groupId == null && GROUP.matches(messageId) && value.length in 16..64 }
                JOIN_REFUSED -> takeIf { groupId == null && GROUP.matches(messageId) }?.copy(value = "")
                HISTORY -> takeIf { groupId != null && value.length <= MAX_HISTORY_CHARS }
                CALL_REACTION -> takeIf { GROUP.matches(messageId) && isCallEmoji(value) }
                CALL_HAND -> takeIf { GROUP.matches(messageId) && groupId != null }?.copy(value = if (value == "1") "1" else "")
                // The name of a status ends up in the names of files: letters, digits, "-" and "_" only.
                STORY -> takeIf { groupId == null && STORY_ID.matches(messageId) }?.let { StoryPost.fromJson(value) }?.let { copy(value = it.toJson()) }
                STORY_GONE, STORY_SEEN -> takeIf { groupId == null && STORY_ID.matches(messageId) }?.copy(value = "")
                STORY_LIKE -> takeIf { groupId == null && STORY_ID.matches(messageId) }?.copy(value = if (value == "1") "1" else "")
                else -> null
            }
        }
        /** For a [STORY] that passed [sanitized]: what the status shows. */
        fun story(): StoryPost? = if (kind == STORY) StoryPost.fromJson(value) else null
        /** For a [PIN] that passed [sanitized]: until when the message stays pinned, or null if this takes the pin off. */
        fun pinUntil(): Long? = if (kind == PIN) untilOf(value) else null
        /** For a [VOTE] that passed [sanitized]: the answers chosen, by their place in the poll; none takes the vote back. */
        fun votes(): Set<Int> = votesOf(value).orEmpty()
        /** For a [MOVED] that passed [sanitized]: where the sender is now, or null if they have stopped sharing it. */
        fun position(): Position? = positionOf(value)
        private fun votesOf(v: String): Set<Int>? {
            if (v.isEmpty()) return emptySet()
            if (v.length > 3 * MAX_POLL_OPTIONS) return null
            val picked = v.split(',').map { it.takeIf { s -> s.length in 1..2 && s.all { ch -> ch in '0'..'9' } }?.toInt() ?: return null }
            return picked.toSet().takeIf { it.size == picked.size && it.all { i -> i < MAX_POLL_OPTIONS } }
        }
        private fun positionOf(v: String): Position? {
            val parts = v.takeIf { it.length <= 80 }?.split(',')?.takeIf { it.size == 2 || it.size == 3 } ?: return null
            val lat = parts[0].toDoubleOrNull() ?: return null
            val lon = parts[1].toDoubleOrNull() ?: return null
            val accuracy = parts.getOrNull(2)?.let { it.toFloatOrNull()?.takeIf { a -> a.isFinite() && a >= 0f } ?: return null }
            return Position(lat, lon, accuracy).takeIf { it.valid() }
        }
        private fun untilOf(v: String): Long? = v.takeIf { it.length in 1..15 && it.all { ch -> ch in '0'..'9' } }?.toLong()
        companion object {
            /**
             * Since 0.11.0, as is the next: an emoji sent into a call. [messageId] is the call, [value] the emoji.
             * Not about a message and not kept: whoever is not in that call (any more) leaves it aside.
             */
            const val CALL_REACTION = "creact"
            /** A hand raised ([value] "1") or lowered (empty) in a group's call; [messageId] is the call. */
            const val CALL_HAND = "chand"
            /**
             * Since 0.12.0, as are the next three: a status ([StoryPost]) for the receiver to see for a day.
             * [messageId] is the status, [value] what it shows ([story]). Between two people, never in a group.
             */
            const val STORY = "story"
            /** The writer of the status [messageId] has taken it back. */
            const val STORY_GONE = "storyx"
            /** The sender has looked at the status [messageId]. Goes to its writer. */
            const val STORY_SEEN = "storyv"
            /** The sender likes the status [messageId] ([value] "1"), or no longer does (empty). Goes to its writer. */
            const val STORY_LIKE = "storyl"
            const val REACT = "react"
            const val EDIT = "edit"
            const val DELETE = "delete"
            /** Since 0.7.2. Older versions do not know it and leave it aside. */
            const val PIN = "pin"
            /** Since 0.9.0, as are the next three: an answer to a poll ([votes]). */
            const val VOTE = "vote"
            /** Whether the sender comes to an event: [GOING], [MAYBE], [NOT_GOING], or empty to take the answer back. */
            const val RSVP = "rsvp"
            const val GOING = "going"
            const val MAYBE = "maybe"
            const val NOT_GOING = "no"
            /** The writer of an event calls it off. */
            const val CANCEL = "cancel"
            /** The writer of a live place is somewhere else now ([position]), or has stopped sharing (empty). */
            const val MOVED = "moved"
            /** Since 0.9.5: the sender has listened to this voice message, or watched this video note. Goes to its writer only. */
            const val PLAYED = "played"
            /**
             * Since 0.10.1: the sender has a group's invitation link and asks to be let in. Goes to an admin of
             * that group, between the two of them: [messageId] is the group, [value] the secret of the link.
             */
            const val JOIN = "gjoin"
            /** The answer to a [JOIN] whose link does not (or no longer) open the group [messageId]. */
            const val JOIN_REFUSED = "gjoinx"
            /**
             * Since 0.10.1: a message written in the group before the receiver came, passed on by whoever added
             * them. [messageId] is that message's id, [value] says who wrote it and holds the message itself.
             */
            const val HISTORY = "ghist"
            const val MAX_HISTORY_CHARS = 60_000
            fun moved(p: Position?): String = if (p == null) "" else listOfNotNull(p.lat, p.lon, p.accuracy).joinToString(",")
            fun vote(picked: Set<Int>): String = picked.sorted().joinToString(",")
            /** One emoji; some are many characters long (a family of four, a flag). */
            const val MAX_REACTION_CHARS = 32
            private val GROUP = Regex("[0-9a-fA-F-]{36}")
        }
    }

    /**
     * The whole state of a group after a change, and what the change was. Sent to every old and new member.
     * Written by the sender: a receiver uses [sanitized] and then decides whether the sender was allowed to.
     */
    @Serializable @SerialName("group")
    data class GroupUpdate(
        /** Id of the line this change shows as in the chat. */
        val id: String,
        val groupId: String,
        /** Counts up with every change. */
        val revision: Long,
        val name: String,
        val description: String = "",
        /** A small JPEG. */
        val photo: B64? = null,
        val members: List<GroupMemberWire>,
        val action: GroupAction,
        /** The people the change is about (added, removed, promoted …). */
        val subjects: List<String> = emptyList(),
        val sentAt: Long,
        /** With LEFT: the [GroupMemberWire.since] of the membership the sender is leaving, as the sender knows it. */
        val memberSince: Long = 0,
        /**
         * Since 0.10.0: the rules of the group. An older app sends none: they then stay as they are. Only an admin's
         * change can alter them.
         */
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val settings: GroupSettings? = null,
        /**
         * Since 0.10.0: what the change was, where [action] has no word for it ([RULES], …). [action] then holds the
         * nearest thing an older app knows, because a value it does not know would make the whole message unreadable.
         */
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val kind: String? = null,
        /**
         * With [CONFIRMED]: the change of a member that an admin's phone hereby repeats as its own — its id and who
         * made it. The line in the chat is that member's, written once whichever of the two messages arrives first.
         */
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val origin: String? = null,
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val by: String? = null,
    ) : Content {
        /** A copy that is safe to store and show, or null if this cannot be a group update at all. */
        fun sanitized(): GroupUpdate? {
            if (id.isEmpty() || id.length > 64 || !ID.matches(groupId) || revision < 1) return null
            val cleanName = name.filterNot { it.isISOControl() }.trim()
            if (cleanName.isEmpty() || cleanName.length > MAX_GROUP_NAME) return null
            if (members.isEmpty() || members.size > MAX_GROUP_MEMBERS || subjects.size > MAX_GROUP_MEMBERS) return null
            if (members.any { !ID.matches(it.userId) }) return null
            return copy(
                name = cleanName,
                description = description.trim().take(MAX_GROUP_DESCRIPTION),
                photo = photo?.takeIf { p -> (try { p.unb64().size } catch (e: IllegalArgumentException) { -1 }) in 1..MAX_GROUP_PHOTO_BYTES },
                members = members.distinctBy { it.userId }.map { if (it.since < 0) it.copy(since = 0) else it },
                memberSince = memberSince.coerceAtLeast(0),
                subjects = subjects.filter { ID.matches(it) }.distinct(),
                settings = settings?.sanitized(),
                kind = kind?.takeIf { it.length <= 16 },
                origin = origin?.takeIf { it.isNotEmpty() && it.length <= 64 },
                by = by?.takeIf { ID.matches(it) },
            )
        }

        companion object {
            private val ID = Regex("[0-9a-fA-F-]{36}")
            /** [kind]: an admin changed who may do what. */
            const val RULES = "rules"
            /**
             * An admin's phone repeats what a member changed, as the group now stands. Phones that only believe
             * admins (an app from before the rules, or one that missed them) follow it, and phones that heard two
             * members' changes in a different order end up the same.
             */
            const val CONFIRMED = "confirmed"
            /** Since 0.10.1: the group's invitation link was made, or made anew (the old one no longer opens it). */
            const val LINK = "link"
            /** Since 0.10.1: the people in [subjects] came in with the invitation link; an admin's phone let them in. */
            const val JOINED = "joined"
        }
    }

    @Serializable @SerialName("receipt")
    data class Receipt(val kind: ReceiptKind, val messageIds: List<String>, val at: Long) : Content

    /**
     * One step of setting up, changing or ending a call. Calls are made phone to phone; these messages only
     * arrange them. [sdp] carries the connection's fingerprint, which is why a call is end-to-end encrypted: it
     * travels inside this (end-to-end encrypted, authenticated) message.
     * [groupId] and [members] (the people in the call, as the sender knows them) are set for a group call.
     */
    @Serializable @SerialName("call")
    data class Call(
        val id: String,
        val callId: String,
        val signal: CallSignal,
        val video: Boolean = false,
        val sdp: String? = null,
        val candidates: List<IceCandidateWire> = emptyList(),
        val reason: HangupReason? = null,
        val sentAt: Long,
        val groupId: String? = null,
        val members: List<String> = emptyList(),
        /** Since 0.11.2: the picture [video] speaks of is the sender's screen, not their camera. */
        val screen: Boolean = false,
    ) : Content {
        /** This signal as far as it can be trusted, or null if it says nothing usable. */
        fun sanitized(): Call? {
            if (id.isEmpty() || id.length > 64 || !ID.matches(callId)) return null
            if (groupId != null && !ID.matches(groupId)) return null
            if (sdp != null && sdp.length > MAX_CALL_SDP) return null
            val usable = candidates.asSequence().filter { it.sdp.isNotEmpty() && it.sdp.length <= MAX_CALL_CANDIDATE && it.mid.length <= 64 }.take(MAX_CALL_CANDIDATES).toList()
            when (signal) {
                CallSignal.OFFER, CallSignal.ANSWER -> if (sdp.isNullOrEmpty()) return null
                CallSignal.ICE -> if (usable.isEmpty()) return null
                CallSignal.HANGUP -> if (reason == null) return null
                CallSignal.RINGING, CallSignal.MEDIA -> Unit
            }
            return copy(candidates = usable, members = members.asSequence().filter { ID.matches(it) }.distinct().take(MAX_CALL_PEOPLE).toList(),
                screen = screen && video && (signal == CallSignal.OFFER || signal == CallSignal.ANSWER || signal == CallSignal.MEDIA))
        }

        private companion object { val ID = Regex("[0-9a-fA-F-]{36}") }
    }

    /**
     * Who is in a group's call, told to every member of the group: [kind] is "ring" (a call has begun — ring),
     * "join" (the sender is in it) or "leave" (the sender has left it). [members]: who is in the call as far as the
     * sender knows, the sender included while it is in; with "leave", an empty list means the call is over.
     * The connections themselves are arranged with [Call] signals that carry the group's id, between two phones that
     * are both in the call.
     *
     * A type of its own, and [kind] a word rather than a fixed list: a phone that does not know group calls yet says
     * "update the app" once, where a [Call] signal of an unknown kind would look like a message it could not read.
     */
    @Serializable @SerialName("gcall")
    data class GroupCall(
        val id: String,
        val callId: String,
        val groupId: String,
        val kind: String,
        val video: Boolean = false,
        val members: List<String> = emptyList(),
        val sentAt: Long,
        /**
         * With "join": the sender is coming into the call now (and is not just saying that it is in). Whoever still
         * holds a connection to the sender from before — its phone dropped out without a word — makes a new one.
         */
        val entering: Boolean = false,
    ) : Content {
        /** This news as far as it can be trusted, or null if it says nothing this version understands. */
        fun sanitized(): GroupCall? {
            if (id.isEmpty() || id.length > 64 || !ID.matches(callId) || !ID.matches(groupId)) return null
            if (kind != RING && kind != JOIN && kind != LEAVE) return null
            return copy(members = members.asSequence().filter { ID.matches(it) }.distinct().take(MAX_CALL_PEOPLE).toList())
        }

        companion object {
            const val RING = "ring"
            const val JOIN = "join"
            const val LEAVE = "leave"
            private val ID = Regex("[0-9a-fA-F-]{36}")
        }
    }

    /** "I could not decrypt something you sent; I have started a fresh session — please send again." */
    @Serializable @SerialName("resync")
    data class Resync(val at: Long) : Content
}

private const val PAD_BLOCK = 160
private const val PAD_MARKER: Byte = 0x80.toByte()

/** JSON, then a 0x80 marker and zero bytes up to a multiple of 160, so length leaks little. */
fun Content.toPaddedBytes(): ByteArray {
    val json = WireJson.encodeToString<Content>(this).toByteArray(Charsets.UTF_8)
    val padded = ByteArray(((json.size + 1 + PAD_BLOCK - 1) / PAD_BLOCK) * PAD_BLOCK)
    json.copyInto(padded)
    padded[json.size] = PAD_MARKER
    return padded
}

/** Well-formed content of a kind this version does not know: a newer app sent it. */
class UnsupportedContentException(val type: String) : IllegalArgumentException("unsupported content")

private val KNOWN_CONTENT = setOf("text", "group", "receipt", "resync", "call")

/**
 * @throws UnsupportedContentException if it is a kind of content this version does not know
 * @throws IllegalArgumentException if padding or JSON is malformed
 */
fun contentFromPaddedBytes(b: ByteArray): Content {
    var i = b.size - 1
    while (i >= 0 && b[i] == 0.toByte()) i--
    require(i >= 0 && b[i] == PAD_MARKER) { "missing padding marker" }
    val json = String(b, 0, i, Charsets.UTF_8)
    try {
        return WireJson.decodeFromString<Content>(json)
    } catch (e: kotlinx.serialization.SerializationException) {
        val type = try {
            ((WireJson.parseToJsonElement(json) as? kotlinx.serialization.json.JsonObject)?.get("t") as? kotlinx.serialization.json.JsonPrimitive)
                ?.takeIf { it.isString }?.content
        } catch (_: kotlinx.serialization.SerializationException) { null }
        if (type != null && type.length <= 40 && type !in KNOWN_CONTENT) throw UnsupportedContentException(type)
        throw IllegalArgumentException("malformed content", e)
    }
}

/** The content as plain JSON, for keeping a group change with its chat line. */
fun Content.toJson(): String = WireJson.encodeToString<Content>(this)

/** @throws IllegalArgumentException if the text is not a content */
fun contentFromJson(json: String): Content = try {
    WireJson.decodeFromString<Content>(json)
} catch (e: kotlinx.serialization.SerializationException) {
    throw IllegalArgumentException("malformed content", e)
}
