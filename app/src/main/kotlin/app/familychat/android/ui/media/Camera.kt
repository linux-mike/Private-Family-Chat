package app.familychat.android.ui.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.video.Quality
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.familychat.android.R
import app.familychat.android.media.CameraSession
import app.familychat.android.ui.common.container
import app.familychat.core.media.CameraMode
import app.familychat.core.media.MAX_RECORDING_MS
import app.familychat.core.media.ShutterDo
import app.familychat.core.media.recordingUsable
import app.familychat.core.media.shutterHold
import app.familychat.core.media.shutterRelease
import app.familychat.core.media.shutterTap
import app.familychat.core.util.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** The way the phone is held, as the camera wants it; null while it lies flat or in between. */
internal fun rotationFor(degrees: Int): Int? = when {
    degrees == OrientationEventListener.ORIENTATION_UNKNOWN -> null
    degrees >= 315 || degrees < 45 -> Surface.ROTATION_0
    degrees in 45 until 135 -> Surface.ROTATION_270
    degrees in 135 until 225 -> Surface.ROTATION_180
    else -> Surface.ROTATION_90
}

/** Tells [onHeld] how the phone is held, for as long as it is shown. */
@Composable
internal fun HeldRotation(onHeld: (Int) -> Unit) {
    val context = LocalContext.current
    val held by rememberUpdatedState(onHeld)
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) { rotationFor(orientation)?.let { held(it) } }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
}

internal fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/**
 * The camera inside the app, over the whole screen: a tap takes a photo, holding the button records a video for as
 * long as it is held; set to "Video", a tap starts and the next one stops. [onTaken] gets the file (ours, to be
 * deleted by the caller) and whether it is a video. The camera permission must have been given before.
 */
