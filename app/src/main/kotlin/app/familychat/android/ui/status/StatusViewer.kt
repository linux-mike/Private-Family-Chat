@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.status

import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.data.ContactEntity
import app.familychat.android.media.decodePreview
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.container
import app.familychat.core.msg.TransferFailure
import app.familychat.core.msg.TransferState
import app.familychat.core.story.Story
import app.familychat.core.story.StoryState
import app.familychat.core.story.showMs
import app.familychat.core.story.storyOverview
import app.familychat.protocol.AttachmentKind
import app.familychat.core.msg.MAX_BODY_CHARS
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File

/** How often the bar of a status moves on. */
private const val TICK_MS = 32L
/** How long after its stated length a video may still be playing before the next status comes anyway. */
private const val VIDEO_GRACE_MS = 1_500L
private val HEART = Color(0xFFFF6B6B)

/** What of a status's photo or video is on screen. */
private enum class Shown { LOADING, THERE, FAILED }

/**
 * Looking at statuses, over the whole screen: those of [start] (one's own for null), one after the other, each for
 * as long as it takes to read or watch, then those of the next person who has something new. A tap on the right
 * goes on, one on the left goes back, holding stops the clock, pulling down closes. Under someone else's status is
 * where to answer and to like it; under one's own, who has looked at it.
 */
