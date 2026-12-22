@file:OptIn(ExperimentalMaterial3Api::class)

package app.familychat.android.ui.home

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
               onInvite: () -> Unit, onSettings: () -> Unit, onNewCall: () -> Unit, onStarred: () -> Unit = {}, onSearch: () -> Unit = {}) {
    val c = container()
    val conn by c.connState.collectAsStateWithLifecycle()
    val chats by c.messages.chats().collectAsStateWithLifecycle(initialValue = null)
    val calls by c.messages.calls().collectAsStateWithLifecycle(initialValue = null)
    val seenAt by c.calls.callsSeenAt.collectAsStateWithLifecycle()
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }

    val unread = chats.orEmpty().count { it.unreadCount > 0 }
    val missed = missedSince(calls.orEmpty(), seenAt)
    // Looking at the calls is what clears their count — also for a call missed while the list is on screen.
    val newest = calls.orEmpty().maxOfOrNull { it.sentAt }
    LaunchedEffect(pager.settledPage, newest) { if (pager.settledPage == CALLS && newest != null) c.calls.callsSeen(newest) }

    // Back leads to the chats first, and only from there out of the app.
    BackHandler(enabled = pager.currentPage != CHATS) { scope.launch { pager.animateScrollToPage(CHATS) } }

    Scaffold(
        topBar = {
            TopAppBar(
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
            NavigationBar {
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
            FloatingActionButton(onClick = if (onCalls) onNewCall else onNewChat, containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary) {
                if (onCalls) Icon(Icons.Filled.AddIcCall, stringResource(R.string.new_call)) else Icon(Icons.AutoMirrored.Filled.Chat, stringResource(R.string.new_chat))
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            UpdateBanner()
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                if (page == CHATS) ChatList(onOpenChat = onOpenChat) else CallsList(onOpenChat = onOpenChat)
            }
        }
    }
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
