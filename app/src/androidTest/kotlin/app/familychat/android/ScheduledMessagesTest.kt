package app.familychat.android

import app.familychat.android.data.RoomMessageStore
import app.familychat.android.data.ScheduledMessage
import app.familychat.android.data.ScheduledStore
import app.familychat.android.sync.Scheduler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Messages written now and sent later: where they wait, and how each goes out exactly once. */
class ScheduledMessagesTest {
    private val t = TestDb()
    private lateinit var store: ScheduledStore
    private lateinit var chats: RoomMessageStore
    private var now = 1_000_000L
    private val sent = CopyOnWriteArrayList<ScheduledMessage>()
    private var refuse = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun setUp() { val db = t.open(); store = ScheduledStore(db) { now }; chats = RoomMessageStore(db) { now } }
    @After fun tearDown() { scope.cancel(); t.delete() }

    private fun scheduler() = Scheduler(store, { now }, wasSent = { chats.hasOutgoing(it) },
        send = { m -> if (refuse) false else { chats.insert(msg(m.id, peer = m.peerUserId, outgoing = true, body = m.body)); sent += m; true } })

    @Test fun whatIsSetForLaterWaitsInItsChatTheNextOneFirst() = runBlocking {
        val late = store.add("bob-id", "happy new year", now + 9_000)
        val soon = store.add("bob-id", "on my way", now + 2_000)
        store.add("ann-id", "for ann", now + 5_000)
        assertEquals(listOf(soon, late), store.ofChat("bob-id").first())
        assertEquals(now + 2_000, store.next().first())
        assertEquals(soon, store.get(soon.id))
        assertFalse(soon.failed)
    }

    @Test fun nothingEmptyOrEndlessCanBeSetForLater() = runBlocking {
        assertFails { store.add("bob-id", "   ", now + 5_000) }
        assertFails { store.add("bob-id", "x".repeat(16_001), now + 5_000) }
        assertNull(store.next().first())
    }

    @Test fun onlyWhatIsDueGoesOutInTheOrderItWasSetFor() = runBlocking {
        val second = store.add("bob-id", "second", now + 2_000)
        val first = store.add("bob-id", "first", now + 1_000)
        val later = store.add("bob-id", "later", now + 60_000)
        val s = scheduler()
        assertEquals(0, s.sendDue())
        now += 2_000
        assertEquals(2, s.sendDue())
        assertEquals(listOf(first, second), sent)
        assertEquals(listOf(later), store.ofChat("bob-id").first())
        assertEquals(listOf("first", "second"), chats.messages("bob-id").first().map { it.body })
        assertEquals(0, s.sendDue())   // and not a second time
        assertEquals(2, sent.size)
    }

    @Test fun aMessageThatWentOutJustBeforeTheAppEndedIsNotSentAgain() = runBlocking {
        val m = store.add("bob-id", "only once", now + 1_000)
        // the app ended after the message reached the chat and before its waiting entry was cleared
        chats.insert(msg(m.id, peer = "bob-id", outgoing = true, body = m.body))
        now += 5_000
        assertEquals(0, scheduler().sendDue())
        assertTrue(sent.isEmpty())
        assertEquals(emptyList(), store.ofChat("bob-id").first())
        assertEquals(listOf("only once"), chats.messages("bob-id").first().map { it.body })
    }

    @Test fun whereTheChatNoLongerTakesMessagesTheMessageStaysAndSaysSo() = runBlocking {
        val m = store.add("g:left", "too late", now + 1_000)
        refuse = true
        now += 5_000
        val s = scheduler()
        assertEquals(0, s.sendDue())
        assertEquals(listOf(m.copy(failed = true)), store.ofChat("g:left").first())
        assertNull(store.next().first())            // it does not come up again by itself …
        assertEquals(0, s.sendDue())
        refuse = false
        assertTrue(store.move(m.id, now + 3_000))   // … until the person gives it another time
        assertEquals(now + 3_000, store.next().first())
        now += 3_000
        assertEquals(1, s.sendDue())
    }

    @Test fun sendNowDoesNotWaitForTheTime() = runBlocking {
        val m = store.add("bob-id", "now then", now + 3600_000)
        val s = scheduler()
        assertTrue(s.sendNow(m.id))
        assertEquals(listOf(m), sent)
        assertFalse(s.sendNow(m.id))   // gone
        assertFalse(s.sendNow("no-such-id"))
        assertEquals(1, sent.size)
    }

