package app.familychat.android.ui.status

import android.Manifest
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.container
import app.familychat.android.ui.media.CameraDialog
import app.familychat.android.ui.media.MediaReviewDialog
import app.familychat.android.ui.media.ReviewItem
import app.familychat.android.ui.media.granted
import app.familychat.android.ui.media.loadShown
import app.familychat.core.story.Story
import app.familychat.core.story.StoryGroup
import app.familychat.core.story.StoryState
import app.familychat.core.story.storyOverview
import app.familychat.protocol.MAX_STORY_VIDEO_MS
import kotlinx.coroutines.delay

/** What the round buttons of the Updates tab start, and what a row of it opens ([view]: a person's statuses, or one's own for null). */
class StatusHost internal constructor(val writeText: () -> Unit, val openCamera: () -> Unit, val openGallery: () -> Unit, val view: (String?) -> Unit)

private data class Viewing(val authorId: String?)

/**
 * Everything about statuses that lies over the page: writing one, the camera and the look at a photo or video before
 * it is posted, and looking at statuses. It is shown from here; the result says how to open each.
 */
@Composable
fun statusHost(): StatusHost {
    val c = container()
    val context = LocalContext.current
    var composing by rememberSaveable { mutableStateOf(false) }
    var cameraOpen by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<List<ReviewItem>>(emptyList()) }
    var viewing by remember { mutableStateOf<Viewing?>(null) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) cameraOpen = true else Toast.makeText(context, R.string.call_needs_camera, Toast.LENGTH_LONG).show()
    }
    // Each photo or video picked becomes a status of its own.
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        review = uris.map { ReviewItem(it, video = context.contentResolver.getType(it)?.startsWith("video/") == true) }
    }

    if (composing) StatusComposer(onDismiss = { composing = false }, onPost = { words, colour -> composing = false; c.postStatus(words, colour) })
    // A status video is a minute at most: the camera stops there, instead of recording what cannot be posted.
    if (cameraOpen) CameraDialog(onDismiss = { cameraOpen = false }, maxVideoMs = MAX_STORY_VIDEO_MS, onTaken = { file, video ->
        cameraOpen = false
        review = listOf(ReviewItem(Uri.fromFile(file), video, scratch = file))
    })
    if (review.isNotEmpty()) MediaReviewDialog(review, "", load = { item, side -> loadShown(context, item, side) },
        onDismiss = { review.forEach { it.scratch?.delete() }; review = emptyList() },
        onSend = { list, quality ->
            val going = list.map { it.item }.toSet()
            review.filter { it !in going }.forEach { it.scratch?.delete() }
            list.forEach { r -> c.postStatusMedia(r.item.uri, r.item.video, r.caption, r.item.scratch, quality, r.edit) }
            review = emptyList()
        })
    viewing?.let { v -> StatusViewer(v.authorId, onDismiss = { viewing = null }) }

    return remember {
        StatusHost(
            writeText = { composing = true },
            openCamera = { if (granted(context, Manifest.permission.CAMERA)) cameraOpen = true else cameraPermission.launch(Manifest.permission.CAMERA) },
            openGallery = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            view = { viewing = Viewing(it) },
        )
    }
}

