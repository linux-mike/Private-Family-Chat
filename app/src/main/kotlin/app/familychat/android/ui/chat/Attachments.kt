package app.familychat.android.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.container
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.TransferFailure
import app.familychat.core.msg.TransferState
import app.familychat.core.util.formatBytes
import app.familychat.core.util.formatDuration
import app.familychat.protocol.AttachmentKind
import kotlinx.coroutines.delay

/** Where a message's file stands, as the person sees it. */
enum class FileState { READY, WORKING, WAITING, FAILED }

/** The file on this phone, if it is here to be shown: always for what we sent, after loading for what we received. */
fun ChatMessage.filePath(): String? = attachment?.let { a -> a.localPath?.takeIf { outgoing || a.transfer == TransferState.DONE } }

fun ChatMessage.fileState(): FileState {
    val a = attachment ?: return FileState.READY
    return when {
        a.transfer == TransferState.FAILED -> FileState.FAILED
        a.transfer == TransferState.IN_PROGRESS -> FileState.WORKING
        outgoing -> if (a.transfer == TransferState.DONE || a.mediaId != null) FileState.READY else FileState.WORKING
        a.transfer == TransferState.DONE && a.localPath != null -> FileState.READY
        else -> FileState.WAITING
    }
}

/**
 * How far the file transfers running right now are, 0 to 1, by [pickKey]. A transfer not listed shows a turning
 * ring without a number.
 */
val LocalTransferProgress = androidx.compose.runtime.compositionLocalOf<Map<String, Float>> { emptyMap() }

/** The ring of a running transfer: filled as far as it is, or turning if that is not known. */
@Composable
private fun TransferRing(progress: Float?, size: androidx.compose.ui.unit.Dp, color: Color, stroke: androidx.compose.ui.unit.Dp) {
    if (progress == null) CircularProgressIndicator(Modifier.size(size), color = color, strokeWidth = stroke)
    else CircularProgressIndicator({ progress }, Modifier.size(size), color = color, strokeWidth = stroke, trackColor = color.copy(alpha = 0.25f))
}

@Composable
fun failureText(a: MessageAttachment): String = stringResource(when (a.failure) {
    TransferFailure.NO_SPACE -> R.string.media_no_space
    TransferFailure.EXPIRED -> R.string.media_expired
    TransferFailure.MISSING -> R.string.media_missing
    TransferFailure.TOO_LARGE -> R.string.media_too_large
    TransferFailure.QUOTA -> R.string.upload_quota
    TransferFailure.UPLOAD -> R.string.upload_failed
    else -> R.string.media_invalid
})

@Composable
fun kindLabel(kind: AttachmentKind): String = stringResource(when (kind) {
    AttachmentKind.IMAGE -> R.string.kind_photo
    AttachmentKind.VIDEO -> R.string.kind_video
    AttachmentKind.VOICE -> R.string.kind_voice
    AttachmentKind.FILE -> R.string.kind_file
})

/** The file part of a bubble. Taps are handled by the bubble around it. [fg] is the bubble's text colour. */
@Composable
fun AttachmentBody(m: ChatMessage, fg: Color, modifier: Modifier = Modifier) {
    val a = m.attachment ?: return
    when (a.kind) {
        AttachmentKind.VIDEO -> if (a.round) RoundNote(m, a, modifier) else Visual(m, a, modifier.width(248.dp))
        AttachmentKind.IMAGE -> Visual(m, a, modifier.width(248.dp))
        AttachmentKind.VOICE -> Voice(m, a, fg, modifier.width(232.dp))
        AttachmentKind.FILE -> Document(m, a, fg, modifier.width(248.dp))
    }
}

