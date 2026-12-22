package app.familychat.android.ui.chat

import android.os.SystemClock
import androidx.compose.material.icons.filled.Videocam
import app.familychat.android.ui.media.VideoNoteRecorder
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import app.familychat.core.media.NoteEnd
import app.familychat.core.media.NotePhase
import app.familychat.core.media.NoteTake
import app.familychat.core.media.RecordMode
import app.familychat.core.media.TAP_MS
import app.familychat.core.media.afterPress
import app.familychat.core.media.wasTap
import app.familychat.android.ui.media.CameraDialog
import app.familychat.android.ui.media.MediaReviewDialog
import app.familychat.android.ui.media.ReviewItem
import app.familychat.android.ui.media.loadShown
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.Event
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.protocol.Quote
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.AppContainer.Pick
import app.familychat.android.R
import app.familychat.android.ui.common.container
import app.familychat.core.util.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The bar at the bottom of a chat: attach a file, write, and send — or, while nothing is written, hold the
 * microphone to record a voice message. [takeCaption] hands over what is written (and clears it) to go with a file,
 * [takeReply] the message that is being answered, if any. [above] is shown on top of the field (that message, or the
 * one that is being [editing]: then there is nothing to attach or record, only the changed words to send).
 */
@Composable
fun Composer(peerUserId: String, draft: String, onDraftChange: (String) -> Unit, onSend: () -> Unit, takeCaption: () -> String,
             takeReply: () -> Quote? = { null }, editing: Boolean = false, onLater: (() -> Unit)? = null, above: (@Composable () -> Unit)? = null,
             /** The person wants to send a contact, a poll or an event ([SHARE_CONTACT], …); null where that is not offered. */
             onShare: ((String) -> Unit)? = null) {
    val c = container()
    val colors = FamilyChatTheme.chatColors
    val reply by rememberUpdatedState(takeReply)
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val preparing by c.preparing.collectAsStateWithLifecycle()
    val caption by rememberUpdatedState(takeCaption)
    var attachMenu by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var cancelArmed by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }       // recording goes on without a finger on the button
    var paused by remember { mutableStateOf(false) }
    var heard by remember { mutableStateOf<String?>(null) } // the paused recording so far, to listen to
    val playing by c.voicePlayer.now.collectAsStateWithLifecycle()
    val ui = rememberCoroutineScope()
    var elapsed by remember { mutableLongStateOf(0L) }

    fun toast(text: Int) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    fun sendAll(uris: List<Uri>, kindOf: (Uri) -> Pick) {
        if (uris.isEmpty()) return
        val text = caption()
        val answered = reply()
        uris.forEachIndexed { i, uri -> c.sendPicked(peerUserId, uri, kindOf(uri), if (i == 0) text else "", replyTo = answered.takeIf { i == 0 }) }
    }

    // Photos and videos are looked at once more before they go: to turn, cut or draw on them, and to write something to them.
    var review by remember { mutableStateOf<List<ReviewItem>>(emptyList()) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        review = uris.map { ReviewItem(it, video = context.contentResolver.getType(it)?.startsWith("video/") == true) }
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> sendAll(uris) { Pick.DOCUMENT } }
    var cameraOpen by remember { mutableStateOf(false) }
    // The round button records a voice message or a round video note; a short tap on it switches between the two.
    var recordMode by rememberSaveable { mutableStateOf(RecordMode.VOICE) }
    // The video note being recorded or closed, and how many times the camera was asked for one.
    var note by remember { mutableStateOf(NoteTake()) }
    var noteAsk by remember { mutableIntStateOf(0) }
    var pressedAt by remember { mutableLongStateOf(0L) }
    fun openCamera() { cameraOpen = true }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else toast(R.string.call_needs_camera)
    }
    val notePermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        toast(if (granted.values.all { it }) R.string.note_hold_hint else R.string.note_needs_permissions)
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        toast(if (granted) R.string.voice_hold_hint else R.string.mic_permission_denied)
    }
    fun takePhoto() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
        else cameraPermission.launch(Manifest.permission.CAMERA)
    }
    /** Starts recording; false (with the reason shown) if it could not start. */
    fun begin(): Boolean {
        pressedAt = SystemClock.elapsedRealtime()
        c.soundNote.value = null
        if (recordMode == RecordMode.VIDEO_NOTE) {
            val missing = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                .filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) { notePermissions.launch(missing.toTypedArray()); return false }
            if (note.busy) return false     // the camera is still closing the last note
            c.voicePlayer.stop()
            note = note.pressed()
            recording = true; locked = false; paused = false; cancelArmed = false; heard = null; elapsed = 0
            // The camera comes on only once this is clearly a hold: a tap just switches back to voice.
            val mine = pressedAt
            ui.launch {
                delay(TAP_MS)
                if (pressedAt == mine && note.phase == NotePhase.PRESSED) { note = note.held(); noteAsk++; haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
            }
            return true
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphone.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        c.voicePlayer.stop()
        val started = c.voiceRecorder.start()
        if (started) { recording = true; locked = false; paused = false; cancelArmed = false; heard = null; elapsed = 0; haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
        else toast(R.string.mic_unavailable)
        return started
    }

    /** Ends the recording: sends it, or throws it away. A press too short to mean anything switches what the button records. */
    fun finish(send: Boolean) {
        if (!recording) return      // it has ended by itself meanwhile: a full minute, the camera failing, the chat being left
        c.voicePlayer.stop()
        val tapped = send && !locked && wasTap(SystemClock.elapsedRealtime() - pressedAt)
        if (tapped) {
            recordMode = afterPress(recordMode, 0)
            toast(if (recordMode == RecordMode.VIDEO_NOTE) R.string.note_hold_hint else R.string.voice_hold_hint)
        }
        val wasNote = note.showing
        recording = false; locked = false; paused = false; cancelArmed = false; heard = null
        if (wasNote) {
            // The camera is told to stop; what it recorded comes back through the recorder below and is sent or dropped there.
            val (next, end) = note.released(send && !tapped)
            note = next
            if (end == NoteEnd.TOO_SHORT) toast(R.string.voice_too_short)
            return
        }
        if (tapped) { c.scope.launch { c.voiceRecorder.cancel() }; return }
        // In the app's own scope: the note is sent even if the chat is closed the moment the finger lifts.
        val answered = if (send) reply() else null
        c.scope.launch {
            if (!send) { c.voiceRecorder.cancel(); return@launch }
            val note = withContext(Dispatchers.IO) { c.voiceRecorder.stop() }
            if (note != null) c.sendPrepared(peerUserId, note, replyTo = answered)
            else withContext(Dispatchers.Main) { toast(R.string.voice_too_short) }
        }
    }


    LaunchedEffect(recording) { while (recording) { elapsed = if (note.showing) (SystemClock.elapsedRealtime() - pressedAt) else c.voiceRecorder.elapsedMs; delay(200) } }
    VideoNoteRecorder(noteAsk, note.camera) { file ->
        // Ended by itself while still being held or locked: a minute is over (that is sent), or the camera failed.
        if (note.showing) { recording = false; locked = false; cancelArmed = false }
        val (next, end) = note.ended(hasFile = file != null)
        note = next
        when (end) {
            NoteEnd.SEND -> if (file != null) c.sendPicked(peerUserId, Uri.fromFile(file), Pick.NOTE, scratch = file, replyTo = reply())
            NoteEnd.TOO_SHORT -> toast(R.string.voice_too_short)
            NoteEnd.FAILED -> toast(R.string.camera_failed)
            NoteEnd.DROP, NoteEnd.NONE -> Unit
        }
        if (end != NoteEnd.SEND) file?.delete()
    }
    // Leaving the chat, or the app going to the background, ends a recording without sending it.
    LifecycleResumeEffect(peerUserId) { onPauseOrDispose {
        // A note still being recorded is given up; one already let go is sent all the same, like a voice message.
        if (note.showing) { recording = false; locked = false; cancelArmed = false }
        note = note.left()
        if (c.voiceRecorder.isRecording) { c.voicePlayer.stop(); c.voiceRecorder.cancel(); recording = false; locked = false; paused = false; heard = null }
    } }
    DisposableEffect(peerUserId) { onDispose { c.voiceRecorder.cancel() } }

    if (cameraOpen) {
        CameraDialog(onDismiss = { cameraOpen = false }, onTaken = { file, video ->
            cameraOpen = false
            review = listOf(ReviewItem(Uri.fromFile(file), video, scratch = file))
        })
    }
    if (review.isNotEmpty()) {
        MediaReviewDialog(review, draft, load = { item, side -> loadShown(context, item, side) },
            onDismiss = { review.forEach { it.scratch?.delete() }; review = emptyList() },
            onSend = { list, quality ->
                val going = list.map { it.item }.toSet()
                review.filter { it !in going }.forEach { it.scratch?.delete() }
                val _ = caption()   // what was written stood in the review, to be changed there: the field is emptied
                val answered = reply()
                list.forEachIndexed { i, r ->
                    c.sendPicked(peerUserId, r.item.uri, if (r.item.video) Pick.VIDEO else Pick.PHOTO, r.caption, scratch = r.item.scratch,
                        replyTo = answered.takeIf { i == 0 }, quality = quality, edit = r.edit)
                }
                review = emptyList()
            })
    }
    Column(Modifier.fillMaxWidth()) {
        val busy = preparing[peerUserId] ?: 0
        if (busy > 0) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(pluralStringResource(R.plurals.preparing_media, busy, busy), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (recording && locked) {
                IconButton(onClick = { finish(false) }, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.Delete, stringResource(R.string.recording_delete), tint = MaterialTheme.colorScheme.error)
                }
            }
            Box(Modifier.weight(1f)) {
                if (recording) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(24.dp)).background(colors.field).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(if (paused) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error))
                        Spacer(Modifier.width(8.dp))
                        Text(formatDuration(elapsed), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.width(12.dp))
                        if (!locked) {
                            Text(stringResource(if (cancelArmed) R.string.recording_release_cancel else R.string.recording_slide_cancel),
                                color = if (cancelArmed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        } else if (note.showing) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            Spacer(Modifier.weight(1f))
                            val draftFile = heard
                            if (paused && draftFile != null) {
                                val isPlaying = playing?.path == draftFile && playing?.playing == true
                                IconButton(onClick = { c.voicePlayer.toggle(draftFile) }) {
                                    Icon(if (isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow, stringResource(if (isPlaying) R.string.recording_stop_listening else R.string.recording_listen))
                                }
                            }
                            if (paused) {
                                IconButton(onClick = {
                                    c.voicePlayer.stop()
                                    if (c.voiceRecorder.resume()) { paused = false; heard = null } else toast(R.string.mic_unavailable)
                                }) { Icon(Icons.Filled.Mic, stringResource(R.string.recording_resume), tint = MaterialTheme.colorScheme.error) }
                            } else {
                                IconButton(onClick = {
                                    paused = true   // at once, so the clock stops for the eye; joining the parts takes a moment
                                    ui.launch { heard = withContext(Dispatchers.IO) { c.voiceRecorder.pause() }?.path }
                                }) { Icon(Icons.Filled.Pause, stringResource(R.string.recording_pause)) }
                            }
                        }
                    }
                } else {
                    // The field one writes in: a pill on the chat's background, with what is being answered on top of it.
                    val pill = RoundedCornerShape(26.dp)
                    // The field keeps its own cursor. Words that change from outside (emptied after sending, filled in
                    // for editing) are taken over with the cursor behind them.
                    var field by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
                    if (field.text != draft) field = TextFieldValue(draft, TextRange(draft.length))
                    val focus = remember { FocusRequester() }
                    // Answering or editing: the keyboard comes up, as it does in WhatsApp.
                    LaunchedEffect(above != null, editing) { if (above != null) focus.requestFocus() }
                    Column(Modifier.fillMaxWidth().shadow(1.dp, pill).clip(pill).background(colors.field)) {
                        if (above != null) Box(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp)) { above() }
                        Row(verticalAlignment = Alignment.Bottom) {
                            BasicTextField(field, { val changed = it.text != field.text; field = it; if (changed) onDraftChange(it.text) }, Modifier.weight(1f).focusRequester(focus).padding(start = 18.dp, end = if (editing) 18.dp else 4.dp, top = 14.dp, bottom = 14.dp),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface), maxLines = 6,
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                decorationBox = { field ->
                                    Box {
                                        if (draft.isEmpty()) Text(stringResource(R.string.message_hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        field()
                                    }
                                })
                            if (!editing) {
                                Box {
                                    IconButton(onClick = { attachMenu = true }, modifier = Modifier.size(52.dp)) {
                                        Icon(Icons.Filled.AttachFile, stringResource(R.string.attach), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    DropdownMenu(attachMenu, { attachMenu = false }) {
                                        DropdownMenuItem({ Text(stringResource(R.string.attach_gallery)) }, leadingIcon = { Icon(Icons.Filled.PhotoLibrary, null) }, onClick = {
                                            attachMenu = false
                                            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                        })
                                        DropdownMenuItem({ Text(stringResource(R.string.attach_camera)) }, leadingIcon = { Icon(Icons.Filled.PhotoCamera, null) }, onClick = {
                                            attachMenu = false
                                            takePhoto()
                                        })
                                        DropdownMenuItem({ Text(stringResource(R.string.attach_document)) }, leadingIcon = { Icon(Icons.Filled.Description, null) }, onClick = {
                                            attachMenu = false
                                            try { documents.launch(arrayOf("*/*")) } catch (e: ActivityNotFoundException) { toast(R.string.no_app_to_open) }
                                        })
                                        if (onShare != null) {
                                            DropdownMenuItem({ Text(stringResource(R.string.attach_location)) }, leadingIcon = { Icon(Icons.Filled.Place, null) }, onClick = { attachMenu = false; onShare(SHARE_LOCATION) })
                                            DropdownMenuItem({ Text(stringResource(R.string.attach_contact)) }, leadingIcon = { Icon(Icons.Filled.Person, null) }, onClick = { attachMenu = false; onShare(SHARE_CONTACT) })
                                            DropdownMenuItem({ Text(stringResource(R.string.attach_poll)) }, leadingIcon = { Icon(Icons.Filled.Poll, null) }, onClick = { attachMenu = false; onShare(SHARE_POLL) })
                                            DropdownMenuItem({ Text(stringResource(R.string.attach_event)) }, leadingIcon = { Icon(Icons.Filled.Event, null) }, onClick = { attachMenu = false; onShare(SHARE_EVENT) })
                                        }
                                    }
                                }
                                if (draft.isEmpty()) IconButton(onClick = { takePhoto() }, modifier = Modifier.padding(end = 4.dp).size(52.dp)) {
                                    Icon(Icons.Filled.PhotoCamera, stringResource(R.string.attach_camera), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (recording && locked) {
                FilledIconButton(onClick = { finish(true) }, modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary),
                ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(if (note.showing) R.string.note_send else R.string.recording_send)) }
            } else if (editing) {
                FilledIconButton(onClick = onSend, enabled = draft.isNotBlank(), modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary),
                ) { Icon(Icons.Filled.Check, stringResource(R.string.edit_done)) }
            } else if (draft.isNotBlank() && !recording) {
                SendButton(onSend, onLater)
            } else {
                val label = stringResource(if (recordMode == RecordMode.VIDEO_NOTE) R.string.record_note else R.string.record_voice)
                val switchLabel = stringResource(if (recordMode == RecordMode.VIDEO_NOTE) R.string.record_switch_voice else R.string.record_switch_note)
                Box(contentAlignment = Alignment.Center) {
                    if (recording) {
                        // The lock to slide up to. It takes no room of its own, so the bar keeps its height.
                        Column(
                            Modifier.align(Alignment.TopCenter)
                                .layout { measurable, _ ->
                                    val hint = measurable.measure(Constraints())
                                    layout(0, 0) { hint.place(-hint.width / 2, -hint.height - 12.dp.roundToPx()) }
                                }
                                .clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 10.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(Icons.Filled.Lock, stringResource(R.string.recording_lock_hint), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(Icons.Filled.KeyboardArrowUp, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Box(
                        Modifier.size(if (recording) 64.dp else 52.dp).clip(CircleShape)
                            .background(if (cancelArmed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
                            // With a screen reader, or a switch instead of a finger: one press starts a locked recording.
                            .semantics {
                                contentDescription = label; role = Role.Button
                                onClick(label) { if (begin()) { locked = true; if (note.showing) { note = note.held(); noteAsk++ } }; true }
                                // what a short tap does for a finger
                                customActions = listOf(CustomAccessibilityAction(switchLabel) { if (!recording) recordMode = afterPress(recordMode, 0); true })
                            }
                            // The button sits at the screen's edge and "slide left" starts there: keep the system's
                            // back-swipe from taking the touch.
                            .systemGestureExclusion()
                            .holdToRecord(peerUserId,
                                onPress = { begin() },
                                onArmed = { cancelArmed = it },
                                onLock = { locked = true; cancelArmed = false; haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                                onEnd = { send -> finish(send) }),
                        contentAlignment = Alignment.Center,
                    ) { Icon(if (recordMode == RecordMode.VIDEO_NOTE) Icons.Filled.Videocam else Icons.Filled.Mic, null, tint = if (cancelArmed) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSecondary) }
                }
            }
        }
    }
}

const val SHARE_LOCATION = "location"
const val SHARE_CONTACT = "contact"
const val SHARE_POLL = "poll"
const val SHARE_EVENT = "event"
