package app.familychat.android.ui.chat

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.container
import app.familychat.core.media.fillScale
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.util.formatBytes
import app.familychat.core.util.formatDuration
import kotlinx.coroutines.delay

/**
 * A round video note: a circle that shows the video running silently, over and over, as soon as the file is here;
 * a tap (handled by the bubble) plays it once from the start with its sound, another tap makes it silent again.
 */
@Composable
fun RoundNote(m: ChatMessage, a: MessageAttachment, modifier: Modifier = Modifier) {
    val c = container()
    val path = m.filePath()
    val state = m.fileState()
    val loud by c.soundNote.collectAsStateWithLifecycle()
    val withSound = path != null && loud == path
    val full by produceState<ImageBitmap?>(path?.let { c.cachedPicture(it, 480) }, path) { if (path != null && value == null) value = c.picture(path, true, 480) }
    val tiny = remember(a.preview) { a.preview?.let { c.preview(it) } }
    var progress by remember { mutableFloatStateOf(0f) }
    // Scrolled out of sight while playing with sound: it is over, and does not start again loudly when it comes back.
    DisposableEffect(path) { onDispose { if (path != null && c.soundNote.value == path) c.soundNote.value = null } }
    val scrim = Color.Black.copy(alpha = 0.55f)
    val label = stringResource(R.string.video_note) + (a.durationMs?.let { ", " + formatDuration(it) } ?: "")

    Box(modifier.size(232.dp).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().padding(5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            val shown = full ?: tiny
            if (shown != null) Image(shown, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = if (full == null) FilterQuality.Low else FilterQuality.Medium)
            if (path != null) NotePlayer(path, withSound, onProgress = { progress = it }, onPlayed = { if (c.soundNote.value == path) c.soundNote.value = null })
            when (state) {
                FileState.WORKING -> CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 3.dp)
                FileState.WAITING -> Row(Modifier.clip(RoundedCornerShape(20.dp)).background(scrim).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Download, stringResource(R.string.load), tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp)); Text(formatBytes(a.size), color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
                FileState.FAILED -> if (!m.outgoing || shown == null) Text(failureText(a), Modifier.padding(24.dp).clip(RoundedCornerShape(8.dp)).background(scrim).padding(8.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium)
                FileState.READY -> Unit
            }
        }
        // how far it is, while it plays with sound
        if (withSound) {
            val ring = MaterialTheme.colorScheme.secondary
            Canvas(Modifier.fillMaxSize()) {
                val w = 3.dp.toPx()
                drawArc(ring, -90f, 360f * progress.coerceIn(0f, 1f), false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).clip(RoundedCornerShape(10.dp)).background(scrim).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (path != null && !withSound) { Icon(Icons.AutoMirrored.Filled.VolumeOff, null, Modifier.size(14.dp), tint = Color.White); Spacer(Modifier.width(4.dp)) }
            a.durationMs?.let { Text(formatDuration(it), color = Color.White, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

/**
 * Plays the video file in the circle around it: silently in a loop, or — [withSound] — once from the start with
 * sound, telling [onProgress] how far it is (0 to 1) and [onPlayed] when it is through. Stops while the app is not
 * in front, and gives the phone's video decoder back when it leaves the screen.
 */
@Composable
private fun NotePlayer(path: String, withSound: Boolean, onProgress: (Float) -> Unit, onPlayed: () -> Unit) {
    val played by rememberUpdatedState(onPlayed)
    val sound by rememberUpdatedState(withSound)
    var player by remember(path) { mutableStateOf<MediaPlayer?>(null) }
    var ready by remember(path) { mutableStateOf(false) }
    var texture by remember { mutableStateOf<TextureView?>(null) }
    var front by remember { mutableStateOf(true) }

    fun release() {
        val p = player; player = null; ready = false
        try { p?.setOnCompletionListener(null); p?.release() } catch (e: RuntimeException) { }
    }
    fun fit(view: TextureView, p: MediaPlayer) {
        val (sx, sy) = try { fillScale(view.width, view.height, p.videoWidth, p.videoHeight) } catch (e: IllegalStateException) { 1f to 1f }
        view.setTransform(Matrix().apply { setScale(sx, sy, view.width / 2f, view.height / 2f) })
    }
    fun open(view: TextureView, surface: SurfaceTexture) {
        release()
        val p = MediaPlayer()
        try {
            p.setDataSource(path)
            p.setSurface(Surface(surface))
            p.setOnPreparedListener { mp ->
                if (player !== mp) return@setOnPreparedListener
                fit(view, mp); ready = true
            }
            p.setOnVideoSizeChangedListener { mp, _, _ -> if (player === mp) fit(view, mp) }
            p.setOnCompletionListener { mp -> if (player === mp && sound) played() }
            p.setOnErrorListener { mp, _, _ -> if (player === mp) release(); true }
            player = p
            p.prepareAsync()
        } catch (e: Exception) {       // a file that is no video after all, or no decoder free: the still picture stays
            player = p; release()
        }
    }

    AndroidView({ ctx ->
        TextureView(ctx).also { view ->
            view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = open(view, surface)
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { player?.let { if (ready) fit(view, it) } }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { release(); return true }
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
            }
            texture = view
        }
    }, Modifier.fillMaxSize())

    // silent and over and over, or once with sound from the start
    LaunchedEffect(ready, withSound, front, player) {
        val p = player ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        try {
            if (!front) { if (p.isPlaying) p.pause(); return@LaunchedEffect }
            if (withSound) { p.isLooping = false; p.setVolume(1f, 1f); p.seekTo(0); p.start() }
            else { p.setVolume(0f, 0f); p.isLooping = true; p.start() }
            while (withSound) {
                val total = p.duration
                onProgress(if (total > 0) p.currentPosition.toFloat() / total else 0f)
                delay(80)
            }
        } catch (e: IllegalStateException) {
            // the player was given back meanwhile
        }
    }
    LifecycleResumeEffect(path) { front = true; onPauseOrDispose { front = false } }
    DisposableEffect(path) { onDispose { release() } }
}
