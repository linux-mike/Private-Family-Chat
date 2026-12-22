@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.home

import app.familychat.android.data.ChatSummary
import app.familychat.core.chats.stillPicked
import app.familychat.core.chats.ListedChat
import android.widget.Toast
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import app.familychat.android.ui.chats.ListDraft
import app.familychat.android.ui.chats.ListEditorDialog
import app.familychat.android.ui.chats.ListPickerDialog
import app.familychat.android.ui.chats.MuteDialog
import app.familychat.android.ui.chats.SelectionActions
import app.familychat.android.ui.chats.SelectionButtons
import app.familychat.android.ui.chats.listedChats
import app.familychat.android.ui.chats.selectionState
import app.familychat.core.chats.FAVOURITES
import app.familychat.core.chats.muteUntil
import app.familychat.core.chats.unreadChats
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AddIcCall
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.calls.CallsList
import app.familychat.android.ui.calls.missedSince
import app.familychat.android.ui.chats.ChatList
import app.familychat.android.ui.common.brandBarColors
import app.familychat.android.ui.common.container
import app.familychat.android.ui.update.UpdateBanner
import app.familychat.core.net.ConnState
import kotlinx.coroutines.launch

private const val CHATS = 0
private const val CALLS = 1

/**
 * Where the app opens: the chats and the calls, as two tabs at the bottom that can also be swiped between.
 * Each tab says how much is new in it; the round button starts what the tab is about.
 */
