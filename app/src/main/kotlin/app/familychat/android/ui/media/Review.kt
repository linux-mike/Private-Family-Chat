package app.familychat.android.ui.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as Outline
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.familychat.android.R
import app.familychat.android.media.ImagePrep
import app.familychat.android.media.MediaUnreadableException
import app.familychat.android.media.VideoPrep
import app.familychat.android.media.drawMarks
import app.familychat.core.media.Crop
import app.familychat.core.media.Frame
import app.familychat.core.media.Label
import app.familychat.core.media.Mark
import app.familychat.core.media.PhotoEdit
import app.familychat.core.media.Pt
import app.familychat.core.media.SendQuality
import app.familychat.core.media.Stroke
import app.familychat.core.media.frameFor
import app.familychat.core.media.hdMatters
import app.familychat.core.media.qualityThatFits
import app.familychat.protocol.MAX_ATTACHMENT_BYTES
import app.familychat.core.util.formatDuration
import app.familychat.core.msg.MAX_BODY_CHARS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.min

/** A photo or video that was picked or taken and is about to be sent. [scratch]: a file of ours to delete afterwards (a camera shot). */
data class ReviewItem(val uri: Uri, val video: Boolean, val scratch: File? = null)

/** What the review shows of an item: a picture of it (a video's first frame), and how large the original is. */
class Shown(val picture: Bitmap?, val width: Int, val height: Int, val durationMs: Long? = null)

/** An item as it is to be sent: with its words and what was done to it. */
data class Reviewed(val item: ReviewItem, val caption: String, val edit: PhotoEdit)

private enum class Tool { NONE, DRAW, CROP, WRITE }

/** The colours of the pen and of words on a picture, with their names for someone who cannot see them. */
private val PEN_COLORS = listOf(
    Color.White to R.string.color_white, Color.Black to R.string.color_black, Color(0xFFE53935) to R.string.color_red,
    Color(0xFFFB8C00) to R.string.color_orange, Color(0xFFFDD835) to R.string.color_yellow, Color(0xFF43A047) to R.string.color_green,
    Color(0xFF1D4ED8) to R.string.color_blue, Color(0xFF8E24AA) to R.string.color_purple,
)
private const val PEN_WIDTH = 0.012f
private const val TEXT_SIZE = 0.09f
private const val THUMB_SIDE = 160
private const val SHOWN_SIDE = 1280

/** Over the whole screen: [MediaReview] for what was picked or taken. */
@Composable
fun MediaReviewDialog(items: List<ReviewItem>, firstCaption: String, load: suspend (ReviewItem, Int) -> Shown?,
                      onDismiss: () -> Unit, onSend: (List<Reviewed>, SendQuality) -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            MediaReview(items, firstCaption, load, onDismiss, onSend, Modifier.systemBarsPadding().imePadding())
        }
    }
}

/**
 * What is shown before photos and videos are sent: each one large, with its own words; a photo can be turned, cut,
 * drawn and written on; and what is large enough can be sent in HD. [load] reads an item with its longer side about
 * as long as asked for. Nothing is sent or changed before [onSend].
 */