@Composable
fun CameraDialog(onDismiss: () -> Unit, maxVideoMs: Long = MAX_RECORDING_MS, onTaken: (File, Boolean) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val session = remember { CameraSession(context) }
    var front by remember { mutableStateOf(false) }
    var both by remember { mutableStateOf(false) }          // the phone has a camera on each side
    var ready by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(CameraMode.PHOTO) }
    var recording by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }          // a photo is being taken
    var since by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var view by remember { mutableStateOf<PreviewView?>(null) }
    val taken by rememberUpdatedState(onTaken)
    val dismiss by rememberUpdatedState(onDismiss)

    fun toast(text: Int) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (!ok) toast(R.string.camera_needs_mic) }

    LaunchedEffect(view, front) {
        val v = view ?: return@LaunchedEffect
        ready = false
        both = session.has(front = true) && session.has(front = false)
        var ok = session.bind(owner, v, front, photos = true, quality = Quality.FHD)
        if (!ok && !front && session.has(front = true)) { front = true; return@LaunchedEffect }     // a phone with only a front camera
        if (!ok) { toast(R.string.camera_failed); dismiss(); return@LaunchedEffect }
        hasFlash = session.hasFlash
        ready = true
    }
    DisposableEffect(Unit) { onDispose { session.release() } }
    HeldRotation { session.held(it) }
    LaunchedEffect(recording) { while (recording) { elapsed = System.currentTimeMillis() - since; delay(250) } }
    LaunchedEffect(recording, flash, ready) { if (ready) session.light(recording && flash) }

    fun act(what: ShutterDo) {
        when (what) {
            ShutterDo.NOTHING -> Unit
            ShutterDo.TAKE_PHOTO -> if (ready && !busy) {
                val file = c.files.newScratch(".jpg")
                busy = true
                session.takePhoto(file, flash && hasFlash) { ok ->
                    busy = false
                    if (ok) taken(file, false) else { file.delete(); toast(R.string.camera_failed) }
                }
            }
            ShutterDo.START_VIDEO -> if (ready && !busy) {
                if (!granted(context, Manifest.permission.RECORD_AUDIO)) { microphone.launch(Manifest.permission.RECORD_AUDIO); return }
                val file = c.files.newScratch(".mp4")
                val started = session.startVideo(file, sound = true, maxMs = maxVideoMs) { failed, durationMs ->
                    recording = false
                    if (recordingUsable(failed, file.length(), durationMs)) taken(file, true)
                    else { file.delete(); if (failed) toast(R.string.camera_failed) }
                }
                if (started) { since = System.currentTimeMillis(); elapsed = 0; recording = true } else { file.delete(); toast(R.string.camera_failed) }
            }
            ShutterDo.STOP_VIDEO -> session.stopVideo()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView({ ctx ->
                PreviewView(ctx).also {
                    it.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    it.scaleType = PreviewView.ScaleType.FIT_CENTER
                    view = it
                }
            }, Modifier.fillMaxSize().systemBarsPadding().padding(bottom = 170.dp, top = 56.dp))
            if (!ready) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)

            val tint = IconButtonDefaults.iconButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.38f))
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().systemBarsPadding().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onDismiss, enabled = !recording, colors = tint) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                Spacer(Modifier.weight(1f))
                if (recording) {
                    Row(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFE53935)))
                        Text("  " + formatDuration(elapsed), color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("camera_time"))
                    }
                    Spacer(Modifier.weight(1f))
                    Spacer(Modifier.size(48.dp))
                } else if (hasFlash) {
                    IconButton({ flash = !flash }, colors = tint) {
                        Icon(if (flash) Icons.Filled.FlashOn else Icons.Filled.FlashOff, stringResource(if (flash) R.string.camera_flash_on else R.string.camera_flash_off))
                    }
                }
            }

            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().systemBarsPadding().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!recording) Text(stringResource(if (mode == CameraMode.PHOTO) R.string.camera_hint_photo else R.string.camera_hint_video),
                    color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                    Spacer(Modifier.size(52.dp))
                    Shutter(mode, recording, enabled = ready && !busy, onDo = ::act)
                    if (both && !recording) IconButton({ front = !front }, Modifier.size(52.dp), enabled = ready && !busy, colors = tint) {
                        Icon(Icons.Filled.Cameraswitch, stringResource(R.string.camera_switch), Modifier.size(30.dp))
                    } else Spacer(Modifier.size(52.dp))
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!recording) for ((m, label) in listOf(CameraMode.VIDEO to R.string.camera_video, CameraMode.PHOTO to R.string.camera_photo)) {
                        val on = mode == m
                        Box(Modifier.heightIn(min = 48.dp).selectable(on, role = Role.Tab) { mode = m }.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(label), Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                                .padding(horizontal = 16.dp, vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

/** The round button: see [shutterTap], [shutterHold] and [shutterRelease] for what a finger on it does. */
@Composable
private fun Shutter(mode: CameraMode, recording: Boolean, enabled: Boolean, onDo: (ShutterDo) -> Unit) {
    val nowMode by rememberUpdatedState(mode)
    val nowRecording by rememberUpdatedState(recording)
    val nowEnabled by rememberUpdatedState(enabled)
    val act by rememberUpdatedState(onDo)
    val label = stringResource(when { recording -> R.string.camera_stop; mode == CameraMode.PHOTO -> R.string.camera_take; else -> R.string.camera_record })
    Box(Modifier.size(84.dp).testTag("camera_shutter")
        .semantics(mergeDescendants = true) {
            contentDescription = label; role = Role.Button
            onClick { if (nowEnabled || nowRecording) act(shutterTap(nowMode, nowRecording)); true }
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown()
                if (!nowEnabled && !nowRecording) return@awaitEachGesture
                val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                if (up != null) act(shutterTap(nowMode, nowRecording))
                else {
                    // still down after a moment: in photo mode that starts a video which lasts as long as the finger does
                    val hold = shutterHold(nowMode, nowRecording)
                    act(hold)
                    val lifted = waitForUpOrCancellation()
                    if (hold == ShutterDo.START_VIDEO) act(shutterRelease(heldToRecord = true, recording = true))
                    else if (lifted != null) act(shutterTap(nowMode, nowRecording))
                }
            }
        }
        .border(4.dp, Color.White, CircleShape).padding(8.dp), contentAlignment = Alignment.Center) {
        val red = Color(0xFFE53935)
        if (recording) Box(Modifier.size(30.dp).clip(RoundedCornerShape(6.dp)).background(red))
        else Box(Modifier.fillMaxSize().clip(CircleShape).background(if (mode == CameraMode.VIDEO) red else Color.White.copy(alpha = if (enabled) 1f else 0.4f)))
    }
}
