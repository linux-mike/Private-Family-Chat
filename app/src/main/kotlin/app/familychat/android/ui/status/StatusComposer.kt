package app.familychat.android.ui.status

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.familychat.android.R
import app.familychat.protocol.MAX_STORY_TEXT

/**
 * Writing a status of words: over the whole screen, the words in the middle of a colour that the palette button
 * changes. [onPost] gets the words and the number of the colour; nothing is posted before the button is tapped.
 */
@Composable
fun StatusComposer(onDismiss: () -> Unit, onPost: (String, Int) -> Unit) {
    var words by rememberSaveable { mutableStateOf("") }
    var colour by rememberSaveable { mutableIntStateOf(0) }
    val background by animateColorAsState(statusBackground(colour), label = "status background")
    val focus = remember { FocusRequester() }
    val ready = words.isNotBlank()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(background)) {
            Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, stringResource(R.string.story_close), tint = Color.White) }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { colour = (colour + 1) % STATUS_BACKGROUNDS.size }) { Icon(Icons.Filled.Palette, stringResource(R.string.story_compose_color), tint = Color.White) }
                }
                BasicTextField(
                    value = words, onValueChange = { words = it.take(MAX_STORY_TEXT) },
                    textStyle = TextStyle(color = Color.White, fontSize = statusTextSize(words.length), fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                        lineHeight = statusTextSize(words.length) * 1.3f),
                    cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp).focusRequester(focus).testTag("status-compose-field"),
                    decorationBox = { field ->
                        Box(contentAlignment = Alignment.Center) {
                            if (words.isEmpty()) Text(stringResource(R.string.story_compose_hint), color = Color.White.copy(alpha = 0.7f), fontSize = statusTextSize(0), textAlign = TextAlign.Center)
                            field()
                        }
                    },
                )
                FloatingActionButton(
                    onClick = { if (ready) onPost(words.trim(), colour) },
                    containerColor = if (ready) MaterialTheme.colorScheme.secondary else Color.White.copy(alpha = 0.25f),
                    contentColor = if (ready) MaterialTheme.colorScheme.onSecondary else Color.White.copy(alpha = 0.6f),
                    // flat: a shadow under a see-through button shows as a dark square
                    elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).semantics { role = Role.Button; if (!ready) disabled() },
                ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.story_compose_send)) }
            }
        }
    }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: IllegalStateException) { /* not on screen yet: the field is still there to tap */ } }
}