@Composable
fun MediaReview(items: List<ReviewItem>, firstCaption: String, load: suspend (ReviewItem, Int) -> Shown?,
                onDismiss: () -> Unit, onSend: (List<Reviewed>, SendQuality) -> Unit, modifier: Modifier = Modifier) {
    val left = remember { mutableStateListOf<ReviewItem>().also { it.addAll(items) } }
    val captions = remember { mutableStateMapOf<ReviewItem, String>().also { m -> items.firstOrNull()?.let { m[it] = firstCaption.take(MAX_BODY_CHARS) } } }
    val edits = remember { mutableStateMapOf<ReviewItem, PhotoEdit>() }
    val small = remember { mutableStateMapOf<ReviewItem, Shown>() }
    var at by remember { mutableIntStateOf(0) }
    var hd by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(Tool.NONE) }
    var color by remember { mutableStateOf(PEN_COLORS[0].first) }
    var cutting by remember { mutableStateOf(Crop.FULL) }       // the cut while it is being changed
    var writing by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }
    val loader by rememberUpdatedState(load)

    val current = left.getOrNull(at.coerceIn(0, (left.size - 1).coerceAtLeast(0)))
    if (current == null) { LaunchedEffect(Unit) { onDismiss() }; return }
    val edit = edits[current] ?: PhotoEdit()
    fun change(e: PhotoEdit) { edits[current] = e }

    LaunchedEffect(Unit) { for (item in items) loader(item, THUMB_SIDE)?.let { small[item] = it } }
    val big by produceState<Shown?>(null, current) { value = null; value = loader(current, SHOWN_SIDE) }
    // HD is offered only where it changes something, and not for a video too long to fit into one file in HD.
    val hdOffered = left.any { item -> small[item]?.let {
        hdMatters(it.width, it.height, photo = !item.video) && (!item.video || qualityThatFits(SendQuality.HD, it.durationMs, MAX_ATTACHMENT_BYTES) == SendQuality.HD)
    } == true }

    // "Back" first puts the tool down; only then does it leave (and nothing is sent).
    BackHandler(tool != Tool.NONE) { tool = Tool.NONE }
    Column(modifier.fillMaxSize()) {
        // ---- what can be done ----
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val tint = IconButtonDefaults.iconButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.38f))
            when (tool) {
                Tool.CROP -> {
                    TextButton({ tool = Tool.NONE }) { Text(stringResource(R.string.cancel), color = Color.White) }
                    Spacer(Modifier.weight(1f))
                    TextButton({ change(edit.copy(crop = cutting.fitted())); tool = Tool.NONE }) { Text(stringResource(R.string.done), color = Color.White) }
                }
                Tool.WRITE -> {
                    Spacer(Modifier.weight(1f))
                    TextButton({
                        val words = writing.trim()
                        if (words.isNotEmpty()) change(edit.with(Label(words, Pt((edit.crop.left + edit.crop.right) / 2, (edit.crop.top + edit.crop.bottom) / 2), color.toArgb(), TEXT_SIZE)))
                        writing = ""; tool = Tool.NONE
                    }) { Text(stringResource(R.string.done), color = Color.White) }
                }
                else -> {
                    IconButton(onDismiss, colors = tint) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                    Spacer(Modifier.weight(1f))
                    if (!current.video && big?.picture != null) {
                        IconButton({ cutting = edit.crop; tool = Tool.CROP }, colors = tint) { Icon(Icons.Filled.Crop, stringResource(R.string.edit_crop)) }
                        IconButton({ change(edit.turned()) }, colors = tint) { Icon(Icons.AutoMirrored.Filled.RotateRight, stringResource(R.string.edit_rotate)) }
                        IconButton({ writing = ""; tool = Tool.WRITE }, colors = tint) { Icon(Icons.Filled.TextFields, stringResource(R.string.edit_text)) }
                        val pen = tool == Tool.DRAW
                        IconButton({ tool = if (pen) Tool.NONE else Tool.DRAW },
                            colors = IconButtonDefaults.iconButtonColors(containerColor = if (pen) Color.White else Color.Transparent, contentColor = if (pen) Color.Black else Color.White)) {
                            Icon(Icons.Filled.Edit, stringResource(R.string.edit_draw))
                        }
                        IconButton({ change(edit.undone()) }, enabled = edit.marks.isNotEmpty(), colors = tint) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.edit_undo)) }
                    }
                    if (left.size > 1) IconButton({
                        val gone = current
                        left.remove(gone); captions.remove(gone); edits.remove(gone)
                        at = at.coerceAtMost(left.size - 1).coerceAtLeast(0)
                    }, colors = tint) { Icon(Icons.Filled.Delete, stringResource(R.string.remove)) }
                    if (hdOffered) {
                        val label = stringResource(R.string.hd_quality)
                        Box(Modifier.padding(horizontal = 6.dp).heightIn(min = 48.dp).testTag("review_hd")
                            .toggleable(hd, role = Role.Switch) { hd = it }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                            Text("HD", Modifier.clip(RoundedCornerShape(6.dp)).background(if (hd) Color.White else Color.Transparent)
                                .border(1.5.dp, Color.White, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                                color = if (hd) Color.Black else Color.White, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // ---- the picture ----
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val shown = big
            val picture = shown?.picture
            if (shown == null) CircularProgressIndicator(color = Color.White)
            else if (picture == null) Text(stringResource(R.string.media_unreadable), color = Color.White, modifier = Modifier.padding(24.dp).testTag("review_picture"))
            else Picture(picture, edit, tool, cutting, color, onCut = { cutting = it }, onChange = ::change,
                // away from the screen's edges, where a finger means "back" to the phone; and its corners are grabbed there
                modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 12.dp).systemGestureExclusion().testTag("review_picture"))
            if (shown != null && current.video) {
                if (playing) VideoPreview(current.uri, Modifier.fillMaxSize()) { playing = false }
                else {
                    Box(Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).clickable(role = Role.Button) { playing = true }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.PlayArrow, stringResource(R.string.play), tint = Color.White, modifier = Modifier.size(36.dp))
                    }
                    shown.durationMs?.let {
                        Text(formatDuration(it), Modifier.align(Alignment.BottomStart).padding(20.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 8.dp, vertical = 3.dp), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (tool == Tool.WRITE) {
                val focus = remember { FocusRequester() }
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                    TextField(writing, { writing = it.take(200) }, Modifier.fillMaxWidth().padding(horizontal = 24.dp).focusRequester(focus).testTag("review_text"),
                        textStyle = MaterialTheme.typography.headlineMedium.copy(color = color, textAlign = TextAlign.Center),
                        placeholder = { Text(stringResource(R.string.edit_text_hint), Modifier.fillMaxWidth(), color = Color.White.copy(alpha = 0.6f), textAlign = TextAlign.Center) },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), maxLines = 4,
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = color))
                }
                LaunchedEffect(Unit) { try { focus.requestFocus() } catch (e: IllegalStateException) { } }
            }
        }

        // ---- the colours of pen and words ----
        if (tool == Tool.DRAW || tool == Tool.WRITE) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center) {
                for ((c, name) in PEN_COLORS) {
                    val label = stringResource(name)
                    Box(Modifier.size(44.dp).selectable(color == c, role = Role.RadioButton) { color = c }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(if (color == c) 30.dp else 22.dp).clip(CircleShape).background(c).border(2.dp, Color.White, CircleShape))
                    }
                }
            }
        }

        if (tool == Tool.NONE || tool == Tool.DRAW) {
            // ---- the others that were picked ----
            if (left.size > 1) {
                LazyRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                    itemsIndexed(left, key = { _, it -> it.uri.toString() }) { i, item ->
                        val label = stringResource(R.string.review_item, i + 1, left.size)
                        Box(Modifier.size(56.dp).testTag("review_thumb_$i").clip(RoundedCornerShape(8.dp)).background(Color.DarkGray)
                            .border(if (item == current) 2.5.dp else 0.dp, if (item == current) MaterialTheme.colorScheme.secondary else Color.Transparent, RoundedCornerShape(8.dp))
                            .selectable(item == current, role = Role.Tab) { at = i; tool = Tool.NONE; playing = false }.semantics { contentDescription = label }) {
                            small[item]?.picture?.let { Image(remember(it) { it.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            if (item.video) Icon(Icons.Filled.PlayArrow, null, Modifier.align(Alignment.Center).size(22.dp), tint = Color.White)
                        }
                    }
                }
            }
            // ---- its words, and off it goes ----
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp, top = 4.dp), verticalAlignment = Alignment.Bottom) {
                TextField(captions[current].orEmpty(), { captions[current] = it.take(MAX_BODY_CHARS) }, Modifier.weight(1f).testTag("review_caption"),
                    placeholder = { Text(stringResource(R.string.caption_hint)) }, maxLines = 4, shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                Spacer(Modifier.width(10.dp))
                FloatingActionButton({ onSend(left.map { Reviewed(it, captions[it].orEmpty().trim(), edits[it] ?: PhotoEdit()) }, if (hd && hdOffered) SendQuality.HD else SendQuality.STANDARD) },
                    containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary, shape = CircleShape) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send))
                }
            }
        }
    }
}