@Composable
fun StatusViewer(start: String?, onDismiss: () -> Unit, load: ((String) -> Deferred<Boolean>)? = null) {
    val c = container()
    // Taken in on the main thread, whichever thread the database answers on: what they bring on screen here is a
    // window of its own and a video player, and those can only be made there.
    val loaded by c.stories.storiesFlow().collectAsStateWithLifecycle(initialValue = null, context = Dispatchers.Main.immediate)
    val mutedLoaded by c.stories.mutedFlow().collectAsStateWithLifecycle(initialValue = null, context = Dispatchers.Main.immediate)
    val blocked by c.blockedIds.collectAsStateWithLifecycle()
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap(), context = Dispatchers.Main.immediate)
    val self by c.selfMember.collectAsStateWithLifecycle()
    val stories = loaded ?: return
    // Not before it is known whose statuses stand apart: they are not gone through, and their writers not told.
    val muted = mutedLoaded ?: return
    // Recomputed when a status is over as well: the clock of what is on screen moves it.
    var checked by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val overview = remember(stories, muted, blocked, checked) { storyOverview(stories.filter { it.mine || it.authorId !in blocked }, muted, checked) }
    // The people to go through are settled when it opens: looking at a status must not reshuffle them.
    val queue = remember { if (start == null) listOf<String?>(null) else overview.recent.map { it.authorId }.dropWhile { it != start }.ifEmpty { listOf(start) } }
    var person by remember { mutableIntStateOf(0) }
    val author = queue[person.coerceIn(0, queue.lastIndex)]
    val list = if (author == null) overview.mine else overview.group(author)?.stories.orEmpty()
    // Each person's statuses begin at the first not looked at yet.
    var at by remember(person) { mutableIntStateOf(if (author == null) 0 else overview.group(author)?.startAt ?: 0) }
    var restarts by remember { mutableIntStateOf(0) }

    fun next() { if (at < list.lastIndex) at = at.coerceAtLeast(0) + 1 else if (person < queue.lastIndex) person++ else onDismiss() }
    fun previous() { if (at > 0) at = at.coerceAtMost(list.lastIndex) - 1 else if (person > 0) person-- else restarts++ }
    val goOn by rememberUpdatedState(::next)

    if (list.isEmpty()) {
        // Nothing (left) of this person: on to the next, or closed.
        LaunchedEffect(person) { if (person < queue.lastIndex) person++ else onDismiss() }
        return
    }
    val index = at.coerceIn(0, list.lastIndex)
    val story = list[index]
    val mine = story.mine
    val contact: ContactEntity? = people[story.authorId]
    val name = if (mine) stringResource(R.string.story_mine) else contact?.displayName ?: stringResource(R.string.unknown_name)

    var held by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    var shown by remember(story.id) { mutableStateOf(if (story.attachment == null) Shown.THERE else Shown.LOADING) }
    val stopped = held || writing || sheet || menu || deleting || !resumed
    var elapsed by remember(story.id, restarts) { mutableLongStateOf(0L) }
    val length = story.showMs()
    val file = story.attachment
    val path = file?.localPath?.takeIf { File(it).isFile }
    // Nothing will bring it: the server no longer has it, or one's own copy is not there any more.
    val gone = file != null && (file.failure == TransferFailure.EXPIRED || (mine && path == null))
    // A video says itself when it is over; the clock only goes on for it if that word never comes.
    val patience = if (file?.kind == AttachmentKind.VIDEO && path != null) length + VIDEO_GRACE_MS else length

    LaunchedEffect(story.id, restarts, stopped, shown) {
        if (stopped || shown == Shown.LOADING) return@LaunchedEffect
        while (elapsed < patience) { delay(TICK_MS); elapsed += TICK_MS }
        checked = System.currentTimeMillis()
        goOn()
    }
    // Someone else's status counts as looked at once it is really on screen — or once it is clear that it never
    // will be (it would stand among the new ones all day otherwise).
    val unshowable = shown == Shown.FAILED && (gone || path != null)
    LaunchedEffect(story.id, shown, unshowable) { if (!mine && story.seenAt == null && (shown == Shown.THERE || unshowable)) c.statusSeen(story.id) }
    // Its photo or video, if it is not on this phone (yet): fetched once by itself, after a failure only when asked.
    val fetch = load ?: c::statusLoad
    val scope = rememberCoroutineScope()
    val onScreen by rememberUpdatedState(story.id to path)
    fun ask(id: String) {
        scope.launch {
            val came = fetch(id).await()
            // only if it is still this status that is waiting for its file
            withContext(Dispatchers.Main.immediate) { if (!came && onScreen == (id to null)) shown = Shown.FAILED }
        }
    }
    var askedFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(story.id, path, file?.transfer, file?.failure) {
        if (file == null || path != null) return@LaunchedEffect
        when {
            file.transfer == TransferState.IN_PROGRESS -> shown = Shown.LOADING
            // what did not come when asked for is not asked for over and over: the person can ask
            mine || file.transfer == TransferState.FAILED || file.failure != null || askedFor == story.id -> shown = Shown.FAILED
            else -> { askedFor = story.id; shown = Shown.LOADING; ask(story.id) }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            // ---- what the status shows
            when {
                file == null -> Box(Modifier.fillMaxSize().background(statusBackground(story.background)), contentAlignment = Alignment.Center) {
                    Text(story.text, Modifier.padding(horizontal = 32.dp, vertical = 96.dp), color = Color.White, fontSize = statusTextSize(story.text.length),
                        lineHeight = statusTextSize(story.text.length) * 1.3f, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                }
                path == null -> Waiting(file.preview, loading = shown != Shown.FAILED, words = if (shown == Shown.FAILED && gone) stringResource(R.string.story_gone) else null)
                // each video its own player: one that is kept would go on showing the video before
                file.kind == AttachmentKind.VIDEO -> {
                    key(story.id) { StatusVideo(path, playing = !stopped, restarts, onShown = { shown = Shown.THERE }, onFailed = { shown = Shown.FAILED }, onEnd = { goOn() }) }
                    if (shown == Shown.FAILED) Waiting(null, loading = false, words = stringResource(R.string.story_unshowable))
                }
                else -> {
                    val picture by produceState<Pair<String, ImageBitmap?>?>(null, path) { value = path to c.picture(path, video = false, maxPx = 1600) }
                    val p = picture?.takeIf { it.first == path }
                    LaunchedEffect(p) { if (p != null) shown = if (p.second != null) Shown.THERE else Shown.FAILED }
                    if (p?.second != null) Image(p.second!!, stringResource(R.string.story_photo), Modifier.fillMaxSize().testTag("status-photo"), contentScale = ContentScale.Fit)
                    else Waiting(file.preview, loading = p == null, words = if (p != null) stringResource(R.string.story_unshowable) else null)
                }
            }

            // ---- taps, holding, pulling down
            val nextLabel = stringResource(R.string.story_next); val previousLabel = stringResource(R.string.story_previous)
            val position = stringResource(R.string.story_position, index + 1, list.size)
            var pulled by remember { mutableFloatStateOf(0f) }
            Box(Modifier.fillMaxSize().testTag("status-viewer")
                .semantics {
                    contentDescription = position
                    customActions = listOf(CustomAccessibilityAction(nextLabel) { next(); true }, CustomAccessibilityAction(previousLabel) { previous(); true })
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = { held = true; try { tryAwaitRelease() } finally { held = false } },
                        onLongPress = { },   // holding is no tap: letting go leaves the status where it is
                        onTap = { where -> if (where.x < size.width / 3f) previous() else next() },
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(onDragStart = { pulled = 0f }, onDragEnd = { if (pulled > size.height / 6f) onDismiss() }, onVerticalDrag = { _, dy -> pulled += dy })
                })

            // Above the taps, or it could not be tapped: asking again for what did not arrive.
            if (file != null && path == null && shown == Shown.FAILED && !gone) {
                TextButton(onClick = { shown = Shown.LOADING; ask(story.id) }, modifier = Modifier.align(Alignment.Center).padding(32.dp)) {
                    Text(stringResource(R.string.story_load_failed), color = Color.White, textAlign = TextAlign.Center)
                }
            }

            // Under the controls at the bottom of a photo or video, so that they can be read on a bright picture.
            if (file != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(180.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)))))

            // ---- the words under a photo or video
            if (file != null && story.text.isNotEmpty()) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                    .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 40.dp, bottom = 84.dp)) {
                    Text(story.text, Modifier.fillMaxWidth(), color = Color.White, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            }

            // ---- on top: how far, whose, when
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.75f to Color.Black.copy(alpha = 0.4f), 1f to Color.Transparent)).statusBarsPadding().padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    list.forEachIndexed { i, _ ->
                        val done = when { i < index -> 1f; i > index -> 0f; else -> (elapsed.toFloat() / length).coerceIn(0f, 1f) }
                        Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.35f))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(done).background(Color.White))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                    Avatar(story.authorId, if (mine) self?.displayName.orEmpty() else name, if (mine) self?.avatarVersion ?: 0 else contact?.avatarVersion ?: 0, 40.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(statusAge(story.postedAt, checked.coerceAtLeast(story.postedAt)), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.menu), tint = Color.White) }
                        DropdownMenu(menu, { menu = false }) {
                            if (mine) DropdownMenuItem({ Text(stringResource(R.string.story_delete)) }, { menu = false; deleting = true })
                            else {
                                val isMuted = story.authorId in muted
                                DropdownMenuItem({ Text(stringResource(if (isMuted) R.string.story_unmute else R.string.story_mute)) }, { menu = false; c.statusMute(story.authorId, !isMuted) })
                            }
                        }
                    }
                }
            }

            // ---- at the bottom: answer and like, or who has looked
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 12.dp)) {
                if (mine) OwnFooter(story, onViews = { sheet = true }, onRetry = { c.statusRetry(story.id) })
                else ReplyBar(story, onWriting = { writing = it }, onLike = { c.statusLike(story.id, !story.liked) })
            }
        }
    }

    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }) { ViewedBy(story, people, checked) }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        text = { Text(stringResource(R.string.story_delete_confirm)) },
        confirmButton = { TextButton({ deleting = false; c.statusDelete(story.id) }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.cancel)) } })
}

