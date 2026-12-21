package app.familychat.server.http

import app.familychat.server.Deps
import app.familychat.server.repo.AuthedDevice
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ApiException(val status: HttpStatusCode, val code: String, message: String) : RuntimeException(message)

fun badRequest(message: String): Nothing = throw ApiException(HttpStatusCode.BadRequest, "bad_request", message)
fun notFound(): Nothing = throw ApiException(HttpStatusCode.NotFound, "not_found", "not found")

/** Database calls block; keep them off the event loop. */
suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

fun ApplicationCall.bearerToken(): String? =
    request.headers[HttpHeaders.Authorization]?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()?.takeIf { it.isNotEmpty() }

suspend fun ApplicationCall.deviceOrNull(deps: Deps): AuthedDevice? = bearerToken()?.let { t -> io { deps.users.byToken(t) } }

suspend fun ApplicationCall.requireDevice(deps: Deps): AuthedDevice =
    deviceOrNull(deps) ?: throw ApiException(HttpStatusCode.Unauthorized, "unauthorized", "sign-in required")

suspend fun ApplicationCall.requireAdmin(deps: Deps): AuthedDevice =
    requireDevice(deps).also { if (!it.isAdmin) throw ApiException(HttpStatusCode.Forbidden, "forbidden", "admin only") }

/** nginx overwrites X-Real-IP with the peer address, so a client cannot spoof it. */
fun ApplicationCall.clientIp(): String = request.headers["X-Real-IP"] ?: request.local.remoteHost