/** A picture with what was done to it, and the finger that draws on it, cuts it, or pushes its words around. */
@Composable
private fun Picture(picture: Bitmap, edit: PhotoEdit, tool: Tool, cutting: Crop, color: Color, onCut: (Crop) -> Unit, onChange: (PhotoEdit) -> Unit, modifier: Modifier) {
    val turns = ((edit.turns % 4) + 4) % 4
    val turned = remember(picture, turns) {
        if (turns == 0) picture else Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, Matrix().apply { postRotate(90f * turns) }, true)
    }
    var line by remember { mutableStateOf<List<Pt>>(emptyList()) }     // the stroke under the finger
    val now by rememberUpdatedState(edit)
    val cut by rememberUpdatedState(cutting)
    val pen by rememberUpdatedState(color)
    val shownPart = if (tool == Tool.CROP) Crop.FULL else edit.crop
    fun frame(size: Size): Frame = frameFor(size.width, size.height, turned.width, turned.height, shownPart)
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }

    Canvas(modifier.pointerInput(tool, turned, shownPart) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val f = frame(Size(size.width.toFloat(), size.height.toFloat()))
            val start = f.toPicture(down.position.x, down.position.y)
            when (tool) {
                Tool.DRAW -> {
                    line = listOf(start)
                    drag(down.id) { change -> change.consume(); line = line + f.toPicture(change.position.x, change.position.y) }
                    if (line.isNotEmpty()) onChange(now.with(Stroke(line, pen.toArgb(), PEN_WIDTH)))
                    line = emptyList()
                }
                Tool.CROP -> {
                    val reach = 36.dp.toPx() / min(f.width, f.height)
                    // Kept here while the finger moves: several movements can arrive before the screen is drawn again,
                    // and each must build on the one before, not on what was last drawn.
                    var moved = cut
                    val grip = moved.gripAt(start, reach) ?: return@awaitEachGesture
                    drag(down.id) { change ->
                        val d = change.position - change.previousPosition
                        change.consume()
                        moved = moved.dragged(grip, d.x / f.wholeWidth, d.y / f.wholeHeight)
                        onCut(moved)
                    }
                }
                Tool.NONE -> {
                    // words can be pushed to another place: the ones nearest to the finger, if near enough
                    val i = now.marks.indexOfLast { it is Label && abs(it.at.x - start.x) * f.wholeWidth < 48.dp.toPx() * 1.5f && abs(it.at.y - start.y) * f.wholeHeight < 48.dp.toPx() }
                    if (i < 0) return@awaitEachGesture
                    var label = now.marks[i] as Label
                    val before = now
                    drag(down.id) { change ->
                        val d = change.position - change.previousPosition
                        change.consume()
                        label = label.copy(at = Pt((label.at.x + d.x / f.wholeWidth).coerceIn(0f, 1f), (label.at.y + d.y / f.wholeHeight).coerceIn(0f, 1f)))
                        onChange(before.copy(marks = before.marks.toMutableList().also { it[i] = label }))
                    }
                }
                Tool.WRITE -> Unit
            }
        }
    }) {
        val f = frame(size)
        val marks: List<Mark> = if (line.isEmpty()) edit.marks else edit.marks + Stroke(line, color.toArgb(), PEN_WIDTH)
        drawIntoCanvas { c ->
            val native = c.nativeCanvas
            native.save()
            native.clipRect(f.left, f.top, f.left + f.width, f.top + f.height)
            native.translate(f.left - f.shown.left * f.wholeWidth, f.top - f.shown.top * f.wholeHeight)
            native.drawBitmap(turned, null, RectF(0f, 0f, f.wholeWidth, f.wholeHeight), paint)
            drawMarks(native, marks, f.wholeWidth, f.wholeHeight)
            native.restore()
        }
        if (tool == Tool.CROP) {
            val (l, t) = f.toScreen(Pt(cutting.left, cutting.top)); val (r, b) = f.toScreen(Pt(cutting.right, cutting.bottom))
            val dim = Color.Black.copy(alpha = 0.6f)
            drawRect(dim, Offset(f.left, f.top), Size(f.width, t - f.top))
            drawRect(dim, Offset(f.left, b), Size(f.width, f.top + f.height - b))
            drawRect(dim, Offset(f.left, t), Size(l - f.left, b - t))
            drawRect(dim, Offset(r, t), Size(f.left + f.width - r, b - t))
            drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Outline(2.dp.toPx()))
            for (x in listOf(l, r)) for (y in listOf(t, b)) drawCircle(Color.White, 9.dp.toPx(), Offset(x, y))
        }
    }
}

