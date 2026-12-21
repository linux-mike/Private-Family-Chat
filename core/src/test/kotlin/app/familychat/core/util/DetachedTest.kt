package app.familychat.core.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DetachedTest {
    @Test fun `the work finishes even when the caller is cancelled half-way`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val mayFinish = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val screen = launch(Dispatchers.Default) {
            runIn(owner) { started.complete(Unit); mayFinish.await(); finished.complete(Unit) }
        }
        started.await()
        screen.cancelAndJoin()          // the screen that asked goes away
        mayFinish.complete(Unit)
        withTimeout(2000) { finished.await() }
        assertTrue(finished.isCompleted)
        owner.cancel()
    }

    @Test fun `the caller gets the result`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        assertEquals(42, runIn(owner) { 42 })
        owner.cancel()
    }
}
