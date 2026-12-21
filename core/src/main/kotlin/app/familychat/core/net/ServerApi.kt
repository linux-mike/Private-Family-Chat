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
    suspend fun uploadMedia(file: File, readers: Int = 1): String = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url("$base/v1/media").header("X-Fc-Readers", readers.coerceAtLeast(1).toString())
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

    /**
     * Streams an encrypted file into [to]. Stops with [MediaRejectedException] as soon as the server sends more than
     * [maxBytes], so a wrong or hostile answer cannot fill the phone.
     */
    suspend fun downloadMedia(id: String, to: File, maxBytes: Long) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url("$base/v1/media/${enc(id)}").get())
        client.newCall(req).execute().use { resp ->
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
                        out.write(buf, 0, n)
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

    private suspend inline fun <reified T> call(method: String, path: String, body: RequestBody? = null, using: OkHttpClient = client): T {
        val bytes = raw(method, path, body, using)
        return try {
            WireJson.decodeFromString<T>(String(bytes, Charsets.UTF_8))
        } catch (e: kotlinx.serialization.SerializationException) {
            throw IOException("unexpected answer from the server", e)
        }
    }

    private suspend fun raw(method: String, path: String, body: RequestBody? = null, using: OkHttpClient = client): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(base + path).method(method, body).apply {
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