@Composable
fun HomeScreen(isAdmin: Boolean, onOpenChat: (String) -> Unit, onNewChat: () -> Unit, onNewGroup: () -> Unit, onProfile: () -> Unit,
               onInvite: () -> Unit, onSettings: () -> Unit, onNewCall: () -> Unit, onStarred: () -> Unit = {}, onSearch: () -> Unit = {},
               onNewCallLink: () -> Unit = {}) {
    val c = container()
    val conn by c.connState.collectAsStateWithLifecycle()
    val all = listedChats()
    val calls by c.messages.calls().collectAsStateWithLifecycle(initialValue = null)
    val seenAt by c.calls.callsSeenAt.collectAsStateWithLifecycle()
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }

    val unread = unreadChats(all.orEmpty())
    val context = LocalContext.current

    // ---- chats picked by holding one, and the archive
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var archivedView by rememberSaveable { mutableStateOf(false) }
    var muting by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf(false) }
    var newList by remember { mutableStateOf(false) }
    val lists by c.chatPrefs.lists().collectAsStateWithLifecycle(initialValue = emptyList())
    val picked = remember(all, selected) { all.orEmpty().filter { it.id in selected } }
    // The chats on screen (the filter is the list's own business). What is not on screen is not picked, and
    // "select all" means all of these.
    var shown by remember { mutableStateOf(emptyList<ListedChat<ChatSummary>>()) }
    LaunchedEffect(shown) { val still = stillPicked(selected, shown); if (still.size != selected.size) selected = still }
    LaunchedEffect(all) {
        val known = all ?: return@LaunchedEffect
        if (picked.size != selected.size) selected = picked.map { it.id }.toSet()          // a chat that is gone is no longer picked
        if (archivedView && known.none { it.prefs.archived }) archivedView = false           // the last one left the archive
    }
    fun done() { selected = emptySet(); muting = false; deleting = false; listing = false; newList = false }
    val actions = SelectionActions(
        pin = { on -> val ids = selected; done(); scope.launch { if (!on) c.chatPrefs.unpin(ids) else if (!c.chatPrefs.pin(ids)) Toast.makeText(context, R.string.pin_limit, Toast.LENGTH_LONG).show() } },
        delete = { scope.launch { if (selected.all { c.mayDeleteChat(it) }) deleting = true else Toast.makeText(context, R.string.group_leave_first, Toast.LENGTH_LONG).show() } },
        mute = { on -> if (on) muting = true else { val ids = selected; done(); scope.launch { c.chatPrefs.mute(ids, null) } } },
        archive = { on -> val ids = selected; done(); scope.launch { c.chatPrefs.archive(ids, on) } },
        markUnread = { on -> val ids = selected; done(); scope.launch { if (on) c.chatPrefs.markUnread(ids, true) else ids.forEach { c.markRead(it) } } },
        favourite = { on -> val ids = selected; done(); scope.launch { if (on) c.chatPrefs.addToList(FAVOURITES, ids) else c.chatPrefs.removeFromList(FAVOURITES, ids) } },
        addToList = { listing = true },
        selectAll = { selected = shown.map { it.id }.toSet() },
    )
    val missed = missedSince(calls.orEmpty(), seenAt)
    // Looking at the calls is what clears their count — also for a call missed while the list is on screen.
    val newest = calls.orEmpty().maxOfOrNull { it.sentAt }
    LaunchedEffect(pager.settledPage, newest) { if (pager.settledPage == CALLS && newest != null) c.calls.callsSeen(newest) }

    // Back leads to the chats first, and only from there out of the app.
    BackHandler(enabled = pager.currentPage != CHATS) { scope.launch { pager.animateScrollToPage(CHATS) } }
    BackHandler(enabled = archivedView) { archivedView = false }
    BackHandler(enabled = selected.isNotEmpty()) { done() }

    Scaffold(
        topBar = {
            if (selected.isNotEmpty()) TopAppBar(
                navigationIcon = { IconButton({ done() }) { Icon(Icons.Filled.Close, stringResource(R.string.clear_selection)) } },
                title = { Text(stringResource(R.string.selected_count, selected.size)) },
                actions = { SelectionButtons(selectionState(picked, System.currentTimeMillis()), actions) },
                colors = brandBarColors(),
            ) else if (archivedView) TopAppBar(
                navigationIcon = { IconButton({ archivedView = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                title = { Text(stringResource(R.string.archived)) },
                colors = brandBarColors(),
            ) else TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.app_name))
                        if (conn != ConnState.CONNECTED) Text(stringResource(R.string.state_connecting), style = MaterialTheme.typography.labelMedium)
                    }
                },
                actions = {
                    IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, stringResource(R.string.action_search)) }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.menu)) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.new_group)) }, { menu = false; onNewGroup() })
                        DropdownMenuItem({ Text(stringResource(R.string.menu_starred)) }, { menu = false; onStarred() })
                        DropdownMenuItem({ Text(stringResource(R.string.menu_profile)) }, { menu = false; onProfile() })
                        if (isAdmin) DropdownMenuItem({ Text(stringResource(R.string.menu_invite)) }, { menu = false; onInvite() })
                        DropdownMenuItem({ Text(stringResource(R.string.menu_settings)) }, { menu = false; onSettings() })
                    }
                },
                colors = brandBarColors(),
            )
        },
        bottomBar = {
            if (!archivedView) NavigationBar {
                Tab(Icons.AutoMirrored.Filled.Chat, stringResource(R.string.tab_chats), unread, stringResource(R.string.tab_unread, unread), pager.currentPage == CHATS) {
                    scope.launch { pager.animateScrollToPage(CHATS) }
                }
                Tab(Icons.Filled.Call, stringResource(R.string.tab_calls), missed, stringResource(R.string.tab_missed, missed), pager.currentPage == CALLS) {
                    scope.launch { pager.animateScrollToPage(CALLS) }
                }
            }
        },
        floatingActionButton = {
            val onCalls = pager.currentPage == CALLS
            if (!archivedView && selected.isEmpty()) FloatingActionButton(onClick = if (onCalls) onNewCall else onNewChat, containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary) {
                if (onCalls) Icon(Icons.Filled.AddIcCall, stringResource(R.string.new_call)) else Icon(Icons.AutoMirrored.Filled.Chat, stringResource(R.string.new_chat))
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            UpdateBanner()
            app.familychat.android.ui.common.NowPlayingBar(onOpen = onOpenChat)
            val pick: (String) -> Unit = { id -> selected = if (id in selected) selected - id else selected + id }
            if (archivedView) ChatList(all, selected, pick, onOpenChat, archivedView = true, onShown = { shown = it })
            else HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = selected.isEmpty()) { page ->
                if (page == CHATS) ChatList(all, selected, pick, onOpenChat, onOpenArchived = { archivedView = true }, onShown = { shown = it }) else CallsList(onOpenChat = onOpenChat, onNewLink = onNewCallLink)
            }
        }
    }

    if (muting) MuteDialog(onDismiss = { muting = false }) { choice ->
        val ids = selected; done()
        scope.launch { c.chatPrefs.mute(ids, muteUntil(choice, System.currentTimeMillis())) }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        text = { Text(pluralStringResource(R.plurals.delete_chats_confirm, selected.size, selected.size)) },
        confirmButton = { TextButton({ val ids = selected; done(); scope.launch { ids.forEach { c.deleteChat(it) } } }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.cancel)) } })
    if (listing) ListPickerDialog(lists, onDismiss = { listing = false },
        onPick = { list -> val ids = selected; done(); scope.launch { c.chatPrefs.addToList(list.id, ids) } },
        onNew = { listing = false; newList = true })
    if (newList) ListEditorDialog(ListDraft(null, "", selected), all.orEmpty().map { it.chat }, onDismiss = { newList = false },
        onSave = { name, ids -> done(); scope.launch { c.chatPrefs.createList(name, ids) } })
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Tab(icon: ImageVector, label: String, count: Int, countText: String, selected: Boolean, onClick: () -> Unit) {
    NavigationBarItem(
        selected = selected, onClick = onClick,
        // Material hides the icon (and so the badge) from screen readers when there is a label: the count is said with the label.
        icon = {
            BadgedBox(badge = {
                if (count > 0) Badge(containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary) { Text(if (count > 99) "99+" else count.toString()) }
            }) { Icon(icon, null) }
        },
        label = { Text(label, modifier = if (count > 0) Modifier.semantics { contentDescription = countText } else Modifier) },
    )
}
