package app.familychat.android.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Press and hold to record; let go to send; slide left by [cancelDistance] and let go to throw away; slide up by
 * [lockDistance] to lock the recording so it goes on without a finger on the button.
 *
 * [onPress] is told a finger went down and answers whether recording began. If it did, exactly one of these follows:
 * [onLock] when the finger slides up (the recording goes on and is ended by other buttons), or [onEnd] when the hold
 * ends, with true only if the finger was deliberately lifted without sliding to "cancel".
 * [onArmed] reports the finger crossing in or out of the cancel distance.
 */
fun Modifier.holdToRecord(
    key: Any?, cancelDistance: Dp = 96.dp, lockDistance: Dp = 72.dp,
    onPress: () -> Boolean, onArmed: (Boolean) -> Unit, onLock: () -> Unit = {}, onEnd: (send: Boolean) -> Unit,
): Modifier =
    pointerInput(key) {
        val cancelPx = cancelDistance.toPx()
        val lockPx = lockDistance.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            if (!onPress()) { waitForUpOrCancellation(); return@awaitEachGesture }
            var armed = false
            var send = false
            var locked = false
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        // When the system takes the touch away (a call comes in, the power button, a system gesture),
                        // it arrives here as a lift that is already "consumed". Only a lift nobody else claimed is
                        // the person letting go on purpose.
                        send = !change.isConsumed && !armed
                        break
                    }
                    val now = down.position.x - change.position.x > cancelPx
                    if (now != armed) { armed = now; onArmed(now) }
                    change.consume()
                    if (!armed && down.position.y - change.position.y > lockPx) { locked = true; onLock(); break }
                }
            } finally {
                if (!locked) onEnd(send)   // also when the screen goes away mid-hold: ended, not sent
            }
            if (locked) waitForUpOrCancellation()   // the rest of this touch means nothing
        }
    }
