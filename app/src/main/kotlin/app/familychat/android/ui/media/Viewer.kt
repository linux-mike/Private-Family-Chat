@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.media

import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.familychat.android.R
import app.familychat.android.ui.chat.filePath
import app.familychat.android.ui.chat.kindLabel
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.openFile
import app.familychat.android.ui.common.shareFile
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.AttachmentKind

/** One photo or video, full screen: pinch or double-tap to zoom a photo, play a video, save or share either. */
@Composable
fun MediaViewerScreen(peerUserId: String, outgoing: Boolean, messageId: String, onBack: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val save = rememberSaveAction()
    var loaded by remember { mutableStateOf(false) }
    val message by produceState<ChatMessage?>(null, peerUserId, outgoing, messageId) {
        value = c.messages.message(peerUserId, outgoing, messageId); loaded = true
    }
    val att = message?.attachment
    val path = message?.filePath()
    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { if (att != null) Text(att.fileName ?: kindLabel(att.kind), maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (att != null && path != null) {
                        IconButton(onClick = { save(att) }) { Icon(Icons.Filled.Download, stringResource(R.string.save)) }
                        IconButton(onClick = { shareFile(context, path, att.mime) }) { Icon(Icons.Filled.Share, stringResource(R.string.share)) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, titleContentColor = Color.White,
                    navigationIconContentColor = Color.White, actionIconContentColor = Color.White),
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).background(Color.Black), contentAlignment = Alignment.Center) {
            when {
                !loaded -> CircularProgressIndicator(color = Color.White)
                att == null || path == null -> Text(stringResource(R.string.media_missing), color = Color.White)
                att.kind == AttachmentKind.VIDEO -> VideoPlayer(path) { if (!openFile(context, path, att.mime)) Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show() }
                else -> ZoomablePhoto(path)
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(path: String) {
    val c = container()
    var failed by remember(path) { mutableStateOf(false) }
    val photo by produceState<ImageBitmap?>(null, path) { value = c.picture(path, video = false, maxPx = 2560); failed = value == null }
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var offset by remember(path) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // The picture may be dragged only as far as its zoomed edge: at 1× it stays put.
    fun clamp(o: Offset, s: Float): Offset {
        val maxX = size.width * (s - 1) / 2; val maxY = size.height * (s - 1) / 2
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }
    val p = photo
    when {
        p != null -> Image(p, stringResource(R.string.kind_photo), contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().onSizeChanged { size = it }
                .pointerInput(path) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 6f)
                        offset = clamp(offset + pan, scale)
                    }
                }
                .pointerInput(path) {
                    detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f })
                }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
        failed -> Text(stringResource(R.string.media_unreadable), color = Color.White)
        else -> CircularProgressIndicator(color = Color.White)
    }
}

@Composable
private fun VideoPlayer(path: String, onOpenElsewhere: () -> Unit) {
    var failed by remember(path) { mutableStateOf(false) }
    var view by remember { mutableStateOf<VideoView?>(null) }
    DisposableEffect(path) { onDispose { view?.stopPlayback(); view = null } }
    if (failed) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(24.dp)) {
            Text(stringResource(R.string.video_cannot_play), color = Color.White, textAlign = TextAlign.Center)
            Button(onClick = onOpenElsewhere) { Text(stringResource(R.string.open_with_app)) }
        }
    } else {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
            // The video sits centred in a frame so that the play controls attach to the whole area, not a thin strip.
            val frame = android.widget.FrameLayout(ctx)
            val video = VideoView(ctx)
            frame.addView(video, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
            video.setMediaController(MediaController(ctx).also { it.setAnchorView(frame) })
            video.setOnPreparedListener { video.start() }
            video.setOnErrorListener { _, _, _ -> failed = true; true }   // true: we show our own message, not the system's dialog
            video.setVideoPath(path)
            view = video
            frame
        })
    }
}