/** In place of a photo or video that is not here (yet) or cannot be shown: its small picture, and what is happening. */
@Composable
private fun Waiting(preview: String?, loading: Boolean, words: String?) {
    val small = remember(preview) { preview?.let { decodePreview(it) }?.asImageBitmap() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (small != null) Image(small, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, alpha = 0.5f)
        when {
            loading -> CircularProgressIndicator(color = Color.White)
            words != null -> Text(words, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
            // otherwise the way to ask again stands above the taps, where it can be reached
        }
    }
}

/** A video status: it plays by itself, without buttons, and stops while the status is held. */
@Composable
private fun StatusVideo(path: String, playing: Boolean, restarts: Int, onShown: () -> Unit, onFailed: () -> Unit, onEnd: () -> Unit) {
    var view by remember { mutableStateOf<VideoView?>(null) }
    var ready by remember(path) { mutableStateOf(false) }
    val shownNow by rememberUpdatedState(onShown); val failedNow by rememberUpdatedState(onFailed); val endNow by rememberUpdatedState(onEnd)
    DisposableEffect(path) { onDispose { view?.stopPlayback(); view = null } }
    AndroidView(modifier = Modifier.fillMaxSize().testTag("status-video"), factory = { ctx ->
        val frame = android.widget.FrameLayout(ctx)
        val video = VideoView(ctx)
        frame.addView(video, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        video.setOnPreparedListener { ready = true; shownNow() }
        video.setOnCompletionListener { endNow() }
        video.setOnErrorListener { _, _, _ -> failedNow(); true }   // true: our own words, not the system's dialog
        video.setVideoPath(path)
        view = video
        frame
    })
    LaunchedEffect(ready, playing) { val v = view ?: return@LaunchedEffect; if (ready) { if (playing) v.start() else if (v.isPlaying) v.pause() } }
    LaunchedEffect(restarts) { if (restarts > 0 && ready) view?.seekTo(0) }
}

/** Under someone else's status: where to answer it, and the heart. */
@Composable
private fun ReplyBar(story: Story, onWriting: (Boolean) -> Unit, onLike: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var words by remember(story.id) { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    // On to another status: an answer begun for the one before is put away, with the keyboard.
    LaunchedEffect(story.id) { focus.clearFocus() }
    LaunchedEffect(story.id, focused, words.isEmpty()) { onWriting(focused || words.isNotEmpty()) }
    DisposableEffect(Unit) { onDispose { onWriting(false) } }
    fun send() {
        val text = words.trim()
        if (text.isEmpty()) return
        scope.launch {
            val sent = c.statusReply(story, text)
            // back on the screen's own thread, wherever the sending ended
            if (sent) withContext(Dispatchers.Main.immediate) {
                words = ""; focus.clearFocus()
                Toast.makeText(context, R.string.story_reply_sent, Toast.LENGTH_SHORT).show()
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = words, onValueChange = { words = it.take(MAX_BODY_CHARS) },
            textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Color.White), maxLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.18f))
                .onFocusChanged { focused = it.isFocused }.testTag("status-reply-field"),
            decorationBox = { field ->
                Box(Modifier.padding(horizontal = 18.dp, vertical = 13.dp), contentAlignment = Alignment.CenterStart) {
                    if (words.isEmpty()) Text(stringResource(R.string.story_reply_hint), color = Color.White.copy(alpha = 0.75f), fontSize = 16.sp)
                    field()
                }
            },
        )
        Spacer(Modifier.width(4.dp))
        if (words.isNotBlank()) IconButton(onClick = ::send) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.story_reply_send), tint = Color.White) }
        else IconButton(onClick = onLike) {
            if (story.liked) Icon(Icons.Filled.Favorite, stringResource(R.string.story_unlike), tint = HEART)
            else Icon(Icons.Filled.FavoriteBorder, stringResource(R.string.story_like), tint = Color.White)
        }
    }
}

