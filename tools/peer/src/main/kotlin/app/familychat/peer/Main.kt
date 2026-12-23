package app.familychat.peer

import app.familychat.core.msg.OutgoingAttachment
import app.familychat.protocol.AttachmentKind
import app.familychat.core.crypto.CryptoEngine
import app.familychat.core.crypto.InMemorySignalStore
import app.familychat.core.crypto.PeerAddress
import app.familychat.core.msg.EngineEvent
import app.familychat.core.msg.InMemoryMessageStore
import app.familychat.core.msg.MessageEngine
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.registerAccount
import app.familychat.core.net.ChatConnection
import app.familychat.core.net.ServerApi
import app.familychat.protocol.RegisterResponse
import app.familychat.protocol.WireJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.system.exitProcess

/** Everything the peer needs to come back as the same person. Contains private keys: the file is kept 0600. */
@Serializable
data class PeerState(val server: String, val account: RegisterResponse, val signal: Map<String, String>, val nextPreKeyId: Int = 102,
                     /** The groups this peer is in: without them it could not answer in a group after a restart. */
                     val groups: List<SavedGroup> = emptyList())

@Serializable
data class SavedMember(val userId: String, val admin: Boolean = false, val since: Long = 0)

@Serializable
data class SavedGroup(val id: String, val name: String, val description: String = "", val photo: String? = null, val members: List<SavedMember>,
                      val revision: Long, val lastEditor: String, val createdAt: Long, val selfSince: Long = 0,
                      /** The rules of the group. None in a file from before them: admins decide, as it was. */
                      val settings: app.familychat.protocol.GroupSettings? = null) {
    fun toGroup() = app.familychat.core.msg.Group(id, name, description, photo, members.map { app.familychat.core.msg.GroupMember(it.userId, it.admin, it.since) },
        revision, lastEditor, createdAt, selfSince, settings = settings?.sanitized() ?: app.familychat.protocol.GroupSettings())
}

private fun app.familychat.core.msg.Group.saved() = SavedGroup(id, name, description, photo, members.map { SavedMember(it.userId, it.admin, it.since) }, revision, lastEditor, createdAt, selfSince, settings)

private fun save(file: File, state: PeerState) {
    val tmp = File(file.parentFile ?: File("."), file.name + ".tmp")
    tmp.writeText(WireJson.encodeToString(state))
    runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

private fun usage(): Nothing {
    System.err.println(
        """usage:
  peer register --server URL --invite CODE --name NAME --state FILE
  peer run      --state FILE [--echo]      (type "<name or userId>: text" to send, "<name>: @/path/to/file" to send a file)
  peer members  --state FILE"""
    )
    exitProcess(2)
}

private fun opts(args: List<String>): Map<String, String> {
    val m = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) usage()
        if (a == "--echo") { m["echo"] = "true"; i++ } else { m[a.removePrefix("--")] = args.getOrNull(i + 1) ?: usage(); i += 2 }
    }
    return m
}

fun main(args: Array<String>) {
    if (args.isEmpty()) usage()
    val o = opts(args.drop(1))
    val stateFile = File(o["state"] ?: usage())
    runBlocking {
        when (args[0]) {
            "register" -> {
                val server = o["server"] ?: usage()
                val signal = InMemorySignalStore.create()
                val account = registerAccount(ServerApi(server) { null }, signal, o["invite"] ?: usage(), o["name"] ?: usage())
                save(stateFile, PeerState(server, account, signal.toSnapshot()))
                println("registered ${o["name"]} as ${account.userId}")
            }
            "members" -> {
                val st = WireJson.decodeFromString<PeerState>(stateFile.readText())
                ServerApi(st.server) { st.account.authToken }.members().forEach { println("${it.userId}  ${it.displayName}${if (it.isAdmin) "  (admin)" else ""}") }
            }
            "run" -> run(stateFile, o["echo"] == "true")
            else -> usage()
        }
    }
    exitProcess(0)
}

