package app.familychat.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.data.AccountEntity
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.libsignal.protocol.IdentityKeyPair
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Runs against the app's real container and the configured server, with an account the server does not know:
 * the server answers "unauthorized", exactly as it does after a removal or after a server database reset.
 */
@RunWith(AndroidJUnit4::class)
class RemovedKeepsDataTest {
    @Test fun chatsSurviveUntilTheOwnerConfirms() = runBlocking {
        val c = (ctx().applicationContext as FamilyChatApp).container
        c.ready.await()
        // Start from "no account", whatever an earlier run left behind.
        withTimeout(30_000) { c.session.first { it != Session.Loading } }
        if (c.session.value is Session.Active) withTimeout(30_000) { c.session.first { it == Session.Removed } }
        c.acknowledgeRemoved()
        c.accounts.clearEverything()

        val account = AccountEntity(UUID.randomUUID().toString(), 1, "token-the-server-does-not-know", false, "Me", "",
            registrationId = 1, identityKeyPair = IdentityKeyPair.generate().serialize())
        c.accounts.save(account)
        c.messages.insert(ChatMessage("m1", "peer", true, "keep me", 1, null, MsgStatus.SENT))
        c.activate(account)

        withTimeout(30_000) { c.session.first { it == Session.Removed } }
        assertNotNull(c.accounts.load(), "the account was wiped without asking")
        assertEquals(listOf("keep me"), c.messages.messages("peer").first().map { it.body })

        c.acknowledgeRemoved()
        assertEquals(Session.NoAccount, c.session.value)
        assertNull(c.accounts.load())
        assertEquals(emptyList(), c.messages.messages("peer").first())
    }
}
