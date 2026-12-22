package app.familychat.android.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.core.util.formatDuration
import kotlinx.coroutines.delay

/** "1×", "1.5×", "2×". */
fun speedLabel(speed: Float): String = (if (speed == speed.toInt().toFloat()) speed.toInt().toString() else speed.toString()) + "×"

/**
 * A voice message goes on playing when its chat is left; this bar is then where it can be paused, sped up or
 * stopped. A tap on it leads back to the chat. Shows nothing while nothing of another chat is loaded.
 * [hideFor]: the chat that is open, whose own messages show all this themselves.
 */
@Composable
fun NowPlayingBar(hideFor: String? = null, onOpen: (String) -> Unit = {}) {
    val c = container()
    val now by c.voicePlayer.now.collectAsStateWithLifecycle()
    val n = now ?: return
    val track = n.track ?: return
    if (track.chatId == hideFor) return
    LaunchedEffect(n.playing) { while (n.playing) { c.voicePlayer.tick(); delay(200) } }
    NowPlayingRow(track.title, n.playing, n.positionMs, n.durationMs, n.speed,
        onToggle = { c.voicePlayer.toggle(n.path, track) }, onSpeed = { c.voicePlayer.nextSpeed() }, onClose = { c.voicePlayer.stop() }, onOpen = { onOpen(track.chatId) })
}

@Composable
fun NowPlayingRow(title: String, playing: Boolean, positionMs: Int, durationMs: Int, speed: Float,
                  onToggle: () -> Unit, onSpeed: () -> Unit, onClose: () -> Unit, onOpen: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.voice_open_chat), onClick = onOpen).heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Mic, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatDuration(positionMs.toLong()) + " / " + formatDuration(durationMs.toLong()),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val speedHint = stringResource(R.string.voice_speed)
                TextButton(onSpeed, Modifier.semantics { contentDescription = speedHint }) { Text(speedLabel(speed)) }
                IconButton(onToggle) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(if (playing) R.string.pause else R.string.play)) }
                IconButton(onClose) { Icon(Icons.Filled.Close, stringResource(R.string.voice_stop)) }
            }
            LinearProgressIndicator(progress = { if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(2.dp), drawStopIndicator = {})
        }
    }
}
