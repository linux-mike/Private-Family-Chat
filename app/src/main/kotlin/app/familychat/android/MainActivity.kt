package app.familychat.android

import androidx.compose.runtime.remember
import app.familychat.android.ui.groups.JoinGroupDialog
import app.familychat.android.ui.groups.GroupLinkScreen
import app.familychat.android.ui.onboarding.NewerDataScreen
import android.graphics.Color as AndroidColor
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import app.familychat.android.call.CallActivity
import app.familychat.core.call.CallPhase
import app.familychat.protocol.groupChatId
import app.familychat.protocol.groupIdOf
import app.familychat.android.ui.groups.AddMembersScreen
import app.familychat.android.ui.groups.GroupInfoScreen
import app.familychat.android.ui.groups.NewGroupScreen
import android.net.Uri
import app.familychat.android.ui.media.ChatMediaScreen
import app.familychat.android.ui.media.MediaViewerScreen
import app.familychat.core.msg.ChatMessage
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.familychat.android.data.AccountEntity
import app.familychat.android.sync.ConnectionService
import app.familychat.android.sync.Notifier
import app.familychat.android.ui.admin.InviteScreen
import app.familychat.android.ui.chat.ChatScreen
import app.familychat.android.ui.home.HomeScreen
import app.familychat.android.ui.members.ContactScreen
import app.familychat.android.ui.members.MembersScreen
import app.familychat.android.ui.onboarding.OnboardingScreen
import app.familychat.android.ui.onboarding.RemovedScreen
import app.familychat.android.ui.onboarding.SetupScreen
import app.familychat.android.ui.profile.ProfileScreen
import app.familychat.android.ui.settings.SettingsScreen
import app.familychat.android.ui.theme.FamilyChatTheme

