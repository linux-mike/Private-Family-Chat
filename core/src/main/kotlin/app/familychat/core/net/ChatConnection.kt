package app.familychat.core.net

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.ServerFrame
import app.familychat.protocol.WireJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.coroutines.coroutineContext

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED, UNAUTHORIZED }

private const val CLOSE_UNAUTHORIZED = 4401
private const val BACKOFF_START_MS = 1_000L
private const val BACKOFF_MAX_MS = 60_000L

/**
 * The always-on WebSocket to the server. Reconnects by itself with a back-off of 1 s doubling to 60 s;
 * stops for good when the server says this device is no longer authorised.
 */
class ChatConnection(
    baseUrl: String,
    private val tokenProvider: () -> String?,
    private val scope: CoroutineScope,
    private val client: OkHttpClient = ServerApi.defaultHttpClient,
) {
    private val wsUrl = baseUrl.trimEnd('/').replaceFirst("http", "ws") + "/v1/ws"
    private val _state = MutableStateFlow(ConnState.DISCONNECTED)
    val state: StateFlow<ConnState> = _state
    private val frames = Channel<ServerFrame>(Channel.UNLIMITED)
    val incoming: Flow<ServerFrame> = frames.receiveAsFlow()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Test hook: return false to swallow a frame as if it had been lost on the wire. */
    /** Test hook: return false to lose an outgoing frame silently, as a dying connection does before anyone notices. */
    @Volatile var sendFilter: ((ClientFrame) -> Boolean)? = null
    @Volatile var frameFilter: ((ServerFrame) -> Boolean)? = null

    /** Counts the connections made so far; goes up before the first frame of a new one is handed out. */
    @Volatile var generation = 0
        private set

    @Synchronized fun start() {
        if (job?.isActive == true) return
        job = scope.launch { runLoop() }
    }

    @Synchronized fun stop() {
        job?.cancel(); job = null
        socket?.close(1000, null); socket = null
        _state.value = ConnState.DISCONNECTED
    }

    /** Skip the remaining back-off, e.g. when the network just came back. */
    fun retryNow() { wake.trySend(Unit) }

    fun send(frame: ClientFrame): Boolean {
        if (_state.value != ConnState.CONNECTED) return false
        if (sendFilter?.invoke(frame) == false) return true
        return socket?.send(WireJson.encodeToString<ClientFrame>(frame)) == true
    }

    /** Test hook: kills the TCP connection without a goodbye. */
    fun dropForTest() { socket?.cancel() }

    private suspend fun runLoop() {
        var backoff = BACKOFF_START_MS
        while (coroutineContext.isActive) {
            val token = tokenProvider()
            if (token == null) {
                _state.value = ConnState.DISCONNECTED
                withTimeoutOrNull(BACKOFF_MAX_MS) { wake.receive() }
                continue
            }
            _state.value = ConnState.CONNECTING
            val closed = CompletableDeferred<Int>()
            var opened = false
            val ws = client.newWebSocket(
                Request.Builder().url(wsUrl).header("Authorization", "Bearer $token").build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        opened = true
                        socket = webSocket
                        generation++
                        _state.value = ConnState.CONNECTED
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = runCatching { WireJson.decodeFromString<ServerFrame>(text) }.getOrNull() ?: return
                        if (frameFilter?.invoke(frame) == false) return
                        frames.trySend(frame)
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        closed.complete(code)
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(code) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        closed.complete(if (response?.code == 401) CLOSE_UNAUTHORIZED else -1)
                    }
                },
            )
            val code = try {
                closed.await()
            } catch (e: CancellationException) {
                ws.cancel()
                throw e
            }
            socket = null
            if (code == CLOSE_UNAUTHORIZED) {
                _state.value = ConnState.UNAUTHORIZED
                return
            }
            _state.value = ConnState.DISCONNECTED
            if (opened) backoff = BACKOFF_START_MS
            withTimeoutOrNull(backoff) { wake.receive() }
            backoff = (backoff * 2).coerceAtMost(BACKOFF_MAX_MS)
        }
    }
}