/** Under one's own status: how many have looked at it — or that it did not get out. */
@Composable
private fun OwnFooter(story: Story, onViews: () -> Unit, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        when (story.state) {
            StoryState.FAILED -> TextButton(onClick = onRetry) { Text(stringResource(R.string.story_failed), color = Color.White) }
            StoryState.SENDING -> Text(stringResource(R.string.story_sending), color = Color.White.copy(alpha = 0.85f), modifier = Modifier.padding(14.dp))
            StoryState.SENT -> {
                val said = pluralStringResource(R.plurals.story_views, story.views.size, story.views.size)
                TextButton(onClick = onViews, modifier = Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = said }) {
                    Icon(Icons.Filled.Visibility, null, tint = Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text(story.views.size.toString(), color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/** Who has looked at one's own status, the last one first. */
@Composable
private fun ViewedBy(story: Story, people: Map<String, ContactEntity>, now: Long) {
    val unknown = stringResource(R.string.unknown_name)
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Text(pluralStringResource(R.plurals.story_views, story.views.size, story.views.size), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
        if (story.views.isEmpty()) Text(stringResource(R.string.story_views_none), Modifier.padding(horizontal = 20.dp, vertical = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(story.views.sortedByDescending { it.at }, key = { it.userId }) { v ->
                val contact = people[v.userId]
                Row(Modifier.fillMaxWidth().testTag("status-viewed-by-${v.userId}").heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(v.userId, contact?.displayName ?: unknown, contact?.avatarVersion ?: 0, 44.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(contact?.displayName ?: unknown, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(statusAge(v.at, now.coerceAtLeast(v.at)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (v.liked) Icon(Icons.Filled.Favorite, stringResource(R.string.story_view_liked), Modifier.size(22.dp), tint = HEART)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