/**
 * The Updates tab: one's own status first, then the people who have something new, then those already looked at,
 * and — folded away — those whose statuses are not wanted among the others. Holding a person offers that.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StatusTab(host: StatusHost, modifier: Modifier = Modifier) {
    val c = container()
    val stories by c.stories.storiesFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val muted by c.stories.mutedFlow().collectAsStateWithLifecycle(initialValue = emptySet())
    val blocked by c.blockedIds.collectAsStateWithLifecycle()
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val self by c.selfMember.collectAsStateWithLifecycle()
    val preparing by c.statusPreparing.collectAsStateWithLifecycle()
    // A status is over after a day, and "5 minutes ago" grows: looked at again every half minute.
    val tick by produceState(0) { while (true) { delay(30_000); value++ } }
    val now = remember(stories, tick) { System.currentTimeMillis() }
    val overview = remember(stories, muted, blocked, now) { storyOverview(stories.filter { it.mine || it.authorId !in blocked }, muted, now) }
    val unknown = stringResource(R.string.unknown_name)
    var mutedOpen by rememberSaveable { mutableStateOf(false) }
    var asking by remember { mutableStateOf<String?>(null) }

    @Composable
    fun person(group: StoryGroup) {
        val contact = people[group.authorId]
        val name = contact?.displayName ?: unknown
        val age = statusAge(group.latestAt, now)
        Row(Modifier.fillMaxWidth().testTag("status-row-${group.authorId}")
            .combinedClickable(role = Role.Button, onLongClickLabel = stringResource(if (group.authorId in muted) R.string.story_unmute else R.string.story_mute),
                onLongClick = { asking = group.authorId }, onClick = { host.view(group.authorId) })
            .heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RingedAvatar(group.authorId, name, contact?.avatarVersion ?: 0, group.stories.size, group.unseen)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = if (group.unseen > 0) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (group.unseen > 0) pluralStringResource(R.plurals.story_count_new, group.unseen, group.unseen) + " · " + age else age,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 168.dp)) {   // room for the two round buttons
        item(key = "mine") { MyStatusRow(overview.mine, self?.displayName.orEmpty(), c.selfId.orEmpty(), self?.avatarVersion ?: 0, preparing, now,
            // One's own statuses always open, also when one of them did not go out: trying again and deleting are in there.
            onClick = { if (overview.mine.isNotEmpty()) host.view(null) else if (preparing == 0) host.openCamera() }) }
        if (overview.recent.isNotEmpty()) {
            item(key = "recent") { Section(stringResource(R.string.story_recent)) }
            items(overview.recent, key = { it.authorId }) { person(it) }
        }
        if (overview.viewed.isNotEmpty()) {
            item(key = "viewed") { Section(stringResource(R.string.story_viewed)) }
            items(overview.viewed, key = { it.authorId }) { person(it) }
        }
        if (overview.muted.isNotEmpty()) {
            item(key = "muted") {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(if (mutedOpen) R.string.story_muted_hide else R.string.story_muted_show)) { mutedOpen = !mutedOpen }
                    .heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.story_muted), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(if (mutedOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (mutedOpen) items(overview.muted, key = { it.authorId }) { person(it) }
        }
        if (overview.recent.isEmpty() && overview.viewed.isEmpty() && overview.muted.isEmpty()) item(key = "none") {
            Text(stringResource(R.string.story_none), Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item(key = "encrypted") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                Icon(Icons.Filled.Lock, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.story_encrypted), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    asking?.let { id ->
        val name = people[id]?.displayName ?: unknown
        val isMuted = id in muted
        AlertDialog(onDismissRequest = { asking = null },
            text = { Text(stringResource(if (isMuted) R.string.story_unmute_confirm else R.string.story_mute_confirm, name)) },
            confirmButton = { TextButton({ asking = null; c.statusMute(id, !isMuted) }) { Text(stringResource(if (isMuted) R.string.story_unmute else R.string.story_mute)) } },
            dismissButton = { TextButton({ asking = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
private fun Section(title: String) {
    Text(title, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One's own status: what there is of it, or the invitation to add one. */
@Composable
private fun MyStatusRow(mine: List<Story>, name: String, selfId: String, avatarVersion: Int, preparing: Int, now: Long, onClick: () -> Unit) {
    val failed = mine.any { it.state == StoryState.FAILED }
    val line = when {
        preparing > 0 -> stringResource(R.string.story_preparing)
        failed -> stringResource(R.string.story_failed_open)
        mine.any { it.state == StoryState.SENDING } -> stringResource(R.string.story_sending)
        mine.isEmpty() -> stringResource(R.string.story_add_hint)
        else -> statusAge(mine.maxOf { it.postedAt }, now)
    }
    Row(Modifier.fillMaxWidth().testTag("status-mine").clickable(role = Role.Button, onClick = onClick).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box {
            RingedAvatar(selfId, name, avatarVersion, mine.size, 0)
            if (mine.isEmpty()) Box(Modifier.align(Alignment.BottomEnd).size(22.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondary), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondary)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.story_mine), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(line, style = MaterialTheme.typography.bodyMedium, color = if (failed && preparing == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
