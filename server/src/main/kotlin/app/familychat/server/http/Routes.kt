package app.familychat.server.http

import app.familychat.protocol.TurnServers
import app.familychat.protocol.ApiError
import app.familychat.protocol.DeviceKeys
import app.familychat.protocol.InviteKind
import app.familychat.protocol.MAX_ABOUT
import app.familychat.protocol.MAX_GROUP_MEMBERS
import app.familychat.protocol.MediaStored
import app.familychat.protocol.MAX_AVATAR_BYTES
import app.familychat.protocol.MAX_DISPLAY_NAME
import app.familychat.protocol.ProfileUpdate
import app.familychat.protocol.PublicPreKey
import app.familychat.protocol.RegisterRequest
import app.familychat.protocol.RegisterResponse
import app.familychat.protocol.ReplenishRequest
import app.familychat.protocol.ServerFrame
import app.familychat.protocol.SignedPublicPreKey
import app.familychat.protocol.unb64
import app.familychat.server.Deps
import app.familychat.server.repo.MediaBusyException
import app.familychat.server.repo.MediaIncompleteException
import app.familychat.server.repo.MediaUploadMissingException
import app.familychat.server.repo.MediaWrongOffsetException
import app.familychat.protocol.UploadStart
import app.familychat.protocol.UploadState
import app.familychat.server.repo.MediaQuotaException
import app.familychat.server.repo.MediaStorageFullException
import app.familychat.server.repo.MediaTooLargeException
import io.ktor.server.response.respondFile
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.contentLength
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

private const val MAX_KEYS_PER_UPLOAD = 200

private fun key(b64: String, maxBytes: Int, what: String) {
    val bytes = try { b64.unb64() } catch (e: IllegalArgumentException) { badRequest("$what is not valid base64") }
    if (bytes.isEmpty() || bytes.size > maxBytes) badRequest("$what has an invalid size")
}

private fun validate(k: PublicPreKey) { if (k.id < 0) badRequest("invalid key id"); key(k.publicKey, 64, "prekey") }
private fun validate(k: SignedPublicPreKey) {
    if (k.id < 0) badRequest("invalid key id")
    key(k.publicKey, 2048, "signed prekey"); key(k.signature, 128, "signature")
}

private fun validate(keys: DeviceKeys) {
    if (keys.registrationId !in 1..16383) badRequest("invalid registration id")
    key(keys.identityKey, 64, "identity key")
    validate(keys.signedPreKey); validate(keys.lastResortKyberPreKey)
    if (keys.oneTimePreKeys.size > MAX_KEYS_PER_UPLOAD || keys.oneTimeKyberPreKeys.size > MAX_KEYS_PER_UPLOAD) badRequest("too many prekeys")
    keys.oneTimePreKeys.forEach(::validate); keys.oneTimeKyberPreKeys.forEach(::validate)
}

private fun cleanName(raw: String): String {
    val name = raw.trim()
    if (name.isEmpty() || name.length > MAX_DISPLAY_NAME || name.any { it.isISOControl() }) badRequest("name must be 1 to $MAX_DISPLAY_NAME characters")
    return name
}

private fun imageType(b: ByteArray): ContentType? = when {
    b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> ContentType.Image.JPEG
    b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> ContentType.Image.PNG
    b.size > 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> ContentType("image", "webp")
    else -> null
}

private fun uuidOrNull(s: String?): UUID? = s?.let { runCatching { UUID.fromString(it) }.getOrNull() }
private val ROOM_KEY = Regex("[0-9a-f]{64}")
private val ROOM_CALL = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
private val ROOM_PROOF = Regex("[0-9a-f]{64}")

