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

    fun tap(m: ChatMessage) {
        val a = m.attachment ?: return
        val path = m.filePath()
        when {
            path == null -> if (m.fileState() == FileState.WAITING) c.download(peerUserId, m.id)
            a.kind == AttachmentKind.VOICE -> c.voicePlayer.toggle(path)
            a.kind == AttachmentKind.FILE -> if (!openFile(context, path, a.mime)) Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show()
            else -> onView(m)
        }
    }

    Scaffold(topBar = { BackTopBar(stringResource(R.string.media_and_files), onBack) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.media_tab_photos)) })
                Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.media_tab_files)) })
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
                        Visual(m, m.attachment!!, Modifier.fillMaxWidth().clickable { tap(m) }, square = true, maxPx = 320)
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(other, key = { it.id + it.outgoing }) { m ->
                        val a = m.attachment!!
                        Row(Modifier.fillMaxWidth().clickable { tap(m) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
