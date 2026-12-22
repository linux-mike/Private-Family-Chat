package app.familychat.core.presence

import app.familychat.protocol.ClientFrame
import app.familychat.protocol.ServerFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.ZoneId

/** What is known about a person: they have the app open, or when they last had ([lastSeen]; null: not known, not shared). */
data class Seen(val online: Boolean, val lastSeen: Long?)

/**
 * This phone's part in "online" and "last seen": it tells the server when its owner has the app open, and asks
 * about the one person whose chat is open. [send] hands a frame to the connection; false if there is none.
 * Someone who does not share their own ([setSharing]) says so, asks about nobody and is told nothing.
 */
class PresenceTracker(private val send: (ClientFrame) -> Boolean) {
    private var open = false
    private var sharing = true
    private var watched: String? = null
    private var connected = false
    private val _seen = MutableStateFlow<Map<String, Seen>>(emptyMap())
    /** By user id; only ever about the person being watched. */
    val seen: StateFlow<Map<String, Seen>> = _seen

    /** The app came to the front or left it. */
    @Synchronized fun setOpen(open: Boolean) {
        if (this.open == open) return
        this.open = open
        if (connected) send(ClientFrame.Presence(open, sharing))
    }

    @Synchronized fun setSharing(sharing: Boolean) {
        if (this.sharing == sharing) return
        this.sharing = sharing
        _seen.value = emptyMap()
        if (!connected) return
        send(ClientFrame.Presence(open, sharing))
        if (!sharing) send(ClientFrame.Watch(emptyList())) else watched?.let { send(ClientFrame.Watch(listOf(it))) }
    }

    /** The person whose chat is open; null when none is. */
    @Synchronized fun watch(userId: String?) {
        if (watched == userId) return
        watched = userId
        _seen.value = emptyMap()
        if (connected && sharing) send(ClientFrame.Watch(listOfNotNull(userId)))
    }

    /** A fresh connection knows nothing: say how things are, and ask again. */
    @Synchronized fun onConnected() {
        connected = true
        send(ClientFrame.Presence(open, sharing))
        if (sharing) watched?.let { send(ClientFrame.Watch(listOf(it))) }
    }

    /** Without a connection nothing is known about anyone. */
    @Synchronized fun onDisconnected() {
        connected = false
        _seen.value = emptyMap()
    }

    @Synchronized fun onFrame(frame: ServerFrame.Presence) {
        if (!sharing || frame.userId != watched) return
        _seen.value = mapOf(frame.userId to Seen(frame.online, frame.lastSeen))
    }
}

enum class SeenDay { TODAY, YESTERDAY, EARLIER }

/** On which day, as the person reading it counts days, [lastSeen] was. A time slightly ahead of [now] counts as today. */
fun seenDay(lastSeen: Long, now: Long, zone: ZoneId): SeenDay {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = Instant.ofEpochMilli(lastSeen).atZone(zone).toLocalDate()
    return when {
        !day.isBefore(today) -> SeenDay.TODAY
        day == today.minusDays(1) -> SeenDay.YESTERDAY
        else -> SeenDay.EARLIER
    }
}