fun Route.apiRoutes(deps: Deps) {
    get("/v1/health") { call.respond(buildJsonObject { put("ok", true) }) }

    /**
     * [script]: the fingerprint of the one script the page may run; none by default. Answers which of the pages'
     * languages the browser asked for — and says so, and that the page depends on it, to anything that keeps copies.
     */
    fun io.ktor.server.application.ApplicationCall.pageHeaders(script: String? = null): String {
        val lang = pageLanguage(request.headers["Accept-Language"])
        response.header("Content-Language", pageLanguageTag(lang))
        response.header("Vary", "Accept-Language")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'" + (script?.let { "; script-src 'sha256-$it'" } ?: ""))
        response.header("Referrer-Policy", "no-referrer")
        return lang
    }

    get("/i/{code}") {
        val lang = call.pageHeaders()
        call.respondText(InvitePage.render(call.parameters["code"].orEmpty(), io { deps.appFiles.release() }, lang), ContentType.Text.Html)
    }

    // A group's invitation link: one page for all of them. Which group it is stands after "#", and stays in the browser.
    get("/g/{rest...}") {
        val lang = call.pageHeaders(script = InvitePage.GROUP_SCRIPT_HASH)
        call.respondText(InvitePage.group(io { deps.appFiles.release() }, lang), ContentType.Text.Html)
    }

    // A call link: one page for all of them, like a group's link.
    get("/c/{rest...}") {
        val lang = call.pageHeaders(script = InvitePage.CALL_SCRIPT_HASH)
        call.respondText(InvitePage.call(io { deps.appFiles.release() }, lang), ContentType.Text.Html)
    }

    // The rooms of call links: who is in one right now. The phones name a room by something only they can work
    // out from the link; nothing is kept beyond the moment (see CallRooms).
    fun io.ktor.server.application.ApplicationCall.roomKey(): String =
        parameters["key"].orEmpty().takeIf { ROOM_KEY.matches(it) } ?: badRequest("no such room")
    suspend fun io.ktor.server.application.ApplicationCall.roomMember(): String {
        val who = requireDevice(deps).userId.toString()
        if (!deps.callRoomLimiter.allow(who)) throw ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "too many requests")
        return who
    }
    get("/v1/call-rooms/{key}") {
        call.roomMember()
        call.respond(deps.callRooms.peek(call.roomKey()))
    }
    put("/v1/call-rooms/{key}") {
        val who = call.roomMember()
        val key = call.roomKey()
        val enter = call.receive<app.familychat.protocol.RoomEnter>()
        val callId = enter.callId
        if (!ROOM_CALL.matches(callId)) badRequest("no such call")
        if (enter.proof.isNotEmpty() && !ROOM_PROOF.matches(enter.proof)) badRequest("no such proof")
        call.respond(deps.callRooms.enter(key, who, callId.lowercase(), enter.proof) ?: throw ApiException(HttpStatusCode.Conflict, "room_full", "the call is full"))
    }
    delete("/v1/call-rooms/{key}") {
        deps.callRooms.leave(call.roomKey(), call.roomMember())
        call.respond(buildJsonObject { put("ok", true) })
    }

    // The app itself, for people who do not have it yet and for phones that update. One fixed file: nothing in the
    // request chooses what is read.
    get("/download") {
        val release = io { deps.appFiles.release() } ?: throw ApiException(HttpStatusCode.NotFound, "not_found", "no app is offered here")
        val lang = call.pageHeaders()
        call.respondText(InvitePage.download(release, lang), ContentType.Text.Html)
    }

    get("/v1/app/release") {
        call.respond(io { deps.appFiles.release() } ?: throw ApiException(HttpStatusCode.NotFound, "not_found", "no app is offered here"))
    }

    get("/app/familychat.apk") {
        val (release, file) = io { deps.appFiles.published() } ?: throw ApiException(HttpStatusCode.NotFound, "not_found", "no app is offered here")
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Content-Disposition", "attachment; filename=\"FamilyChat-${release.versionName}.apk\"")
        call.response.header("Cache-Control", "no-cache")
        call.respond(io.ktor.server.http.content.LocalFileContent(file, ContentType("application", "vnd.android.package-archive")))
    }

    get("/v1/invites/{code}") {
        val code = call.parameters["code"].orEmpty().take(64)
        call.respond(io { deps.invites.info(code) })
    }

    post("/v1/register") {
        if (!deps.registerLimiter.allow(call.clientIp()))
            throw ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "too many attempts, try again later")
        val req = call.receive<RegisterRequest>()
        val name = cleanName(req.displayName)
        validate(req.keys)
        val r = io { deps.registration.register(req.copy(displayName = name)) }
            ?: throw ApiException(HttpStatusCode.BadRequest, "invite_invalid", "this invitation is not valid any more")
        deps.hub.broadcast(ServerFrame.MembersChanged)
        call.respond(RegisterResponse(r.userId.toString(), r.deviceId, r.token, r.isAdmin))
    }

    get("/v1/members") {
        call.requireDevice(deps)
        call.respond(io { deps.users.members() })
    }

    // A pass for the call relay, as the relay expects it: a name that says when it runs out, signed with the secret
    // the relay shares with this server. The name says nothing about the member.
    get("/v1/turn") {
        call.requireDevice(deps)
        val secret = deps.config.turnSecret
        val host = deps.config.turnHost
        if (secret.isNullOrEmpty() || host.isNullOrEmpty()) return@get call.respond(TurnServers(emptyList(), "", "", 0))
        val ttl = deps.config.turnTtlSeconds
        val name = "${System.currentTimeMillis() / 1000 + ttl}:${java.util.UUID.randomUUID().toString().take(12)}"
        val mac = javax.crypto.Mac.getInstance("HmacSHA1").apply { init(javax.crypto.spec.SecretKeySpec(secret.toByteArray(), "HmacSHA1")) }
        val port = deps.config.turnPort
        call.respond(TurnServers(listOf("turn:$host:$port?transport=udp", "turn:$host:$port?transport=tcp"), name,
            java.util.Base64.getEncoder().encodeToString(mac.doFinal(name.toByteArray())), ttl))
    }

    get("/v1/users/{id}/devices/{deviceId}/bundle") {
        call.requireDevice(deps)
        val id = uuidOrNull(call.parameters["id"]) ?: notFound()
        val deviceId = call.parameters["deviceId"]?.toIntOrNull() ?: notFound()
        call.respond(io { deps.preKeys.takeBundle(id, deviceId) } ?: notFound())
    }

    post("/v1/prekeys") {
        val me = call.requireDevice(deps)
        val req = call.receive<ReplenishRequest>()
        if (req.oneTimePreKeys.size > MAX_KEYS_PER_UPLOAD || req.oneTimeKyberPreKeys.size > MAX_KEYS_PER_UPLOAD) badRequest("too many prekeys")
        req.oneTimePreKeys.forEach(::validate); req.oneTimeKyberPreKeys.forEach(::validate)
        io { deps.preKeys.replenish(me.userId, me.deviceId, req) }
        call.respond(io { deps.preKeys.count(me.userId, me.deviceId) })
    }

    get("/v1/prekeys/count") {
        val me = call.requireDevice(deps)
        call.respond(io { deps.preKeys.count(me.userId, me.deviceId) })
    }

    put("/v1/profile") {
        val me = call.requireDevice(deps)
        val req = call.receive<ProfileUpdate>()
        val about = req.about.trim()
        if (about.length > MAX_ABOUT) badRequest("about must be at most $MAX_ABOUT characters")
        io { deps.users.updateProfile(me.userId, ProfileUpdate(cleanName(req.displayName), about)) }
        deps.hub.broadcast(ServerFrame.MembersChanged)
        call.respond(buildJsonObject { put("ok", true) })
    }

    put("/v1/profile/avatar") {
        val me = call.requireDevice(deps)
        val tooLarge = ApiException(HttpStatusCode.PayloadTooLarge, "too_large", "photo is too large")
        if ((call.request.contentLength() ?: 0) > MAX_AVATAR_BYTES) throw tooLarge
        val bytes = call.receiveChannel().readRemaining(MAX_AVATAR_BYTES + 1L).readByteArray()
        if (bytes.size > MAX_AVATAR_BYTES) throw tooLarge
        if (imageType(bytes) == null) badRequest("photo must be JPEG, PNG or WebP")
        io { deps.users.setAvatar(me.userId, bytes) }
        deps.hub.broadcast(ServerFrame.MembersChanged)
        call.respond(buildJsonObject { put("ok", true) })
    }

    get("/v1/users/{id}/avatar") {
        call.requireDevice(deps)
        val id = uuidOrNull(call.parameters["id"]) ?: notFound()
        val bytes = io { deps.users.avatar(id) } ?: notFound()
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Cache-Control", "private, max-age=31536000")
        call.respondBytes(bytes, imageType(bytes) ?: ContentType.Application.OctetStream)
    }

    // Encrypted files. The server stores and returns bytes it cannot read; the key travels inside the encrypted message.
    post("/v1/media") {
        val me = call.requireDevice(deps)
        val tooLarge = ApiException(HttpStatusCode.PayloadTooLarge, "too_large", "file is too large")
        val length = call.request.contentLength()
            ?: throw ApiException(HttpStatusCode.LengthRequired, "length_required", "the upload must state its size")
        if (length > minOf(deps.config.maxMediaBytes, deps.config.maxPostBytes)) throw tooLarge
        // How many people will fetch the file (a group message): it is kept until that many have confirmed.
        val readers = call.request.headers["X-Fc-Readers"]?.let { h ->
            h.toIntOrNull()?.takeIf { it in 1..MAX_GROUP_MEMBERS } ?: throw ApiException(HttpStatusCode.BadRequest, "bad_readers", "the reader count must be 1 to $MAX_GROUP_MEMBERS")
        } ?: 1
        // A lifetime of its own (the file of a status): past it the file is deleted, fetched or not.
        val keepHours = call.request.headers["X-Fc-Keep-Hours"]?.let { h ->
            h.toIntOrNull()?.takeIf { it in 1..deps.config.mediaTtlDays * 24 } ?: throw ApiException(HttpStatusCode.BadRequest, "bad_keep_hours", "the lifetime must be 1 to ${deps.config.mediaTtlDays * 24} hours")
        }
        val input = call.receiveChannel().toInputStream()
        val id = try {
            io { deps.media.store(me.userId, input, length, readers, keepHours) }
        } catch (e: MediaTooLargeException) {
            throw tooLarge
        } catch (e: MediaQuotaException) {
            throw ApiException(HttpStatusCode.PayloadTooLarge, "quota_exceeded", "your storage allowance is used up; it frees itself as files are delivered")
        } catch (e: MediaBusyException) {
            throw ApiException(HttpStatusCode.TooManyRequests, "too_many_uploads", "too many uploads at once; try again shortly")
        } catch (e: MediaStorageFullException) {
            throw ApiException(HttpStatusCode.InsufficientStorage, "storage_full", "the server cannot take files right now; try again later")
        }
        call.respond(MediaStored(id.toString()))
    }

    // A large file in pieces: begin, send piece after piece at the place the server names, finish. A connection that
    // drops costs one piece; the phone asks how much arrived and goes on from there.
    fun uploadFailure(e: Exception): ApiException? = when (e) {
        is MediaTooLargeException -> ApiException(HttpStatusCode.PayloadTooLarge, "too_large", "file is too large")
        is MediaQuotaException -> ApiException(HttpStatusCode.PayloadTooLarge, "quota_exceeded", "your storage allowance is used up; it frees itself as files are delivered")
        is MediaBusyException -> ApiException(HttpStatusCode.TooManyRequests, "too_many_uploads", "too many unfinished uploads; try again later")
        is MediaStorageFullException -> ApiException(HttpStatusCode.InsufficientStorage, "storage_full", "the server cannot take files right now; try again later")
        is MediaUploadMissingException -> ApiException(HttpStatusCode.NotFound, "not_found", "not found")
        is MediaWrongOffsetException -> ApiException(HttpStatusCode.Conflict, "wrong_offset", "the file continues at byte ${e.received}")
        is MediaIncompleteException -> ApiException(HttpStatusCode.Conflict, "incomplete", "the file is not all there yet")
        else -> null
    }
    suspend fun <T> upload(block: () -> T): T = try { io(block) } catch (e: Exception) { throw uploadFailure(e) ?: e }

    post("/v1/media/uploads") {
        val me = call.requireDevice(deps)
        // This request shares its address, and with it the proxy's generous size limit, with the files themselves.
        if ((call.request.contentLength() ?: Long.MAX_VALUE) > 1024) throw ApiException(HttpStatusCode.PayloadTooLarge, "too_large", "this request is a few bytes")
        val req = call.receive<UploadStart>()
        if (req.size <= 0) badRequest("a file has at least one byte")
        if (req.readers !in 1..MAX_GROUP_MEMBERS) throw ApiException(HttpStatusCode.BadRequest, "bad_readers", "the reader count must be 1 to $MAX_GROUP_MEMBERS")
        val id = upload { deps.media.begin(me.userId, req.size, req.readers) }
        call.respond(UploadState(id.toString(), 0))
    }

    get("/v1/media/uploads/{id}") {
        val me = call.requireDevice(deps)
        val id = uuidOrNull(call.parameters["id"]) ?: notFound()
        val received = io { deps.media.received(me.userId, id) } ?: notFound()
        call.respond(UploadState(id.toString(), received))
    }

    put("/v1/media/uploads/{id}") {
        val me = call.requireDevice(deps)
        val id = uuidOrNull(call.parameters["id"]) ?: notFound()
        val offset = call.request.headers["X-Fc-Offset"]?.toLongOrNull()?.takeIf { it >= 0 } ?: badRequest("the piece must say where it begins")
        val length = call.request.contentLength()
            ?: throw ApiException(HttpStatusCode.LengthRequired, "length_required", "the piece must state its size")
        if (length > deps.config.maxPostBytes) throw ApiException(HttpStatusCode.PayloadTooLarge, "too_large", "the piece is too large")
        val input = call.receiveChannel().toInputStream()
        val received = upload { deps.media.append(me.userId, id, offset, input, length) }
        call.respond(UploadState(id.toString(), received))
    }

    post("/v1/media/uploads/{id}/finish") {
        val me = call.requireDevice(deps)
        val id = uuidOrNull(call.parameters["id"]) ?: notFound()
        call.respond(MediaStored(upload { deps.media.finish(me.userId, id) }.toString()))
    }

    delete("/v1/media/uploads/{id}") {
        val me = call.requireDevice(deps)
        uuidOrNull(call.parameters["id"])?.let { id -> io { deps.media.cancel(me.userId, id) } }
        call.respond(buildJsonObject { put("ok", true) })
    }

    get("/v1/media/{id}") {
        call.requireDevice(deps)
        val id = uuidOrNull(call.parameters["id"]) ?: notFound()
        val file = deps.media.file(id) ?: notFound()
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Cache-Control", "no-store")
        call.respondFile(file)
    }

    // Called by a recipient once the file is safely on the phone, so the server keeps nothing longer than needed.
    delete("/v1/media/{id}") {
        val me = call.requireDevice(deps)
        uuidOrNull(call.parameters["id"])?.let { id -> io { deps.media.done(id, me.userId) } }
        call.respond(buildJsonObject { put("ok", true) })
    }

    post("/v1/admin/invites") {
        val me = call.requireAdmin(deps)
        call.respond(io { deps.invites.create(InviteKind.MEMBER, me.userId) })
    }

    get("/v1/admin/invites") {
        call.requireAdmin(deps)
        call.respond(io { deps.invites.open() })
    }

    delete("/v1/admin/members/{id}") {
        val me = call.requireAdmin(deps)
        val id = uuidOrNull(call.parameters["id"]) ?: notFound()
        if (id == me.userId) badRequest("an admin cannot remove himself")
        if (!io { deps.users.remove(id) }) notFound()
        deps.hub.kick(id)
        deps.hub.broadcast(ServerFrame.MembersChanged)
        call.respond(buildJsonObject { put("ok", true) })
    }
}

fun ApiException.toBody() = ApiError(code, message ?: code)