/** A photo, or a video's first frame: the real picture once it is here, the tiny travelling preview until then. */
@Composable
fun Visual(m: ChatMessage, a: MessageAttachment, modifier: Modifier = Modifier, square: Boolean = false, maxPx: Int = 720) {
    val c = container()
    val path = m.filePath()
    val video = a.kind == AttachmentKind.VIDEO
    val state = m.fileState()
    val w = a.width ?: 0; val h = a.height ?: 0
    val ratio = if (square) 1f else if (w > 0 && h > 0) (w.toFloat() / h).coerceIn(0.6f, 1.8f) else 1.33f
    val full by produceState<ImageBitmap?>(path?.let { c.cachedPicture(it, maxPx) }, path) { if (path != null && value == null) value = c.picture(path, video, maxPx) }
    val tiny = remember(a.preview) { a.preview?.let { c.preview(it) } }
    val scrim = Color.Black.copy(alpha = 0.55f)
    val progress = LocalTransferProgress.current[m.pickKey()]
    Box(modifier.aspectRatio(ratio).clip(RoundedCornerShape(if (square) 0.dp else 12.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val shown = full ?: tiny
        if (shown != null) {
            Image(shown, contentDescription = kindLabel(a.kind), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                filterQuality = if (full == null) FilterQuality.Low else FilterQuality.Medium)
        }
        when (state) {
            FileState.WORKING -> Badge(scrim) { TransferRing(progress, 28.dp, Color.White, 3.dp) }
            FileState.WAITING -> Row(Modifier.clip(RoundedCornerShape(20.dp)).background(scrim).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Download, stringResource(R.string.load), tint = Color.White, modifier = Modifier.size(20.dp))
                if (!square) {
                    Spacer(Modifier.width(6.dp))
                    Text(if (a.failure == TransferFailure.NO_SPACE) stringResource(R.string.media_no_space) else formatBytes(a.size), color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
            }
            FileState.FAILED -> if (!m.outgoing || shown == null) Text(failureText(a), Modifier.clip(RoundedCornerShape(8.dp)).background(scrim).padding(8.dp),
                color = Color.White, style = MaterialTheme.typography.labelMedium)
            FileState.READY -> if (video) Badge(scrim) { Icon(Icons.Filled.PlayArrow, stringResource(R.string.play), tint = Color.White, modifier = Modifier.size(32.dp)) }
        }
        if (video && a.durationMs != null) {
            Text(formatDuration(a.durationMs!!), Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(scrim).padding(horizontal = 6.dp, vertical = 2.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun Badge(color: Color, content: @Composable () -> Unit) {
    Box(Modifier.size(52.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun StateIcon(state: FileState, ready: ImageVector, readyLabel: String, fg: Color, progress: Float? = null) {
    Box(Modifier.size(44.dp).clip(CircleShape).background(fg.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        when (state) {
            FileState.WORKING -> TransferRing(progress, 22.dp, fg, 2.5.dp)
            FileState.WAITING -> Icon(Icons.Filled.Download, stringResource(R.string.load), tint = fg)
            FileState.FAILED -> Icon(Icons.Filled.ErrorOutline, null, tint = fg)
            FileState.READY -> Icon(ready, readyLabel, tint = fg)
        }
    }
}

/** A voice note: play or pause, a line that fills as it plays, and its length. */
@Composable
fun Voice(m: ChatMessage, a: MessageAttachment, fg: Color, modifier: Modifier = Modifier) {
    val c = container()
    val now by c.voicePlayer.now.collectAsStateWithLifecycle()
    val path = m.filePath()
    val mine = now?.takeIf { path != null && it.path == path }
    val playing = mine?.playing == true
    LaunchedEffect(playing) { while (playing) { c.voicePlayer.tick(); delay(100) } }
    val state = m.fileState()
    val total = (mine?.durationMs?.toLong()?.takeIf { it > 0 } ?: a.durationMs ?: 0L)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        StateIcon(state, if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(if (playing) R.string.pause else R.string.play), fg)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LinearProgressIndicator(progress = { if (mine != null && total > 0) (mine.positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth(), color = fg, trackColor = fg.copy(alpha = 0.25f), drawStopIndicator = {})
            Text(when {
                state == FileState.FAILED -> failureText(a)
                mine != null -> formatDuration(mine.positionMs.toLong()) + " / " + formatDuration(total)
                else -> formatDuration(total)
            }, color = fg.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** A document: its name and size. */
@Composable
fun Document(m: ChatMessage, a: MessageAttachment, fg: Color, modifier: Modifier = Modifier) {
    val state = m.fileState()
    val progress = LocalTransferProgress.current[m.pickKey()]
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        StateIcon(state, Icons.Filled.InsertDriveFile, stringResource(R.string.open), fg, progress)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(a.fileName ?: stringResource(R.string.kind_file), color = fg, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(when (state) {
                FileState.FAILED -> failureText(a)
                FileState.WAITING -> if (a.failure == TransferFailure.NO_SPACE) failureText(a) else stringResource(R.string.tap_to_load, formatBytes(a.size))
                FileState.WORKING -> when {
                    progress == null -> stringResource(if (m.outgoing) R.string.uploading else R.string.loading_media)
                    else -> stringResource(if (m.outgoing) R.string.uploading_percent else R.string.loading_percent, (progress * 100).toInt())
                }
                FileState.READY -> formatBytes(a.size)
            }, color = fg.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
        }
    }
}
