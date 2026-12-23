package app.familychat.server

import app.familychat.protocol.ApiError
import app.familychat.protocol.InviteKind
import app.familychat.protocol.WireJson
import app.familychat.server.http.ApiException
import app.familychat.server.http.apiRoutes
import app.familychat.server.http.toBody
import app.familychat.server.ws.wsRoute
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private val log = LoggerFactory.getLogger("familychat")

fun Application.familyChat(deps: Deps) {
    install(ContentNegotiation) { json(WireJson) }
    // A download that broke off goes on where it stopped instead of beginning again.
    install(io.ktor.server.plugins.partialcontent.PartialContent)
    install(WebSockets) {
        pingPeriod = 50.seconds
        timeout = 90.seconds
        maxFrameSize = 1024 * 1024
    }
    install(StatusPages) {
        exception<ApiException> { call, e -> call.respond(e.status, e.toBody()) }
        exception<BadRequestException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ApiError("bad_request", "malformed request")) }
        exception<Throwable> { call, e ->
            log.error("unhandled error on {}", call.request.local.uri.substringBefore('?'), e)
            call.respond(HttpStatusCode.InternalServerError, ApiError("server_error", "something went wrong"))
        }
    }
    routing {
        apiRoutes(deps)
        wsRoute(deps)
    }
    launch {
        while (true) {
            runCatching { deps.envelopes.purgeOlderThan(deps.config.envelopeTtlDays) }
                .onSuccess { if (it > 0) log.info("purged {} undelivered envelopes older than {} days", it, deps.config.envelopeTtlDays) }
                .onFailure { log.warn("purge failed", it) }
            runCatching { deps.media.purgeExpired() }
                .onSuccess { if (it > 0) log.info("purged {} media files whose own lifetime was over", it) }
                .onFailure { log.warn("media expiry purge failed", it) }
            runCatching { deps.media.purgeOlderThan(deps.config.mediaTtlDays) }
                .onSuccess { if (it > 0) log.info("purged {} media files older than {} days", it, deps.config.mediaTtlDays) }
                .onFailure { log.warn("media purge failed", it) }
            delay(1.hours)
        }
    }
}

fun main(args: Array<String>) {
    val config = Config.fromEnv()
    val db = Db(config)
    Migrations.run(db)
    val deps = Deps(db, config)
    when (args.firstOrNull()) {
        "admin-code" -> { println(deps.invites.create(InviteKind.ADMIN_SETUP, null).code); db.close() }
        "invite-code" -> { println(deps.invites.create(InviteKind.MEMBER, null).code); db.close() }
        null -> {
            log.info("starting on {}:{} for {}", config.bindHost, config.port, config.publicUrl)
            embeddedServer(Netty, port = config.port, host = config.bindHost) { familyChat(deps) }.start(wait = true)
        }
        else -> { System.err.println("usage: server [admin-code|invite-code]"); db.close(); kotlin.system.exitProcess(2) }
    }
}