/** Plays the video once, in place. */
@Composable
private fun VideoPreview(uri: Uri, modifier: Modifier, onEnd: () -> Unit) {
    val end by rememberUpdatedState(onEnd)
    var view by remember { mutableStateOf<VideoView?>(null) }
    AndroidView({ ctx ->
        VideoView(ctx).also { v ->
            v.setOnCompletionListener { end() }
            v.setOnErrorListener { _, _, _ -> end(); true }
            v.setOnClickListener { end() }
            v.setVideoURI(uri); v.start()
            view = v
        }
    }, modifier.background(Color.Black))
    DisposableEffect(Unit) { onDispose { try { view?.stopPlayback() } catch (e: RuntimeException) { } } }
}

/** Reads [item] for the review: a picture of it with its longer side at most [side], and how large the original is. Null if it cannot be read. */
suspend fun loadShown(context: Context, item: ReviewItem, side: Int): Shown? = withContext(Dispatchers.IO) {
    try {
        if (item.video) VideoPrep.look(context, item.uri, side).let { Shown(it.frame, it.width, it.height, it.durationMs) }
        else {
            val (w, h) = ImagePrep.uprightSize(context, item.uri) ?: return@withContext null
            Shown(ImagePrep.readUpright(context, item.uri, side), w, h)
        }
    } catch (e: MediaUnreadableException) {
        null
    } catch (e: IOException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}
