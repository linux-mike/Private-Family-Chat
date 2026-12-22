package app.familychat.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull

const val MAX_PLACE_NAME = 200
/** The longest a person's position is shared in one go. */
const val MAX_LIVE_MS = 8L * 3600 * 1000
/** A position known less well than this says nothing. */
const val MAX_ACCURACY_M = 100_000f
/** A small picture of the map around a shared place. */
const val MAX_MAP_BYTES = 48 * 1024
const val MAX_POLL_QUESTION = 255
const val MAX_POLL_OPTION = 100
const val MAX_POLL_OPTIONS = 12
const val MAX_EVENT_TITLE = 100
const val MAX_EVENT_DESCRIPTION = 2048
const val MAX_CONTACT_NAME = 100
const val MAX_CONTACT_ENTRIES = 5

/**
 * Something other than words or a file that a message carries: a place, a contact, a poll or an event — one of
 * them. It travels beside the words of [Content.Text], which say the same in plain text: an app that does not
 * know about shares (or about this kind of share) skips it and shows the words.
 * All of it was written by the sender: take only what [sanitized] leaves.
 */
@Serializable
data class Share(val location: SharedLocation? = null, val contact: ContactCard? = null, val poll: Poll? = null, val event: Event? = null) {
    /** The one thing this share is, as far as it can be trusted; null if nothing usable is left. [now]: when it arrived. */
    fun sanitized(now: Long = System.currentTimeMillis()): Share? {
        location?.sanitized(now)?.let { return Share(location = it) }
        contact?.sanitized()?.let { return Share(contact = it) }
        poll?.sanitized()?.let { return Share(poll = it) }
        event?.sanitized()?.let { return Share(event = it) }
        return null
    }
}

/**
 * Reads the share of a message, or nothing where it is not written the way this version knows — a later version
 * may write one differently. The message then still arrives, with its words, instead of not being readable at all.
 */
internal object ReadableShare : KSerializer<Share?> {
    private val plain = Share.serializer().nullable
    override val descriptor = plain.descriptor
    override fun serialize(encoder: Encoder, value: Share?) = plain.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): Share? {
        val json = decoder as? JsonDecoder ?: return plain.deserialize(decoder)
        val written = json.decodeJsonElement()
        if (written is JsonNull) return null
        return try { json.json.decodeFromJsonElement(Share.serializer(), written) } catch (e: IllegalArgumentException) { null }
    }
}

/** Words without spaces around them and no longer than [max] — and still so when cut again, so every phone reads the same. */
private fun String.clip(max: Int): String = trim().take(max).trim()

/** A point on the map. [accuracy] in metres. */
data class Position(val lat: Double, val lon: Double, val accuracy: Float? = null) {
    fun valid(): Boolean = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 &&
        (accuracy == null || (accuracy.isFinite() && accuracy >= 0f && accuracy < MAX_ACCURACY_M))
}

/**
 * A place. [liveUntil]: the sender goes on sending where they are until then ([Content.Change.MOVED]); null for a
 * place that stays where it is. [map]: a small JPEG of the map around it, made on the sender's phone, so that
 * looking at the message asks no map server for anything.
 */
@Serializable
data class SharedLocation(val lat: Double, val lon: Double, val accuracy: Float? = null, val name: String = "", val liveUntil: Long? = null, val map: B64? = null,
                          /** When the sender was last known to be here; set by the phone that shows it. */
                          val at: Long? = null) {
    fun position() = Position(lat, lon, accuracy)
    fun sanitized(now: Long): SharedLocation? {
        if (!Position(lat, lon).valid()) return null
        return copy(accuracy = accuracy?.takeIf { it.isFinite() && it >= 0f && it < MAX_ACCURACY_M }, name = name.clip(MAX_PLACE_NAME),
            liveUntil = liveUntil?.takeIf { it > 0 }?.coerceAtMost(now + MAX_LIVE_MS), map = map?.takeIf { size(it) in 1..MAX_MAP_BYTES }, at = null)
    }
}

/** Someone's name with their numbers and addresses. [userId]: they are a member here and can be written to at once. */
@Serializable
data class ContactCard(val name: String, val phones: List<String> = emptyList(), val emails: List<String> = emptyList(), val userId: String? = null) {
    fun sanitized(): ContactCard? {
        val clean = name.clip(MAX_CONTACT_NAME).ifEmpty { return null }
        return ContactCard(clean, phones.map { it.trim() }.filter { PHONE.matches(it) && it.count(Char::isDigit) >= 3 }.distinct().take(MAX_CONTACT_ENTRIES),
            emails.map { it.trim() }.filter { EMAIL.matches(it) }.distinct().take(MAX_CONTACT_ENTRIES), userId?.takeIf { USER_ID.matches(it) })
    }
    private companion object {
        val PHONE = Regex("[+0-9(][0-9 ()./-]{2,31}")
        val EMAIL = Regex("[^\\s@]{1,64}@[^\\s@]{1,190}\\.[^\\s@.]{2,24}")
        val USER_ID = Regex("[0-9a-fA-F-]{36}")
    }
}

/** A question with answers to choose from. People answer with [Content.Change.VOTE], naming answers by their place in [options]. */
@Serializable
data class Poll(val question: String, val options: List<String>, val multiple: Boolean = true) {
    fun sanitized(): Poll? {
        val q = question.clip(MAX_POLL_QUESTION).ifEmpty { return null }
        val answers = options.map { it.clip(MAX_POLL_OPTION) }.filter { it.isNotEmpty() }.distinct()
        if (answers.size !in 2..MAX_POLL_OPTIONS) return null
        return Poll(q, answers, multiple)
    }
}

/** Something that takes place at a time. People say whether they come with [Content.Change.RSVP]; its writer can call it off. */
@Serializable
data class Event(val title: String, val description: String = "", val startsAt: Long, val endsAt: Long? = null, val place: String = "", val cancelled: Boolean = false,
                 /** A call that goes with it: the code of a call link ([CallLink.code]), or empty. Whoever has the event can come into that call. */
                 val call: String = "") {
    /** The call set for this event, if it has one. */
    fun callLink(): CallLink? = if (CALL_CODE.matches(call)) CallLink.decode(call) else null

    fun sanitized(): Event? {
        val name = title.clip(MAX_EVENT_TITLE).ifEmpty { return null }
        if (startsAt !in 1..LATEST) return null
        // Called off as sent: only its writer sends an event, and sends it again to a phone that missed it.
        return Event(name, description.clip(MAX_EVENT_DESCRIPTION), startsAt, endsAt?.takeIf { it in (startsAt + 1)..LATEST }, place.clip(MAX_PLACE_NAME), cancelled,
            // the code alone, nothing around it: an address of somewhere else is not a call of this event
            call.takeIf { CALL_CODE.matches(it) && CallLink.decode(it) != null }.orEmpty())
    }
    private companion object {
        const val LATEST = 4_102_444_800_000   // the year 2100
        val CALL_CODE = Regex("[0-9a-f]{32}[va]")
    }
}

private fun size(b: B64): Int = try { b.unb64().size } catch (e: IllegalArgumentException) { -1 }
