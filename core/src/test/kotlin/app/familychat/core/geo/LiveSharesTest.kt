package app.familychat.core.geo

import app.familychat.protocol.Position
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class LiveSharesTest {
    private val here = Position(52.52, 13.405)
    private val there = Position(52.53, 13.405)   // about a kilometre on

    @Test fun `a new position goes to every chat it is shared with, as long as the sharing lasts`() = runBlocking {
        var now = 1_000_000L
        val sent = mutableListOf<Pair<String, Position>>()
        val sender = LiveSender({ now }) { share, p -> sent += share.messageId to p; true }
        val shares = listOf(LiveShare("chat-a", "m1", now + 60_000), LiveShare("chat-b", "m2", now + 600_000), LiveShare("chat-c", "old", now - 1))
        sender.onFix(shares, here)
        assertEquals(listOf("m1" to here, "m2" to here), sent)
        now += 5_000; sender.onFix(shares, there)
        assertEquals(2, sent.size, "not again so soon")
        now += 10_000; sender.onFix(shares, there)
        assertEquals(listOf("m1" to there, "m2" to there), sent.drop(2))
        now += 120_000; sender.onFix(shares, there)
        assertEquals(listOf("m2" to there), sent.drop(4), "the first sharing is over")
    }

    @Test fun `a position that did not go out is tried again with the next one`() = runBlocking {
        var now = 1_000_000L
        var online = false
        val sent = mutableListOf<Position>()
        val sender = LiveSender({ now }) { _, p -> if (online) sent += p; online }
        val shares = listOf(LiveShare("chat-a", "m1", now + 600_000))
        sender.onFix(shares, here)
        online = true; now += 1_000
        sender.onFix(shares, here)
        assertEquals(listOf(here), sent)
    }

    @Test fun `the sharings are kept as text and read back, and what is over or unreadable is left out`() {
        val list = listOf(LiveShare("chat-a", "m1", 2_000), LiveShare("chat-b", "m2", 500))
        assertEquals(list, liveSharesFrom(liveSharesText(list)))
        assertEquals(listOf(list[0]), liveSharesFrom(liveSharesText(list)).activeAt(1_000))
        assertEquals(emptyList(), liveSharesFrom("not json")); assertEquals(emptyList(), liveSharesFrom(""))
        assertEquals(1_000L, list.nextEnd(600)?.minus(1_000)); assertEquals(null, list.nextEnd(5_000))
    }
}
