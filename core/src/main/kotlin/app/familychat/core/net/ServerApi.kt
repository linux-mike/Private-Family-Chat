package app.familychat.core.net

import app.familychat.protocol.ApiError
import app.familychat.protocol.CreatedInvite
import app.familychat.protocol.InviteInfo
import app.familychat.protocol.Member
import app.familychat.protocol.PreKeyBundleDto
import app.familychat.protocol.PreKeyCount
import app.familychat.protocol.ProfileUpdate
import app.familychat.protocol.RegisterRequest
import app.familychat.protocol.RegisterResponse
import app.familychat.protocol.ReplenishRequest
import app.familychat.protocol.WireJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.File
import okhttp3.RequestBody.Companion.asRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** The server answered, but with an error. Network trouble surfaces as [IOException] instead. */
/** The server offered a file that cannot be the one a message describes. */
class MediaRejectedException(message: String) : Exception(message)

class ApiCallException(val status: Int, val code: String, message: String) : Exception(message)

class ServerApi(
    baseUrl: String,
    private val client: OkHttpClient = defaultHttpClient,
    private val tokenProvider: () -> String?,
) {
    private val base = baseUrl.trimEnd('/')
    private val json = "application/json".toMediaType()

    suspend fun inviteInfo(code: String): InviteInfo = call("GET", "/v1/invites/${enc(code)}")
    suspend fun register(req: RegisterRequest): RegisterResponse = call("POST", "/v1/register", body(req))
    suspend fun members(): List<Member> = call("GET", "/v1/members")
    /** The call relay and a pass for it, good for a few hours. */
    /**
     * The pass for the call relay. A call waits for this, so it gives up after a few seconds instead of the
     * half minute other requests may take.
     */
    suspend fun turn(): app.familychat.protocol.TurnServers = call("GET", "/v1/turn", using = quick)

    /** "This phone is in the room [key], in the call [callId]" — the answer says which call runs there and who is in it. */
    suspend fun enterRoom(key: String, callId: String, proof: String = ""): app.familychat.protocol.RoomPresence =
        call("PUT", "/v1/call-rooms/${enc(key)}", body(app.familychat.protocol.RoomEnter(callId, proof)), using = quick)
    suspend fun leaveRoom(key: String) { raw("DELETE", "/v1/call-rooms/${enc(key)}") }
    /** Who is in the room right now, without going in. */
    suspend fun peekRoom(key: String): app.familychat.protocol.RoomPresence = call("GET", "/v1/call-rooms/${enc(key)}", using = quick)

    private val quick: OkHttpClient by lazy { client.newBuilder().callTimeout(4, TimeUnit.SECONDS).build() }
    suspend fun bundle(userId: String, deviceId: Int): PreKeyBundleDto = call("GET", "/v1/users/${enc(userId)}/devices/$deviceId/bundle")
    suspend fun replenish(req: ReplenishRequest): PreKeyCount = call("POST", "/v1/prekeys", body(req))
    suspend fun preKeyCount(): PreKeyCount = call("GET", "/v1/prekeys/count")
    suspend fun updateProfile(p: ProfileUpdate) { raw("PUT", "/v1/profile", body(p)) }
    suspend fun setAvatar(bytes: ByteArray) { raw("PUT", "/v1/profile/avatar", bytes.toRequestBody("application/octet-stream".toMediaType())) }
    suspend fun createInvite(): CreatedInvite = call("POST", "/v1/admin/invites", ByteArray(0).toRequestBody())
    suspend fun openInvites(): List<CreatedInvite> = call("GET", "/v1/admin/invites")
    suspend fun removeMember(userId: String) { raw("DELETE", "/v1/admin/members/${enc(userId)}") }

    /** null when the member has no photo. */
    suspend fun avatar(userId: String): ByteArray? = try {
        raw("GET", "/v1/users/${enc(userId)}/avatar")
    } catch (e: ApiCallException) {
        if (e.status == 404) null else throw e
    }

    /** Uploads an already encrypted file and returns the id the server gave it. */
    /** [readers]: how many people will fetch the file; the server keeps it until that many have confirmed. */
    suspend fun uploadMedia(file: File, readers: Int = 1,
                            /** A lifetime of its own on the server, in hours; null: the general one. */
                            keepHours: Int? = null): String = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url("$base/v1/media").header("X-Fc-Readers", readers.coerceAtLeast(1).toString())
            .apply { if (keepHours != null) header("X-Fc-Keep-Hours", keepHours.toString()) }
            .post(file.asRequestBody("application/octet-stream".toMediaType())))
        client.newCall(req).execute().use { resp ->
            val bytes = resp.body.bytes()
            if (!resp.isSuccessful) throw failure(resp.code, bytes)
            try {
                WireJson.decodeFromString<app.familychat.protocol.MediaStored>(String(bytes, Charsets.UTF_8)).id
            } catch (e: kotlinx.serialization.SerializationException) {
                throw IOException("unexpected answer from the server", e)
            }
        }
    }

    // ---- large files: up in pieces ----

    /** Begins a file of [size] encrypted bytes that goes up in pieces. */
    suspend fun beginUpload(size: Long, readers: Int = 1): app.familychat.protocol.UploadState =
        call("POST", "/v1/media/uploads", body(app.familychat.protocol.UploadStart(size, readers.coerceAtLeast(1))))

    /** How much of an upload the server has. Fails with status 404 if it knows none by this id (any more). */
    suspend fun uploadState(id: String): app.familychat.protocol.UploadState = call("GET", "/v1/media/uploads/${enc(id)}")

    /** Sends [length] bytes of [file] from [offset] on. Fails with status 409 if the server's copy ends somewhere else. */
    suspend fun uploadPiece(id: String, file: File, offset: Long, length: Int): app.familychat.protocol.UploadState {
        val piece = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = length.toLong()
            override fun writeTo(sink: okio.BufferedSink) {
                java.io.RandomAccessFile(file, "r").use { f ->
                    f.seek(offset)
                    val buf = ByteArray(64 * 1024)
                    var left = length
                    while (left > 0) {
                        val n = f.read(buf, 0, minOf(buf.size, left))
                        if (n < 0) throw IOException("the file is shorter than it was")
                        sink.write(buf, 0, n)
                        left -= n
                    }
                }
            }
        }
        return call("PUT", "/v1/media/uploads/${enc(id)}", piece, headers = mapOf("X-Fc-Offset" to offset.toString()))
    }

    /** Turns a complete upload into a stored file and returns the id to put into the message. */
    suspend fun finishUpload(id: String): String =
        call<app.familychat.protocol.MediaStored>("POST", "/v1/media/uploads/${enc(id)}/finish", ByteArray(0).toRequestBody(null)).id

    suspend fun cancelUpload(id: String) { raw("DELETE", "/v1/media/uploads/${enc(id)}") }

    /**
     * Streams an encrypted file into [to]. If [to] already holds the beginning of it, only the rest is fetched.
     * Stops with [MediaRejectedException] as soon as there would be more than [maxBytes], so a wrong or hostile answer
     * cannot fill the phone. [onProgress] hears how many bytes are there.
     */
    suspend fun downloadMedia(id: String, to: File, maxBytes: Long, onProgress: (Long) -> Unit = {}) = withContext(Dispatchers.IO) {
        val have = if (to.isFile) to.length() else 0L
        if (have > maxBytes) throw MediaRejectedException("the part kept is larger than the file can be")
        val req = authed(Request.Builder().url("$base/v1/media/${enc(id)}").get().apply { if (have > 0) header("Range", "bytes=$have-") })
        client.newCall(req).execute().use { resp ->
            if (resp.code == 416 && have > 0) {
                // Nothing lies beyond what is here: either all of it is here already, or the part kept belongs to something else.
                val total = resp.header("Content-Range")?.substringAfter('/', "")?.toLongOrNull()
                resp.body.close()
                if (total == have) return@withContext
                to.delete()
                throw IOException("the part kept does not fit the server's file")
            }
            if (!resp.isSuccessful) throw failure(resp.code, resp.body.bytes())
            val rest = resp.code == 206 && have > 0
            if (rest) {
                // "bytes 1000-2999/3000": what comes must begin exactly where the part kept ends.
                val from = resp.header("Content-Range")?.substringAfter("bytes ", "")?.substringBefore('-')?.trim()?.toLongOrNull()
                if (from != have) { resp.body.close(); to.delete(); throw IOException("the server sent another part than asked for") }
            }
            var total = if (rest) have else 0L
            if (total + resp.body.contentLength().coerceAtLeast(0) > maxBytes) throw MediaRejectedException("the server's file is larger than announced")
            resp.body.byteStream().use { input ->
                java.io.FileOutputStream(to, rest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw MediaRejectedException("the server's file is larger than announced")
                        out.write(buf, 0, n)
                        onProgress(total)
                    }
                }
            }
        }
    }

    suspend fun deleteMedia(id: String) { raw("DELETE", "/v1/media/${enc(id)}") }

    /** The app as the server offers it for download, or null if it offers none. Needs no account. */
    suspend fun appRelease(): app.familychat.protocol.AppRelease? = try {
        call("GET", "/v1/app/release")
    } catch (e: ApiCallException) { if (e.status == 404) null else throw e }

    /**
     * Streams the app the server offers into [to]; [onProgress] hears how many bytes have arrived. Stops with
     * [MediaRejectedException] as soon as there is more than [maxBytes].
     */
    suspend fun downloadApp(to: File, maxBytes: Long, onProgress: (Long) -> Unit = {}) = withContext(Dispatchers.IO) {
        val job = coroutineContext
        client.newCall(Request.Builder().url("$base/app/familychat.apk").get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw failure(resp.code, resp.body.bytes())
            if (resp.body.contentLength() > maxBytes) throw MediaRejectedException("the server's file is larger than announced")
            resp.body.byteStream().use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw MediaRejectedException("the server's file is larger than announced")
                        job.ensureActive()   // given up meanwhile: stop here, not at the end of the file
                        out.write(buf, 0, n)
                        onProgress(total)
                    }
                }
            }
        }
    }

    private fun authed(b: Request.Builder): Request = b.apply { tokenProvider()?.let { header("Authorization", "Bearer $it") } }.build()

    private fun failure(status: Int, bytes: ByteArray): ApiCallException {
        val err = runCatching { WireJson.decodeFromString<ApiError>(String(bytes, Charsets.UTF_8)) }.getOrNull()
        return ApiCallException(status, err?.code ?: "http_$status", err?.message ?: "request failed ($status)")
    }

    fun avatarUrl(userId: String, version: Int) = "$base/v1/users/${enc(userId)}/avatar?v=$version"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private inline fun <reified T> body(v: T): RequestBody = WireJson.encodeToString(v).toRequestBody(json)

    private suspend inline fun <reified T> call(method: String, path: String, body: RequestBody? = null, using: OkHttpClient = client, headers: Map<String, String> = emptyMap()): T {
        val bytes = raw(method, path, body, using, headers)
        return try {
            WireJson.decodeFromString<T>(String(bytes, Charsets.UTF_8))
        } catch (e: kotlinx.serialization.SerializationException) {
            throw IOException("unexpected answer from the server", e)
        }
    }

    private suspend fun raw(method: String, path: String, body: RequestBody? = null, using: OkHttpClient = client, headers: Map<String, String> = emptyMap()): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(base + path).method(method, body).apply {
            headers.forEach { (k, v) -> header(k, v) }
            tokenProvider()?.let { header("Authorization", "Bearer $it") }
        }.build()
        using.newCall(req).execute().use { resp ->
            val bytes = resp.body.bytes()
            if (!resp.isSuccessful) {
                val err = runCatching { WireJson.decodeFromString<ApiError>(String(bytes, Charsets.UTF_8)) }.getOrNull()
                throw ApiCallException(resp.code, err?.code ?: "http_${resp.code}", err?.message ?: "request failed (${resp.code})")
            }
            bytes
        }
    }

    companion object {
        val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
                .pingInterval(120, TimeUnit.SECONDS)
                .build()
        }
    }
}
