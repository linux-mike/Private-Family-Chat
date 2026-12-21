package app.familychat.android.call

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** How far a button of a ringing call has to be pushed up before it acts … */
private val FIRE_AFTER = 72.dp
/** … or how fast it has to be flicked upwards (per second), after at least [FLICK_FROM] of the way. */
private val FLICK = 600.dp
private val FLICK_FROM = 24.dp

/**
 * A round button that acts only when it is swiped upwards and let go — never on a touch. A ringing phone gets picked
 * up, pulled out of pockets and handed around; nothing of that may answer or decline.
 * A tap makes it hop ([onTap] is for saying "swipe up"). Screen readers and switches, which cannot swipe a single
 * control, get the action as an ordinary click.
 * [beckon]: it hops a little by itself now and then, to show which way it wants to go.
 */
@Composable
fun SwipeUpButton(icon: ImageVector, label: String, fill: Color, modifier: Modifier = Modifier, size: Dp = 72.dp, tint: Color = Color.White,
                  beckon: Boolean = false, onTap: () -> Unit = {}, onFire: () -> Unit) {
    val density = LocalDensity.current
    val fireAfter = with(density) { FIRE_AFTER.toPx() }
    val flick = with(density) { FLICK.toPx() }
    val flickFrom = with(density) { FLICK_FROM.toPx() }
    val hop = with(density) { 18.dp.toPx() }
    // Where the finger has pushed it (0 or less, pixels). Kept at once, so that letting go reads the whole way.
    var pushed by remember { mutableFloatStateOf(0f) }
    // The hop, and the way back after letting go.
    val spring = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var held by remember { mutableStateOf(false) }
    var fired by remember { mutableStateOf(false) }
    val fire by rememberUpdatedState(onFire)
    val tap by rememberUpdatedState(onTap)

    suspend fun hopOnce() {
        spring.animateTo(-hop, tween(160))
        spring.animateTo(0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow))
    }
    // If acting came to nothing (the microphone was refused, say) the button is there to be swiped again.
    LaunchedEffect(fired) { if (fired) { delay(1500); fired = false; pushed = 0f; spring.snapTo(0f) } }
    if (beckon) LaunchedEffect(Unit) {
        while (true) {
            delay(1400)
            // A touch takes the hop over; that must not end the beckoning for good.
            if (!held && !fired) try { hopOnce() } catch (e: CancellationException) { ensureActive() }
        }
    }

    Box(
        modifier.offset { IntOffset(0, (pushed + spring.value).roundToInt()) }.size(size).clip(CircleShape).background(fill)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Button
                onClick(label) { if (!fired) { fired = true; fire() }; true }
            }
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { dy -> pushed = (pushed + dy).coerceIn(-fireAfter * 1.6f, 0f) },
                onDragStarted = { held = true; spring.snapTo(0f) },
                onDragStopped = { velocity ->
                    held = false
                    // Far enough up — or a quick flick upwards, the way a call is answered in a hurry.
                    val far = pushed <= -fireAfter
                    val flicked = velocity <= -flick && pushed <= -flickFrom
                    if (!fired && (far || flicked)) { fired = true; fire() }
                    else { val from = pushed; pushed = 0f; spring.snapTo(from); spring.animateTo(0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy)) }
                },
            )
            .pointerInput(Unit) { detectTapGestures(onTap = { tap(); scope.launch { hopOnce() } }) },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.46f)) }
}
