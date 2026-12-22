@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.media

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.familychat.android.ui.chat.pickKey
import app.familychat.android.ui.common.brandBarColors
import app.familychat.android.ui.common.canSaveToGallery
import app.familychat.android.ui.chat.Document
import app.familychat.android.ui.chat.FileState
import app.familychat.android.ui.chat.Visual
import app.familychat.android.ui.chat.Voice
import app.familychat.android.ui.chat.fileState
import app.familychat.android.ui.chat.filePath
import app.familychat.android.ui.chat.formatListTime
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.openFile
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.shownAt
import app.familychat.protocol.AttachmentKind

/** Everything shared in one chat, newest first: a grid of photos and videos, and a list of documents and voice notes. */
@Composable
fun ChatMediaScreen(peerUserId: String, onBack: () -> Unit, onView: (ChatMessage) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val flow = remember(peerUserId) { c.messages.media(peerUserId) }
    val all by flow.collectAsStateWithLifecycle(initialValue = null)
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val visual = remember(all) { all.orEmpty().filter { it.attachment?.kind == AttachmentKind.IMAGE || it.attachment?.kind == AttachmentKind.VIDEO } }
    val other = remember(all) { all.orEmpty().filter { it.attachment?.kind == AttachmentKind.FILE || it.attachment?.kind == AttachmentKind.VOICE } }

    // Picked by a long press: several can be saved in one go.
    var picked by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val saveAll = rememberSaveAllAction()
    val shownNow = if (tab == 0) visual else other
    val chosen = remember(shownNow, picked) { shownNow.filter { it.pickKey() in picked } }
    BackHandler(picked.isNotEmpty()) { picked = emptySet() }
    fun toggle(m: ChatMessage) { val k = m.pickKey(); picked = if (k in picked) picked - k else picked + k }

    fun tap(m: ChatMessage) {
        if (picked.isNotEmpty()) return toggle(m)
        val a = m.attachment ?: return
        val path = m.filePath()
        when {
            path == null -> if (m.fileState() == FileState.WAITING) c.download(peerUserId, m.id)
            a.kind == AttachmentKind.VOICE -> c.voicePlayer.toggle(path)
            a.kind == AttachmentKind.FILE -> if (!openFile(context, path, a.mime)) Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show()
            else -> onView(m)
        }
    }

    val transferProgress by container().transferProgress.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(app.familychat.android.ui.chat.LocalTransferProgress provides transferProgress) {
    Scaffold(topBar = {
        if (picked.isEmpty()) BackTopBar(stringResource(R.string.media_and_files), onBack)
        else {
            val count = stringResource(R.string.selected_count, chosen.size)
            TopAppBar(
                title = { Text(chosen.size.toString(), Modifier.semantics { contentDescription = count }) },
                navigationIcon = { IconButton(onClick = { picked = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.action_close_selection)) } },
                actions = {
                    IconButton(onClick = { picked = shownNow.map { it.pickKey() }.toSet() }) { Icon(Icons.Filled.SelectAll, stringResource(R.string.select_all)) }
                    if (canSaveToGallery && chosen.any { it.filePath() != null }) IconButton(onClick = { val list = chosen; picked = emptySet(); saveAll(list) }) {
                        Icon(Icons.Filled.Download, stringResource(R.string.save_all))
                    }
                },
                colors = brandBarColors(),
            )
        }
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0; picked = emptySet() }, text = { Text(stringResource(R.string.media_tab_photos)) })
                Tab(tab == 1, { tab = 1; picked = emptySet() }, text = { Text(stringResource(R.string.media_tab_files)) })
            }
            val shown = if (tab == 0) visual else other
            when {
                all == null -> Unit
                shown.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.media_empty), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                tab == 0 -> LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), contentPadding = PaddingValues(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(visual, key = { it.id + it.outgoing }) { m ->
                        val isPicked = m.pickKey() in picked
                        Box(Modifier.fillMaxWidth().semantics { selected = isPicked }.combinedClickable(onClick = { tap(m) }, onLongClick = { toggle(m) })) {
                            Visual(m, m.attachment!!, Modifier.fillMaxWidth(), square = true, maxPx = 320)
                            if (isPicked) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.CheckCircle, null, tint = Color.White, modifier = Modifier.size(32.dp))
                            }
                        }
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(other, key = { it.id + it.outgoing }) { m ->
                        val a = m.attachment!!
                        val isPicked = m.pickKey() in picked
                        Row(Modifier.fillMaxWidth().semantics { selected = isPicked }
                            .background(if (isPicked) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.Transparent)
                            .combinedClickable(onClick = { tap(m) }, onLongClick = { toggle(m) }).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val fg = MaterialTheme.colorScheme.onSurface
                            if (a.kind == AttachmentKind.VOICE) Voice(m, a, fg, Modifier.weight(1f)) else Document(m, a, fg, Modifier.weight(1f))
                            Text(formatListTime(m.shownAt()), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    }
}
