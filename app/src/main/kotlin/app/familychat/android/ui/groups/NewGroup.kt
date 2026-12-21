@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.groups

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.BackTopBar
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.squareJpeg
import app.familychat.protocol.MAX_GROUP_MEMBERS
import app.familychat.protocol.MAX_GROUP_NAME
import app.familychat.protocol.b64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Two steps, as in WhatsApp: pick the people, then give the group a name (and a picture, if wanted). */
@Composable
fun NewGroupScreen(onBack: () -> Unit, onCreated: (chatId: String) -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val contacts by c.contacts.contacts().collectAsStateWithLifecycle(initialValue = null)
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { c.refreshMembers() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            photo = try { withContext(Dispatchers.IO) { squareJpeg(context, uri, GROUP_PHOTO_SIDE, GROUP_PHOTO_QUALITY).b64() } }
            catch (e: Exception) { Toast.makeText(context, R.string.photo_failed, Toast.LENGTH_LONG).show(); null }
        }
    }
    BackHandler(enabled = naming) { naming = false }

    if (!naming) {
        Scaffold(
            topBar = { BackTopBar(stringResource(R.string.new_group), onBack) },
            floatingActionButton = {
                if (picked.isNotEmpty()) FloatingActionButton(onClick = { naming = true }, containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary) { Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.next)) }
            },
        ) { pad ->
            val list = contacts
            if (list != null && list.isEmpty()) {
                Text(stringResource(R.string.members_empty), Modifier.fillMaxSize().padding(pad).padding(32.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else LazyColumn(Modifier.fillMaxSize().padding(pad)) {
                item {
                    Text(stringResource(R.string.new_group_pick_count, picked.size, list.orEmpty().size.coerceAtMost(MAX_GROUP_MEMBERS - 1)),
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(list.orEmpty(), key = { it.userId }) { m ->
                    PickRow(m, m.userId in picked) {
                        picked = if (m.userId in picked) picked - m.userId else if (picked.size < MAX_GROUP_MEMBERS - 1) picked + m.userId else picked
                    }
                }
            }
        }
    } else {
        val ready = name.isNotBlank() && !busy
        Scaffold(
            topBar = { BackTopBar(stringResource(R.string.new_group), onBack = { naming = false }) },
            floatingActionButton = {
                if (ready) FloatingActionButton(containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary, onClick = {
                    busy = true
                    scope.launch {
                        val group = try { c.createGroup(name.trim(), picked, photo) } catch (e: IllegalArgumentException) { null } catch (e: IllegalStateException) { null }
                        busy = false
                        if (group != null) onCreated(group.chatId) else Toast.makeText(context, R.string.group_failed, Toast.LENGTH_LONG).show()
                    }
                }) { Icon(Icons.Filled.Check, stringResource(R.string.create_group)) }
            },
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GroupAvatar("new", photo, size = 64.dp, modifier = Modifier.clickable(onClickLabel = stringResource(R.string.new_group_photo)) {
                        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    })
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(name, { name = it.take(MAX_GROUP_NAME) }, Modifier.weight(1f), singleLine = true,
                        label = { Text(stringResource(R.string.new_group_name_hint)) },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                }
                TextButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(stringResource(R.string.new_group_photo)) }
                Text(stringResource(R.string.new_group_members, picked.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val names = contacts.orEmpty().filter { it.userId in picked }.joinToString(", ") { it.displayName }
                Text(names, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
