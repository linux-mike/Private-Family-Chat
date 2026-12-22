package app.familychat.server.ws

import app.familychat.protocol.ROOM_PRESENCE_MS
import app.familychat.protocol.RoomPresence

/**
 * Who is in the rooms of call links right now. Kept in memory and only for a short while: a phone in a room says so
 * again and again, and whoever is not heard from is no longer there. The server does not know the rooms themselves,
 * only the names the phones give them ([app.familychat.protocol.CallLink.key]).
 */
class CallRooms(private val now: () -> Long = System::currentTimeMillis, private val presenceMs: Long = ROOM_PRESENCE_MS,
                private val maxRooms: Int = 2_000, private val maxPeople: Int = 16) {
    /** [people]: who is in the room and when each was last heard from, in the order they came. */
    private class Room(val callId: String) {
        val people = LinkedHashMap<String, Long>()
        /** What each one showed for having the link. The server cannot check it; the other phones do. */
        val proofs = HashMap<String, String>()
        fun presence() = RoomPresence(callId, people.keys.toList(), people.keys.mapNotNull { p -> proofs[p]?.let { p to it } }.toMap())
    }
    private val rooms = HashMap<String, Room>()

    /** The room as it is now: nobody in it who has gone quiet, and no room that is empty. */
    private fun live(key: String): Room? {
        val room = rooms[key] ?: return null
        val t = now()
        room.people.values.removeIf { t - it > presenceMs }
        room.proofs.keys.retainAll(room.people.keys)
        if (room.people.isEmpty()) { rooms.remove(key); return null }
        return room
    }

    /** Says that [userId] is in the room, in the call [callId]. Null: the room is full, or there are too many rooms. */
    @Synchronized fun enter(key: String, userId: String, callId: String, proof: String = ""): RoomPresence? {
        var room = live(key)
        if (room == null) {
            if (rooms.size >= maxRooms) { rooms.keys.toList().forEach { live(it) }; if (rooms.size >= maxRooms) return null }
            room = Room(callId).also { rooms[key] = it }
        }
        if (userId !in room.people && room.people.size >= maxPeople) return null
        room.people[userId] = now()
        if (proof.isNotEmpty()) room.proofs[userId] = proof
        return room.presence()
    }

    @Synchronized fun leave(key: String, userId: String) {
        val room = rooms[key] ?: return
        room.people.remove(userId); room.proofs.remove(userId)
        if (room.people.isEmpty()) rooms.remove(key)
    }

    /** Who is in the room, without going in. */
    @Synchronized fun peek(key: String): RoomPresence = live(key)?.presence() ?: RoomPresence("", emptyList())
}
