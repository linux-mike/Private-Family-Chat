package app.familychat.android.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.protocol.MENTION_ALL

/** This phone's owner as others see them: the name that stands in a message that calls them. */
val LocalOwnName = compositionLocalOf { "" }

/** Links the app opens itself (a group's invitation of this server) instead of handing them to a browser: true if it took the link. */
val LocalOwnLinks = compositionLocalOf<(String) -> Boolean> { { false } }

/**
 * The names the people a message calls ([mentions]: user ids, or "all") were written with. The owner of this phone
 * is "You" everywhere else; in the words stands their own name ([ownName], if it is known).
 */
fun mentionNames(mentions: List<String>, selfId: String, ownName: String, everyone: String, nameOf: (String) -> String): List<String> = mentions.map {
    when {
        it == MENTION_ALL -> everyone
        it == selfId && ownName.isNotBlank() -> ownName
        else -> nameOf(it)
    }
}

/**
 * The people of the group whose name begins with what was typed after "@", above the input bar. [people]: user id
 * and name; [avatar] draws the picture for an id; [onPick] gets the name to write.
 */
@Composable
fun MentionPicker(people: List<Pair<String, String>>, avatar: @Composable (String) -> Unit, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    if (people.isEmpty()) return
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        LazyColumn(Modifier.heightIn(max = 208.dp)) {
            items(people, key = { it.first }) { (id, name) ->
                val label = stringResource(R.string.mention_pick, name)
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(name) }.semantics { contentDescription = label }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    avatar(id)
                    Spacer(Modifier.width(12.dp))
                    Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
