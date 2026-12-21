package app.familychat.server

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.CreatedInvite
import app.familychat.protocol.InviteKind
import app.familychat.protocol.RegisterRequest
import app.familychat.protocol.RegisterResponse
import app.familychat.protocol.ServerFrame
import app.familychat.protocol.WireJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString

class Harness(val deps: Deps, val http: HttpClient) {
    fun HttpRequestBuilder.auth(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    suspend fun join(name: String, kind: InviteKind = InviteKind.MEMBER, oneTime: Int = 3): RegisterResponse {
        val code = deps.invites.create(kind, null).code
        return http.post("/v1/register") { contentType(ContentType.Application.Json); setBody(RegisterRequest(code, name, fakeKeys(oneTime))) }.body()
    }

    suspend fun socket(token: String, block: suspend DefaultClientWebSocketSession.() -> Unit) =
        http.webSocket("/v1/ws", request = { auth(token) }) { block() }
}

suspend fun DefaultClientWebSocketSession.sendFrame(f: ClientFrame) = send(Frame.Text(WireJson.encodeToString<ClientFrame>(f)))

suspend fun DefaultClientWebSocketSession.next(): ServerFrame = withTimeout(5000) {
    WireJson.decodeFromString<ServerFrame>((incoming.receive() as Frame.Text).readText())
}

suspend fun DefaultClientWebSocketSession.nextOrNull(ms: Long = 400): ServerFrame? = withTimeoutOrNull(ms) {
    WireJson.decodeFromString<ServerFrame>((incoming.receive() as Frame.Text).readText())
}

/** Reads frames until the backlog marker, returning the delivered envelopes before it. */
suspend fun DefaultClientWebSocketSession.backlog(): List<ServerFrame.Deliver> = buildList {
    while (true) { val f = next(); if (f is ServerFrame.QueueEmpty) break; if (f is ServerFrame.Deliver) add(f) }
}

fun withApp(registerLimitPerHour: Int = 10, config: Config = TestDb.config(), block: suspend ApplicationTestBuilder.(Harness) -> Unit) = testApplication {
    val db = TestDb.fresh()
    val deps = Deps(db, config, registerLimitPerHour = registerLimitPerHour)
    application { familyChat(deps) }
    val http = createClient {
        install(ContentNegotiation) { json(WireJson) }
        install(WebSockets)
    }
    try { block(Harness(deps, http)) } finally { db.close() }
}
