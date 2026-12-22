package app.familychat.core.media

/** Where one round video note is on its way from the press on the button to its file. */
enum class NotePhase {
    IDLE,
    /** The button is down, but not yet long enough to be more than a tap. */
    PRESSED,
    /** The camera is (being switched) on. */
    RECORDING,
    /** Let go or given up; the camera has not handed over the file yet. */
    CLOSING,
}

/** What becomes of a note. */
enum class NoteEnd { NONE, SEND, DROP, TOO_SHORT, FAILED }

/**
 * One video note at a time. Each recording carries its own decision ([send]) until the camera has handed over its
 * file, and nothing new starts before that: a file that comes late can never be taken for the next recording.
 */
data class NoteTake(val phase: NotePhase = NotePhase.IDLE, val send: Boolean = false) {
    val busy: Boolean get() = phase != NotePhase.IDLE
    /** The chat shows a recording in progress. */
    val showing: Boolean get() = phase == NotePhase.PRESSED || phase == NotePhase.RECORDING
    /** The camera should be on. */
    val camera: Boolean get() = phase == NotePhase.RECORDING

    fun pressed(): NoteTake = if (busy) this else NoteTake(NotePhase.PRESSED)

    /** The press has lasted long enough to be a hold. */
    fun held(): NoteTake = if (phase == NotePhase.PRESSED) NoteTake(NotePhase.RECORDING) else this

    /** The finger was lifted, or "send" / "delete" was tapped: [send] is what the person wants done with the note. */
    fun released(send: Boolean): Pair<NoteTake, NoteEnd> = when (phase) {
        NotePhase.PRESSED -> NoteTake() to if (send) NoteEnd.TOO_SHORT else NoteEnd.NONE
        NotePhase.RECORDING -> NoteTake(NotePhase.CLOSING, send) to NoteEnd.NONE
        else -> this to NoteEnd.NONE
    }

    /** The chat or the app was left: a note still being recorded is given up, one already let go keeps its decision. */
    fun left(): NoteTake = when (phase) {
        NotePhase.PRESSED -> NoteTake()
        NotePhase.RECORDING -> NoteTake(NotePhase.CLOSING, send = false)
        else -> this
    }

    /** The camera is done: with a file worth keeping ([hasFile]) or without. */
    fun ended(hasFile: Boolean): Pair<NoteTake, NoteEnd> = NoteTake() to when (phase) {
        // by itself, while still held or locked: the minute was full, or the camera did not work
        NotePhase.RECORDING -> if (hasFile) NoteEnd.SEND else NoteEnd.FAILED
        NotePhase.CLOSING -> if (!send) NoteEnd.DROP else if (hasFile) NoteEnd.SEND else NoteEnd.TOO_SHORT
        else -> NoteEnd.DROP
    }
}