    @Test fun aRemovedMessageIsNotSentAndDeletingTheChatRemovesWhatWaitedInIt() = runBlocking {
        val gone = store.add("bob-id", "changed my mind", now + 1_000)
        store.add("bob-id", "with the chat", now + 1_000)
        val stays = store.add("ann-id", "for ann", now + 1_000)
        assertTrue(store.remove(gone.id)); assertFalse(store.remove(gone.id))
        chats.deleteChat("bob-id")
        now += 5_000
        assertEquals(1, scheduler().sendDue())
        assertEquals(listOf(stays), sent)
    }

    @Test fun theTimerSleepsUntilTheNextOneIsDueAndWakesEarlierForOneSetMeanwhile() = runBlocking {
        val naps = Channel<Long>(Channel.UNLIMITED)
        val wake = Channel<Unit>(Channel.UNLIMITED)
        val alarms = CopyOnWriteArrayList<Long?>()
        val running = scope.launch { scheduler().run(onNext = { alarms += it }, sleep = { ms -> naps.send(ms); wake.receive() }) }
        suspend fun nap() = withTimeout(5_000) { naps.receive() }
        suspend fun until(what: () -> Boolean) = withTimeout(5_000) { while (!what()) kotlinx.coroutines.delay(20) }

        until { alarms.size == 1 }
        assertNull(alarms[0])                          // nothing waits: no alarm
        val late = store.add("bob-id", "late", now + 60_000)
        assertEquals(60_000, nap())
        val soon = store.add("bob-id", "soon", now + 10_000)   // set while asleep for the other: the nap starts over
        assertEquals(10_000, nap())
        now += 10_000; wake.send(Unit)
        until { sent.size == 1 }
        assertEquals(listOf(soon), sent.toList())
        assertEquals(50_000, nap())                    // back to waiting for the first
        now += 50_000; wake.send(Unit)
        until { sent.size == 2 }
        assertEquals(listOf(soon, late), sent.toList())
        until { alarms.last() == null }
        assertEquals(listOf(null, late.sendAt, soon.sendAt, late.sendAt, null), alarms.toList())
        running.cancel()
    }

    @Test fun severalThatWereDueWhileTheAppWasNotRunningAllGoOutInFull() = runBlocking {
        val first = store.add("bob-id", "first", now + 1_000)
        val second = store.add("bob-id", "second", now + 2_000)
        val third = store.add("bob-id", "third", now + 3_000)
        now += 3600_000
        val handedOver = CopyOnWriteArrayList<String>()
        val log = CopyOnWriteArrayList<String>()
        val t0 = System.currentTimeMillis()
        fun note(what: String) { log += "${System.currentTimeMillis() - t0}:$what" }
        // sending takes a moment: put into the chat first, onto the wire after
        val slow = Scheduler(store, { now }, wasSent = { chats.hasOutgoing(it) }, send = { m ->
            note("start ${m.body}")
            chats.insert(msg(m.id, peer = m.peerUserId, outgoing = true, body = m.body))
            try { kotlinx.coroutines.delay(200) } catch (e: kotlinx.coroutines.CancellationException) { note("cut ${m.body}"); throw e }
            handedOver += m.body; note("end ${m.body}"); true })
        val running = scope.launch { slow.run(onNext = { note("next $it") }, sleep = { error("nothing to wait for") }) }
        withTimeout(8_000) { while (store.due(now).isNotEmpty()) kotlinx.coroutines.delay(20) }
        kotlinx.coroutines.delay(600)
        assertEquals(listOf("first", "second", "third"), handedOver.toList(), "each one went all the way out: $log")
        assertTrue(listOf(first, second, third).all { chats.hasOutgoing(it.id) })
        running.cancel()
    }

    @Test fun whatWasDueWhileTheAppWasNotRunningGoesOutWhenItStarts() = runBlocking {
        val m = store.add("bob-id", "overdue", now + 1_000)
        now += 3600_000
        val running = scope.launch { scheduler().run(sleep = { error("nothing to wait for") }) }
        withTimeout(5_000) { while (sent.isEmpty()) kotlinx.coroutines.delay(20) }
        assertEquals(listOf(m), sent.toList())
        running.cancel()
    }
}
