package app.familychat.android.ui.media

import androidx.camera.video.Quality
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.familychat.android.media.CameraSession
import app.familychat.android.ui.common.container
import app.familychat.core.media.MAX_NOTE_MS
import app.familychat.core.media.recordingUsable
import kotlinx.coroutines.delay
import java.io.File

/** In the middle of the window, a little above its centre: the chat's bar at the bottom stays free. */
private object MiddleOfWindow : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset((windowSize.width - popupContentSize.width) / 2, ((windowSize.height - popupContentSize.height) * 0.4f).toInt())
}

/**
 * Records round video notes. Each new number in [ask] asks for one recording, which runs for as long as [active] is
 * true: what the camera (the one facing the person, if there is one) sees is shown in a circle, with a ring that
 * fills up to the longest a note may be. Every ask is answered exactly once through [onDone] — also one that was
 * taken back before the camera was ready, or before this was even drawn — with the recording when it has ended (by
 * [active] turning false, or by itself after [MAX_NOTE_MS]), or with null if there is nothing worth keeping. The
 * file is ours; the caller sends or deletes it. Camera and microphone must have been allowed before.
 */
@Composable
fun VideoNoteRecorder(ask: Int, active: Boolean, onDone: (File?) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val session = remember { CameraSession(context) }
    var view by remember { mutableStateOf<PreviewView?>(null) }
    var answered by remember { mutableIntStateOf(ask) }   // the last ask that has had its answer
    var running by remember { mutableStateOf(false) }
    var since by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    val done by rememberUpdatedState(onDone)

    LaunchedEffect(ask, active, view) {
        if (ask == answered) return@LaunchedEffect          // nothing is waited for
        if (active) {
            val v = view ?: return@LaunchedEffect
            if (running) return@LaunchedEffect
            val ok = session.bind(owner, v, front = session.has(front = true), photos = false, quality = Quality.SD)
            val file = if (ok) c.files.newScratch(".mp4") else null
            val started = file != null && session.startVideo(file, sound = true, maxMs = MAX_NOTE_MS) { failed, durationMs ->
                running = false; answered = ask
                session.release()
                if (recordingUsable(failed, file.length(), durationMs)) done(file) else { file.delete(); done(null) }
            }
            if (started) { since = System.currentTimeMillis(); elapsed = 0; running = true }
            else { file?.delete(); session.release(); answered = ask; done(null) }
        } else if (running) {
            session.stopVideo()                 // its end is reported by the recording itself
        } else {
            answered = ask; session.release(); done(null)     // taken back before the camera was ready
        }
    }
    LaunchedEffect(running) { while (running) { elapsed = System.currentTimeMillis() - since; delay(100) } }
    DisposableEffect(Unit) { onDispose { session.release() } }
    if (active) {
        HeldRotation { session.held(it) }
        Popup(popupPositionProvider = MiddleOfWindow, properties = PopupProperties(focusable = false, clippingEnabled = false)) {
            Box(Modifier.size(292.dp).testTag("note_recorder"), contentAlignment = Alignment.Center) {
                Box(Modifier.size(272.dp).clip(CircleShape).background(Color.Black), contentAlignment = Alignment.Center) {
                    AndroidView({ ctx ->
                        PreviewView(ctx).also {
                            it.implementationMode = PreviewView.ImplementationMode.COMPATIBLE     // a view that can be cut into a circle
                            it.scaleType = PreviewView.ScaleType.FILL_CENTER
                            view = it
                        }
                    }, Modifier.fillMaxSize())
                    if (!running) CircularProgressIndicator(color = Color.White)
                }
                val ring = MaterialTheme.colorScheme.secondary
                Canvas(Modifier.fillMaxSize().padding(3.dp)) {
                    val w = 5.dp.toPx()
                    drawArc(Color.White.copy(alpha = 0.35f), -90f, 360f, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w))
                    drawArc(ring, -90f, 360f * (elapsed.toFloat() / MAX_NOTE_MS).coerceIn(0f, 1f), false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w),
                        style = Stroke(w, cap = StrokeCap.Round))
                }
            }
        }
    } else {
        // the circle is gone: the next recording gets a new one
        LaunchedEffect(Unit) { view = null }
    }
}
