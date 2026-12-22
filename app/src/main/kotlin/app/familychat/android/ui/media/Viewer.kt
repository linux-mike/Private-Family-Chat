package app.familychat.android.ui.media

import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.chat.FileState
import app.familychat.android.ui.chat.filePath
import app.familychat.android.ui.chat.fileState
import app.familychat.android.ui.chat.formatListTime
import app.familychat.android.ui.chat.pickKey
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.openFile
import app.familychat.android.ui.common.shareFile
import app.familychat.core.media.pageAfterChange
import app.familychat.core.media.pictureTakesTouch
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.shownAt
import app.familychat.protocol.AttachmentKind

/**
 * The photos and videos of a chat, full screen, opened at one of them: swipe to the one before or after; pinch or
 * double-tap to zoom a photo, play a video, save or share the one shown.
 */
@Composable
fun MediaViewerScreen(peerUserId: String, outgoing: Boolean, messageId: String, onBack: () -> Unit) {
    val c = container()
    val startKey = (if (outgoing) "o" else "i") + messageId
    val flow = remember(peerUserId) { c.messages.media(peerUserId) }
    val all by flow.collectAsStateWithLifecycle(initialValue = null)
    // oldest first, as in the chat: the one after it is to the right
    val visual = remember(all) {
        all?.filter { !it.deleted && (it.attachment?.kind == AttachmentKind.IMAGE || it.attachment?.kind == AttachmentKind.VIDEO) }?.asReversed()
    }
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val you = stringResource(R.string.you)
    val unknown = stringResource(R.string.unknown_name)
    val opened = rememberSaveable { mutableStateOf(false) }      // the picture asked for has been shown
    val items = visual
    when {
        items == null -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
        // it was deleted meanwhile, or is none of this chat's pictures
        items.isEmpty() || (!opened.value && items.none { it.pickKey() == startKey }) -> Gone(onBack)
        else -> {
            LaunchedEffect(Unit) { opened.value = true }
            MediaViewer(items, startKey, playFirst = true,
                who = { m -> if (m.outgoing) you else people[m.senderUserId ?: m.peerUserId]?.displayName ?: unknown },
                onBack = onBack, onLoad = { m -> c.download(peerUserId, m.id) })
        }
    }
}

@Composable
private fun Gone(onBack: () -> Unit) {
    Scaffold(containerColor = Color.Black, topBar = { ViewerBar(title = {}, onBack = onBack) }) { pad ->
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { Text(stringResource(R.string.media_missing), color = Color.White) }
    }
}

@Composable
private fun ViewerBar(title: @Composable () -> Unit, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = title,
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
        actions = { actions() },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, titleContentColor = Color.White,
            navigationIconContentColor = Color.White, actionIconContentColor = Color.White),
    )
}

/**
 * [items]: the pictures to leaf through, oldest first, opened at [startKey]. [playFirst]: a video that is opened
 * plays at once (one reached by leafing waits for "Play"). [who] names the sender; [onLoad] fetches a file that is
 * not on the phone yet.
 */