private suspend fun run(stateFile: File, echo: Boolean) {
    var st = WireJson.decodeFromString<PeerState>(stateFile.readText())
    val signal = InMemorySignalStore.fromSnapshot(st.signal)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val api = ServerApi(st.server) { st.account.authToken }
    val self = PeerAddress(st.account.userId, st.account.deviceId)
    val store = InMemoryMessageStore()
    val groups = app.familychat.core.msg.InMemoryGroupStore()
    st.groups.forEach { groups.save(it.toGroup()) }
    val lock = Any()
    fun persist() = synchronized(lock) { st = st.copy(signal = signal.toSnapshot()); save(stateFile, st) }
    val engine = MessageEngine(self, api, ChatConnection(st.server, { st.account.authToken }, scope), CryptoEngine(signal, self), signal, store, scope,
        preKeyIds = { count -> synchronized(lock) { val start = st.nextPreKeyId; st = st.copy(nextPreKeyId = start + count); start } },
        // This peer never opens what it receives: it leaves files on the server and passes them back as they are.
        autoDownload = { false }, deleteAfterDownload = false, groups = groups)
    Runtime.getRuntime().addShutdownHook(Thread { persist() })

    suspend fun name(userId: String) = runCatching { api.members().firstOrNull { it.userId == userId }?.displayName }.getOrNull() ?: userId

    scope.launch {
        engine.events.collect { e ->
            when (e) {
                is EngineEvent.MessageReceived -> {
                    val m = e.message
                    when (m.kind) {
                        MsgKind.TEXT -> {
                            val att = m.attachment
                            val file = att?.let { " (${it.kind.name.lowercase()}, ${it.size} bytes)" }.orEmpty()
                            // In a group the chat is the group, and the writer is one of its members.
                            val from = m.senderUserId?.let { who -> "${groups.group(app.familychat.protocol.groupIdOf(m.peerUserId).orEmpty())?.name ?: "group"} / ${name(who)}" } ?: name(m.peerUserId)
                            println("[$from] ${m.body}$file")
                            engine.markRead(m.peerUserId)
                            if (echo) {
                                engine.setTyping(m.peerUserId, true)
                                delay(1200)
                                engine.setTyping(m.peerUserId, false)
                                // where it may not write (a group whose admins alone do, a person who blocked it) it stays silent
                                try {
                                    when {
                                        att != null -> engine.forwardAttachment(m.peerUserId, att, if (m.body.isEmpty()) "" else "Echo: ${m.body}")
                                        else -> engine.sendText(m.peerUserId, "Echo: ${m.body}")
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    println("  (no answer: ${e.message})")
                                }
                            }
                        }
                        MsgKind.UNDECRYPTABLE -> println("[${name(m.peerUserId)}] (a message could not be decrypted)")
                        MsgKind.UNSUPPORTED -> println("[${name(m.peerUserId)}] (a message from a newer version)")
                        MsgKind.CALL -> Unit
                        MsgKind.SECURITY_CODE_CHANGED -> println("[${name(m.peerUserId)}] (security code changed)")
                        MsgKind.GROUP_NOTE -> println("  (a group changed)")
                        MsgKind.CHANGE, MsgKind.PIN_NOTE, MsgKind.CLEARED -> Unit   // never handed out as a message
                    }
                }
                is EngineEvent.StatusChanged -> println("  status ${e.messageId.take(8)} -> ${e.status}")
                is EngineEvent.AttachmentChanged -> Unit
                is EngineEvent.MessageChanged -> println("  message ${e.messageId.take(8)} was edited, deleted or reacted to")
                is EngineEvent.TypingChanged -> if (e.typing) println("  ${name(e.peerUserId)} is typing…")
                is EngineEvent.GroupChanged -> {
                    val all = groups.groups().map { it.saved() }
                    synchronized(lock) { st = st.copy(groups = all) }
                }
                is EngineEvent.JoinRefused -> Unit   // it never follows a group's link
                EngineEvent.MembersChanged -> println("  (member list changed)")
                EngineEvent.StoriesChanged -> Unit   // it keeps what it is sent for a day and never looks at it
                EngineEvent.Unauthorized -> { println("removed from this server — stopping"); exitProcess(3) }
            }
            persist()
        }
    }
    // Nobody is here to talk: every call is turned down at once, so the caller is not left ringing.
    engine.calls = object : app.familychat.core.call.CallSignals {
        override suspend fun onSignal(fromUserId: String, signal: app.familychat.protocol.Content.Call, serverTimestamp: Long, backlog: Boolean) {
            if (signal.signal != app.familychat.protocol.CallSignal.OFFER || backlog) return
            println("[${name(fromUserId)}] (called; declined)")
            engine.sendCallSignal(fromUserId, app.familychat.protocol.Content.Call(java.util.UUID.randomUUID().toString(), signal.callId,
                app.familychat.protocol.CallSignal.HANGUP, reason = app.familychat.protocol.HangupReason.DECLINED, sentAt = System.currentTimeMillis()))
        }
        override suspend fun onBacklogDone() {}
    }
    engine.start()
    println("running as ${st.account.userId}${if (echo) " (echo mode)" else ""}")

    // Lines typed on stdin: "<name or userId>: text". With no stdin (a container), just keep running.
    val lines = generateSequence(::readLine)
    for (line in lines) {
        val to = line.substringBefore(':', "").trim()
        val text = line.substringAfter(':', "").trim()
        if (to.isEmpty() || text.isEmpty()) { println("format: <name or userId>: text"); continue }
        val member = runCatching { api.members() }.getOrDefault(emptyList()).firstOrNull { it.userId == to || it.displayName.equals(to, ignoreCase = true) }
        if (member == null) { println("no such member: $to"); continue }
        if (text.startsWith("@")) {
            val file = File(text.removePrefix("@").trim())
            if (!file.isFile) { println("no such file: $file"); continue }
            val type = runCatching { Files.probeContentType(file.toPath()) }.getOrNull() ?: "application/octet-stream"
            val kind = when {
                type.startsWith("image/") -> AttachmentKind.IMAGE
                type.startsWith("video/") -> AttachmentKind.VIDEO
                else -> AttachmentKind.FILE
            }
            engine.sendAttachment(member.userId, file, OutgoingAttachment(kind, type, file.name))
        } else {
            engine.sendText(member.userId, text)
        }
        persist()
    }
    while (true) delay(60_000)
}