class MainActivity : ComponentActivity() {
    private var inviteCode by mutableStateOf<String?>(null)
    private var chatToOpen by mutableStateOf<String?>(null)

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) read(intent)
        val container = (application as FamilyChatApp).container
        setContent {
            val look by container.theme.choice.collectAsStateWithLifecycle()
            val dark = look.dark(isSystemInDarkTheme())
            // The clock and the icons at the screen's edges follow the app's look, not the phone's.
            DisposableEffect(dark) {
                enableEdgeToEdge(SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT) { dark },
                    SystemBarStyle.auto(AndroidColor.argb(0xe6, 0xff, 0xff, 0xff), AndroidColor.argb(0x80, 0x1b, 0x1b, 0x1b)) { dark })
                onDispose { }
            }
            FamilyChatTheme(darkTheme = dark) {
                val session by container.session.collectAsStateWithLifecycle()
                var showSetup by rememberSaveable { mutableStateOf(false) }
                when (val s = session) {
                    Session.Loading -> Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                    Session.NoAccount -> {
                        // Whoever passes through joining sees the permissions page next.
                        androidx.compose.runtime.SideEffect { showSetup = true }
                        OnboardingScreen(inviteCode)
                    }
                    Session.NewerData -> NewerDataScreen(container.updater)
                    Session.Removed -> RemovedScreen { container.scope.launch { container.acknowledgeRemoved() } }
                    is Session.Active ->
                        if (showSetup) SetupScreen { showSetup = false; inviteCode = null }
                        else MainNav(s.account, chatToOpen) { chatToOpen = null }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // If Android refused the background start earlier, the app being visible makes it allowed now.
        val container = (application as FamilyChatApp).container
        if (container.session.value is Session.Active) ConnectionService.start(this)
        // A live location that still runs (the phone was restarted, or Android stopped the app) is taken up again.
        container.pruneLive()
        if (container.liveShares.value.isNotEmpty()) app.familychat.android.sync.LiveLocationService.start(this)
        // Updates come from the server, not a store: every time the app is opened it looks whether there is one.
        container.scope.launch { container.updater.check(opened = true) }
        // The banner above the chats says it now.
        app.familychat.android.update.hideUpdateNotification(this)
        // A call is ringing and the app was opened by hand (its notifications may be switched off, so there was no
        // banner to tap): the call comes first.
        if (container.calls.state.value?.let { !it.over && it.phase == CallPhase.RINGING_HERE } == true) CallActivity.show(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(Notifier.EXTRA_PEER)?.let { chatToOpen = it }
        val data = intent.data ?: return
        // A group's invitation: the app asks whether to join once someone is signed in.
        if ((application as FamilyChatApp).container.offerGroupInvite(data.toString())) return
        // A call link: the app asks whether to come into the call.
        if ((application as FamilyChatApp).container.offerCallLink(data.toString())) return
        // An invitation to the server itself: familychat://invite/CODE or https://<server>/i/CODE — and nothing else
        // (a group's link that cannot be read is not a code).
        val code = when {
            data.scheme == "familychat" && data.host == "invite" -> data.pathSegments.firstOrNull()
            data.scheme == "https" && data.pathSegments.firstOrNull() == "i" -> data.pathSegments.getOrNull(1)
            else -> null
        }
        if (!code.isNullOrBlank() && code.length <= 20 && code.all { it.isLetterOrDigit() || it == '-' }) inviteCode = code.uppercase()
    }
}

@Composable
private fun MainNav(account: AccountEntity, chatToOpen: String?, onChatOpened: () -> Unit) {
    val nav = rememberNavController()
    val appContainer = app.familychat.android.ui.common.container()
    // A group's chat id has a colon in it: encoded, so that it stays one piece of the route.
    fun openChat(id: String) = nav.navigate("chat/${Uri.encode(id)}") { popUpTo("chats"); launchSingleTop = true }
    LaunchedEffect(chatToOpen) {
        if (chatToOpen != null) { openChat(chatToOpen); onChatOpened() }
    }
    // The message id came from the other phone: encoded, so that nothing in it can be read as part of the route.
    fun view(peer: String, m: ChatMessage) = nav.navigate("view/${Uri.encode(peer)}/${if (m.outgoing) "out" else "in"}/${Uri.encode(m.id)}") { launchSingleTop = true }
    fun media(chatId: String) = nav.navigate("media/${Uri.encode(chatId)}")
    // Someone followed a group's link, from outside the app or in a chat: nothing is sent before they say yes.
    val asked by appContainer.groupInvite.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { appContainer.joinNotices.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() } }
    // Whoever is in the group already is taken to its chat instead.
    var joinable by remember { mutableStateOf<app.familychat.core.msg.GroupInvite?>(null) }
    LaunchedEffect(asked) {
        val invite = asked
        joinable = if (invite != null && appContainer.groups.group(invite.groupId)?.has(account.userId) == true) {
            appContainer.dropGroupInvite(); openChat(app.familychat.protocol.groupChatId(invite.groupId)); null
        } else invite
    }
    joinable?.let { invite -> JoinGroupDialog(invite, onJoin = { appContainer.askToJoin(invite) }, onDismiss = { appContainer.dropGroupInvite() }) }
    // Someone followed a call link (from outside the app, in a chat, or from the list of calls): the same question.
    val callLink by appContainer.callLink.collectAsStateWithLifecycle()
    callLink?.let { link -> app.familychat.android.ui.calls.JoinCallLink(link) { appContainer.dropCallLink() } }
    val back: () -> Unit = { nav.popBackStack() }
    NavHost(nav, startDestination = "chats") {
        composable("chats") {
            HomeScreen(account.isAdmin, onOpenChat = ::openChat, onNewChat = { nav.navigate("members") }, onNewGroup = { nav.navigate("newgroup") },
                onProfile = { nav.navigate("profile") }, onInvite = { nav.navigate("invite") }, onSettings = { nav.navigate("settings") },
                onNewCall = { nav.navigate("newcall") }, onStarred = { nav.navigate("starred") }, onSearch = { nav.navigate("search") },
                onNewCallLink = { nav.navigate("calllink") })
        }
        composable("chat/{id}") { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            val groupId = groupIdOf(id)
            ChatScreen(id, onBack = back, onContact = { nav.navigate(if (groupId != null) "group/$groupId" else "contact/$id") },
                onMedia = { media(id) }, onView = { view(id, it) }, onOpenChat = ::openChat,
                onInfo = { nav.navigate("info/${Uri.encode(id)}/${Uri.encode(it.id)}") }, onSearch = { nav.navigate("search/${Uri.encode(id)}") })
        }
        composable("members") { MembersScreen(onBack = back, onPick = ::openChat, onNewGroup = { nav.navigate("newgroup") }) }
        composable("newgroup") { NewGroupScreen(onBack = back, onCreated = ::openChat) }
        composable("group/{id}") { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            GroupInfoScreen(id, onBack = back, onMedia = { media(groupChatId(id)) }, onAddMembers = { nav.navigate("group/$id/add") }, onLink = { nav.navigate("group/$id/link") },
                onMessage = ::openChat, onViewMember = { nav.navigate("contact/$it") }, onDeleted = { nav.popBackStack("chats", inclusive = false) })
        }
        composable("group/{id}/add") { entry -> AddMembersScreen(entry.arguments?.getString("id").orEmpty(), onBack = back) }
        composable("group/{id}/link") { entry -> GroupLinkScreen(entry.arguments?.getString("id").orEmpty(), onBack = back) }
        composable("contact/{id}") { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            ContactScreen(id, account.isAdmin, onBack = back, onMessage = { openChat(id) }, onMedia = { media(id) }, onGroup = { openChat(it) })
        }
        composable("media/{id}") { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            ChatMediaScreen(id, onBack = back, onView = { view(id, it) })
        }
        composable("view/{id}/{direction}/{message}") { entry ->
            MediaViewerScreen(entry.arguments?.getString("id").orEmpty(), entry.arguments?.getString("direction") == "out",
                entry.arguments?.getString("message").orEmpty(), onBack = back)
        }
        composable("newcall") { app.familychat.android.ui.calls.NewCallScreen(onBack = back) }
        composable("calllink") { app.familychat.android.ui.calls.NewCallLinkScreen(onBack = back) }
        composable("starred") {
            val c = app.familychat.android.ui.common.container()
            // back from the chat leads to this list again
            app.familychat.android.ui.starred.StarredScreen(onBack = back) { chatId, messageId ->
                c.focus.value = chatId to messageId
                nav.navigate("chat/${Uri.encode(chatId)}") { launchSingleTop = true }
            }
        }
        // A hit of a search: its chat, at that message. From a search inside a chat that is the chat underneath.
        fun openAt(chatId: String, messageId: String) {
            appContainer.focus.value = chatId to messageId
            nav.navigate("chat/${Uri.encode(chatId)}") { popUpTo("chats"); launchSingleTop = true }
        }
        composable("search") { app.familychat.android.ui.search.SearchScreen(null, onBack = back, onOpen = ::openAt) }
        composable("search/{chat}") { entry ->
            app.familychat.android.ui.search.SearchScreen(entry.arguments?.getString("chat").orEmpty(), onBack = back, onOpen = ::openAt)
        }
        composable("info/{chat}/{message}") { entry ->
            app.familychat.android.ui.chat.MessageInfoScreen(entry.arguments?.getString("chat").orEmpty(), entry.arguments?.getString("message").orEmpty(), onBack = back)
        }
        composable("wallpaper") { app.familychat.android.ui.settings.WallpaperScreen(onBack = back) }
        composable("profile") { ProfileScreen(account, onBack = back) }
        composable("invite") { InviteScreen(onBack = back) }
        composable("settings") { SettingsScreen(onBack = back, onWallpaper = { nav.navigate("wallpaper") }) }
    }
}
