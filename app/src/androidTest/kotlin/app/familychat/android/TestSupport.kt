package app.familychat.android

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.familychat.android.data.AccountEntity
import app.familychat.android.data.AppDb
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import org.signal.libsignal.protocol.IdentityKeyPair
import java.io.File
import java.security.SecureRandom
import java.util.UUID

internal fun ctx(): Context = InstrumentationRegistry.getInstrumentation().targetContext

/** A throw-away encrypted database with its own random key; never touches the app's real database. */
internal class TestDb(
    val name: String = "test-${UUID.randomUUID()}.db",
    val key: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) },
) {
    fun open(): AppDb = AppDb.open(ctx(), name, key)

    /** The database file and its side files (-wal, -shm, -journal). */
    fun files(): List<File> {
        val main = ctx().getDatabasePath(name)
        return main.parentFile?.listFiles { f -> f.name.startsWith(name) }?.toList().orEmpty()
    }

    fun delete() {
        files().forEach { it.delete() }
    }
}

internal fun ByteArray.indexOfSequence(needle: ByteArray): Int {
    if (needle.isEmpty()) return 0
    outer@ for (i in 0..size - needle.size) {
        for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
        return i
    }
    return -1
}

internal fun account(
    token: String = "token-1",
    identity: IdentityKeyPair = IdentityKeyPair.generate(),
    registrationId: Int = 4711,
) = AccountEntity(
    userId = "me-id",
    deviceId = 1,
    token = token,
    isAdmin = true,
    displayName = "Me",
    about = "hello",
    registrationId = registrationId,
    identityKeyPair = identity.serialize(),
)

internal fun msg(
    id: String,
    peer: String = "bob-id",
    outgoing: Boolean = false,
    status: MsgStatus = if (outgoing) MsgStatus.PENDING else MsgStatus.RECEIVED,
    kind: MsgKind = MsgKind.TEXT,
    body: String = "body of $id",
    sentAt: Long = 1_700_000_000_000,
) = ChatMessage(id, peer, outgoing, body, sentAt, serverTimestamp = null, status = status, kind = kind)
