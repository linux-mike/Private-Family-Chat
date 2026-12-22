package app.familychat.protocol

import kotlinx.serialization.json.Json
import java.util.Base64

/** Standard base64, no line wrapping. */
typealias B64 = String

val WireJson: Json = Json {
    ignoreUnknownKeys = true
    classDiscriminator = "t"
    encodeDefaults = true
}

const val MAX_CIPHERTEXT_BYTES = 256 * 1024
const val MAX_DISPLAY_NAME = 50
const val MAX_ABOUT = 140
const val MAX_AVATAR_BYTES = 1024 * 1024
/** Largest file a person can send. */
const val MAX_ATTACHMENT_BYTES = 2L * 1024 * 1024 * 1024
/** Largest encrypted file the server stores (the file plus padding and overhead). */
const val MAX_MEDIA_BLOB_BYTES = 2304L * 1024 * 1024
/** The most one request may carry. Larger files go up in pieces, since 0.9.4. */
const val MAX_POST_BYTES = 110L * 1024 * 1024
/** The size of the pieces in which the app sends a file that does not go up in one request. */
const val UPLOAD_PIECE_BYTES = 4 * 1024 * 1024
const val MAX_PREVIEW_BYTES = 6 * 1024
/** A voice message's bars: far more than any app draws, far less than would weigh on a message. */
const val MAX_WAVEFORM_BYTES = 256
const val MAX_FILE_NAME = 255
const val MAX_GROUP_MEMBERS = 256
/** Call signalling: a session description, and the ways to reach a phone sent in one message. */
const val MAX_CALL_SDP = 64 * 1024
const val MAX_CALL_CANDIDATES = 50
const val MAX_CALL_CANDIDATE = 1024
/** People in one group call: every pair of phones connects directly, which a phone carries for about this many. */
const val MAX_CALL_PEOPLE = 8
const val MAX_GROUP_NAME = 100
const val MAX_GROUP_DESCRIPTION = 2048
const val MAX_GROUP_PHOTO_BYTES = 64 * 1024
const val MAX_MIME = 100

fun ByteArray.b64(): B64 = Base64.getEncoder().encodeToString(this)

/** @throws IllegalArgumentException if the text is not valid base64 */
fun B64.unb64(): ByteArray = Base64.getDecoder().decode(this)