@Composable
fun MediaViewer(items: List<ChatMessage>, startKey: String, playFirst: Boolean, who: (ChatMessage) -> String, onBack: () -> Unit, onLoad: (ChatMessage) -> Unit) {
    val context = LocalContext.current
    val save = rememberSaveAction()
    val keys = remember(items) { items.map { it.pickKey() } }
    val latestKeys by rememberUpdatedState(keys)
    val pager = rememberPagerState(initialPage = pageAfterChange(keys, startKey, 0)) { items.size }
    var shownKey by rememberSaveable { mutableStateOf(startKey) }
    var zoomed by remember { mutableStateOf(false) }
    // Something arrived or was deleted: stay with the picture that is shown.
    LaunchedEffect(keys) {
        val page = pageAfterChange(keys, shownKey, pager.currentPage)
        if (page != pager.currentPage) pager.scrollToPage(page)
    }
    LaunchedEffect(pager.settledPage) { latestKeys.getOrNull(pager.settledPage)?.let { shownKey = it }; zoomed = false }

    val shown = items.getOrNull(pager.currentPage)
    val att = shown?.attachment
    val path = shown?.filePath()
    Scaffold(
        containerColor = Color.Black,
        topBar = {
            ViewerBar(
                title = {
                    if (shown != null) Column {
                        Text(who(shown) + " · " + formatListTime(shown.shownAt()), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        if (items.size > 1) Text(stringResource(R.string.viewer_position, pager.currentPage + 1, items.size), style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
                    }
                },
                onBack = onBack,
                actions = {
                    if (att != null && path != null) {
                        IconButton(onClick = { save(att) }) { Icon(Icons.Filled.Download, stringResource(R.string.save)) }
                        IconButton(onClick = { shareFile(context, path, att.mime) }) { Icon(Icons.Filled.Share, stringResource(R.string.share)) }
                    }
                },
            )
        },
    ) { pad ->
        HorizontalPager(pager, Modifier.fillMaxSize().padding(pad).background(Color.Black).testTag("viewer_pages"),
            userScrollEnabled = !zoomed, key = { keys.getOrElse(it) { _ -> "gone$it" } }) { page ->
            val m = items.getOrNull(page) ?: return@HorizontalPager
            val a = m.attachment ?: return@HorizontalPager
            val file = m.filePath()
            val current = pager.settledPage == page
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    file == null -> NotHere(m, onLoad)
                    a.kind == AttachmentKind.VIDEO -> VideoPage(file, current, playAtOnce = playFirst && m.pickKey() == startKey) {
                        if (!openFile(context, file, a.mime)) Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show()
                    }
                    else -> ZoomablePhoto(file) { if (current) zoomed = it }
                }
            }
        }
    }
}

/** A photo or video whose file is not on this phone (yet): its small preview, and a button to fetch it. */
@Composable
private fun NotHere(m: ChatMessage, onLoad: (ChatMessage) -> Unit) {
    val c = container()
    val tiny = remember(m.attachment?.preview) { m.attachment?.preview?.let { c.preview(it) } }
    if (tiny != null) Image(tiny, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Low, alpha = 0.5f)
    when (m.fileState()) {
        FileState.WORKING -> CircularProgressIndicator(color = Color.White)
        FileState.WAITING -> Button(onClick = { onLoad(m) }) { Text(stringResource(R.string.load)) }
        else -> Text(stringResource(R.string.media_missing), color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
    }
}

@Composable
private fun ZoomablePhoto(path: String, onZoomed: (Boolean) -> Unit) {
    val c = container()
    var failed by remember(path) { mutableStateOf(false) }
    val photo by produceState<ImageBitmap?>(null, path) { value = c.picture(path, video = false, maxPx = 2560); failed = value == null }
    var scale by remember(path) { mutableFloatStateOf(1f) }
    var offset by remember(path) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val zoomed by rememberUpdatedState(onZoomed)
    LaunchedEffect(scale > 1f) { zoomed(scale > 1f) }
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
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            // One finger on a picture at its normal size is left alone: that is leafing on to the next one.
                            if (pictureTakesTouch(scale, event.changes.count { it.pressed })) {
                                scale = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                                offset = clamp(offset + event.calculatePan(), scale)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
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

/** A video in the viewer: a still picture with "Play" until it is started; it stops when it is leafed away from. */
@Composable
private fun VideoPage(path: String, current: Boolean, playAtOnce: Boolean, onOpenElsewhere: () -> Unit) {
    val c = container()
    var playing by rememberSaveable(path) { mutableStateOf(playAtOnce) }
    LaunchedEffect(current) { if (!current) playing = false }
    if (playing && current) VideoPlayer(path, onOpenElsewhere)
    else {
        val still by produceState<ImageBitmap?>(c.cachedPicture(path, 1280), path) { if (value == null) value = c.picture(path, video = true, maxPx = 1280) }
        still?.let { Image(it, stringResource(R.string.kind_video), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        FilledIconButton(onClick = { playing = true }, modifier = Modifier.size(72.dp).clip(CircleShape),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = 0.6f), contentColor = Color.White)) {
            Icon(Icons.Filled.PlayArrow, stringResource(R.string.play), Modifier.size(44.dp))
        }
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
