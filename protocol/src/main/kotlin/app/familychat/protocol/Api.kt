package app.familychat.protocol

import kotlinx.serialization.Serializable

@Serializable enum class InviteKind { MEMBER, ADMIN_SETUP }

@Serializable data class PublicPreKey(val id: Int, val publicKey: B64)
@Serializable data class SignedPublicPreKey(val id: Int, val publicKey: B64, val signature: B64)

@Serializable data class DeviceKeys(
    val registrationId: Int,
    val identityKey: B64,
    val signedPreKey: SignedPublicPreKey,
    val lastResortKyberPreKey: SignedPublicPreKey,
    val oneTimePreKeys: List<PublicPreKey>,
    val oneTimeKyberPreKeys: List<SignedPublicPreKey>,
)

@Serializable data class RegisterRequest(val inviteCode: String, val displayName: String, val keys: DeviceKeys)
@Serializable data class RegisterResponse(val userId: String, val deviceId: Int, val authToken: String, val isAdmin: Boolean)
@Serializable data class InviteInfo(val valid: Boolean, val kind: InviteKind? = null)
@Serializable data class CreatedInvite(val code: String, val url: String, val expiresAt: Long)

@Serializable data class Member(
    val userId: String,
    val displayName: String,
    val about: String,
    val avatarVersion: Int,
    val isAdmin: Boolean,
)

@Serializable data class PreKeyBundleDto(
    val userId: String,
    val deviceId: Int,
    val registrationId: Int,
    val identityKey: B64,
    val signedPreKey: SignedPublicPreKey,
    val kyberPreKey: SignedPublicPreKey,
    val oneTimePreKey: PublicPreKey? = null,
)

@Serializable data class ReplenishRequest(
    val oneTimePreKeys: List<PublicPreKey>,
    val oneTimeKyberPreKeys: List<SignedPublicPreKey>,
)

@Serializable data class PreKeyCount(val oneTime: Int, val oneTimeKyber: Int)
@Serializable data class ProfileUpdate(val displayName: String, val about: String)

/** codes: invite_invalid, unauthorized, forbidden, not_found, too_large, bad_request, rate_limited */
@Serializable data class ApiError(val code: String, val message: String)

/** Answer to an upload of an encrypted file: the id to put into the message. */
@Serializable data class MediaStored(val id: String)

/** Begins an encrypted file that goes up in pieces: how long it will be and how many people will fetch it. */
@Serializable data class UploadStart(val size: Long, val readers: Int = 1)

/** An upload in pieces and how much of it the server has, which is where the next piece begins. */
@Serializable data class UploadState(val id: String, val received: Long)

/**
 * Where calls can be relayed when two phones cannot reach each other directly, and a short-lived pass for it.
 * [urls] is empty if the server has no relay.
 */
@Serializable
data class TurnServers(val urls: List<String>, val username: String, val credential: String, val ttlSeconds: Long)

/**
 * The app as the server offers it for download: what a phone compares with its own version, and what the
 * downloaded file must look like ([sha256] in hex, [size] in bytes).
 */
@Serializable data class AppRelease(val versionCode: Int, val versionName: String, val sha256: String, val size: Long)
