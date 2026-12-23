@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package app.familychat.android.ui.chat

import androidx.compose.ui.res.pluralStringResource
import app.familychat.android.ui.common.NowPlayingBar
import app.familychat.core.msg.heard
import app.familychat.android.ui.map.LocationPickerDialog
import app.familychat.android.ui.map.MapViewerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import app.familychat.protocol.ContactCard
import app.familychat.protocol.Share
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalResources
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.semantics.Role
import app.familychat.core.msg.MAX_PINS
import app.familychat.core.msg.pinnedMessages
import app.familychat.core.msg.previewAddress
import app.familychat.protocol.LinkPreview
import androidx.compose.foundation.Image
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import app.familychat.android.ui.theme.LocalChatFontScale
import app.familychat.android.ui.theme.Wallpaper
import kotlinx.coroutines.delay
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.familychat.core.msg.quote
import kotlinx.coroutines.delay
import app.familychat.android.call.groupCallBar
import app.familychat.android.call.StartGroupCall
import app.familychat.android.call.GroupCallBar
import app.familychat.android.call.GroupCallBanner
import app.familychat.android.ui.calls.CallLine
import app.familychat.android.call.CallActivity
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.flowOf
import app.familychat.protocol.groupIdOf
import app.familychat.android.ui.groups.senderColor
import app.familychat.android.ui.groups.groupNoteText
import app.familychat.android.ui.groups.GroupAvatar
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.familychat.android.R
import app.familychat.android.ui.common.openFile
import app.familychat.android.ui.common.shareFile
import androidx.compose.material.icons.filled.Download
import app.familychat.android.ui.common.canSaveToGallery
import app.familychat.android.ui.media.rememberSaveAction
import app.familychat.android.ui.media.rememberSaveAllAction
import app.familychat.protocol.AttachmentKind
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.brandBarColors
import app.familychat.android.ui.common.container
import app.familychat.android.ui.common.copyToClipboard
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.TimelineItem
import app.familychat.core.msg.chatTimeline
import app.familychat.core.msg.shownAt
import app.familychat.core.msg.MsgKind
import app.familychat.core.msg.MsgStatus
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import app.familychat.android.ui.common.inLanguage
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val timeFmt by inLanguage { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }
private val dateFmt by inLanguage { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
private val shortDateFmt by inLanguage { DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT) }

private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
fun formatTime(ms: Long): String = timeFmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
fun formatListTime(ms: Long): String = if (day(ms) == LocalDate.now()) formatTime(ms) else shortDateFmt.format(day(ms))

@Composable
fun StatusTick(status: MsgStatus, onBubble: Boolean, modifier: Modifier = Modifier) {
    val colors = FamilyChatTheme.chatColors
    val muted = if (onBubble) colors.onOutgoingBubble.copy(alpha = 0.8f) else colors.tick
    val read = if (onBubble) colors.readTick else MaterialTheme.colorScheme.tertiary
    when (status) {
        MsgStatus.PENDING -> Icon(Icons.Filled.Schedule, stringResource(R.string.status_pending), modifier, tint = muted)
        MsgStatus.SENT -> Icon(Icons.Filled.Done, stringResource(R.string.status_sent), modifier, tint = muted)
        MsgStatus.DELIVERED -> Icon(Icons.Filled.DoneAll, stringResource(R.string.status_delivered), modifier, tint = muted)
        MsgStatus.READ -> Icon(Icons.Filled.DoneAll, stringResource(R.string.status_read), modifier, tint = read)
        MsgStatus.FAILED -> Icon(Icons.Filled.ErrorOutline, stringResource(R.string.status_failed), modifier,
            tint = if (onBubble) colors.onOutgoingBubble else MaterialTheme.colorScheme.error)
        else -> Unit
    }
}

/** Names one message of a chat: an id alone does not, a sent and a received one may share it. */
fun ChatMessage.pickKey(): String = (if (outgoing) "o" else "i") + id

@Composable
fun ChatScreen(peerUserId: String, onBack: () -> Unit, onContact: () -> Unit, onMedia: () -> Unit, onView: (ChatMessage) -> Unit, onOpenChat: (String) -> Unit = {},
               onInfo: (ChatMessage) -> Unit = {}, onSearch: () -> Unit = {}) {
    val size by container().chatLook.fontSize.collectAsStateWithLifecycle()
    val transferProgress by container().transferProgress.collectAsStateWithLifecycle()
    // Whether a voice message was listened to: by this phone (received), by the other person or by everybody else in the group (sent).
    val c = container()
    val selfId = c.selfId.orEmpty()
    val groupId = remember(peerUserId) { groupIdOf(peerUserId) }
    val group by remember(groupId) { if (groupId != null) c.groups.groupFlow(groupId) else flowOf(null) }.collectAsStateWithLifecycle(initialValue = null)
    val members = group?.members?.map { it.userId }
    val heard = remember(selfId, members) { { m: ChatMessage -> m.heard(selfId, members) } }
    val own by c.selfMember.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalChatFontScale provides size.scale, LocalTransferProgress provides transferProgress, LocalHeard provides heard,
        LocalOwnName provides own?.displayName.orEmpty(), LocalOwnLinks provides { link: String -> c.offerGroupInvite(link) || c.offerCallLink(link) }) { ChatContent(peerUserId, onBack, onContact, onMedia, onView, onOpenChat, onInfo, onSearch) }
}

@Composable
private fun ChatContent(peerUserId: String, onBack: () -> Unit, onContact: () -> Unit, onMedia: () -> Unit, onView: (ChatMessage) -> Unit, onOpenChat: (String) -> Unit,
                        onInfo: (ChatMessage) -> Unit, onSearch: () -> Unit) {
    val c = container()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val chatColors = FamilyChatTheme.chatColors
    val contact by c.contacts.contact(peerUserId).collectAsStateWithLifecycle(initialValue = null)
    // Null until the chat has been read from the database: only then is there a "top of the chat" to show.
    val stored by c.messages.messages(peerUserId).collectAsStateWithLifecycle(initialValue = null)
    val messages = stored ?: emptyList()
    val typingSet by c.typing.collectAsStateWithLifecycle()
    val seenBy by c.seen.collectAsStateWithLifecycle()
    // A group chat: [peerUserId] is the group's chat id, and the people in it are looked up by id.
    val groupId = remember(peerUserId) { groupIdOf(peerUserId) }
    val isGroup = groupId != null
    val groupFlow = remember(groupId) { if (groupId != null) c.groups.groupFlow(groupId) else flowOf(null) }
    val group by groupFlow.collectAsStateWithLifecycle(initialValue = null)
    val people by c.contacts.byId().collectAsStateWithLifecycle(initialValue = emptyMap())
    val selfId = c.selfId.orEmpty()
    val unknown = stringResource(R.string.unknown_name)
    val you = stringResource(R.string.you)
    fun nameOf(id: String) = if (id == selfId) you else people[id]?.displayName ?: unknown
    val name = group?.name ?: contact?.displayName ?: (if (isGroup) "" else unknown)
    val removed = contact?.removed == true
    val inGroup = group?.has(selfId) == true
    val blockedIds by c.blockedIds.collectAsStateWithLifecycle()
    val isBlocked = !isGroup && peerUserId in blockedIds
    val canSend = if (isGroup) inGroup else !removed && !isBlocked
    // In a group where only admins write, everybody else still reacts, votes and pins: only words are the admins'.
    val canWrite = canSend && group?.maySend(selfId) != false
    val groupAdmin = group?.isAdmin(selfId) == true
    val askingFlow = remember(peerUserId) { groupIdOf(peerUserId)?.let { c.groups.requestsFlow(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
    val askingAll by askingFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val asking = askingAll.filterNot { group?.has(it.userId) == true }
    val everyone = stringResource(R.string.mention_all)
    val mentionable = remember(group, people, everyone) {
        group?.let { g -> app.familychat.core.text.mentionable(g, selfId, everyone) { people[it]?.displayName } }.orEmpty()
    }
    var confirmBlock by remember { mutableStateOf(false) }
    val admins = remember(people, peerUserId, selfId) { people.values.filter { it.isAdmin && !it.removed && it.userId != peerUserId && it.userId != selfId }.map { it.displayName } }
    val canReport = !isGroup && admins.isNotEmpty()
    // the administrators a report would go to; null: not asked for, empty: there is nobody
    var reportTo by remember { mutableStateOf<List<String>?>(null) }
    val memberLine = remember(group, people) {
        group?.let { g ->
            val others = g.members.filter { it.userId != selfId }.map { people[it.userId]?.displayName ?: unknown }.sortedWith(String.CASE_INSENSITIVE_ORDER)
            (if (g.has(selfId)) others + you else others).joinToString(", ")
        }
    }
    var confirmExit by remember { mutableStateOf(false) }
    var draft by rememberSaveable(peerUserId) { mutableStateOf("") }
    var draftLoaded by rememberSaveable(peerUserId) { mutableStateOf(false) }
    // While a message is being changed the input bar holds its words; what was written before waits here.
    var parked by rememberSaveable(peerUserId) { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    // messages written now and sent later
    val waiting by remember(peerUserId) { c.scheduled.ofChat(peerUserId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    var scheduling by rememberSaveable { mutableStateOf(false) }
    var showWaiting by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var lastTypingSent by remember { mutableLongStateOf(0L) }
    val listState = rememberLazyListState()
    val save = rememberSaveAction()
    val saveAll = rememberSaveAllAction()
    LaunchedEffect(Unit) { c.notices.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }

    // ---- picking messages, and what is being answered or edited
    var picked by remember { mutableStateOf(emptySet<String>()) }
    // Kept by key, so that they outlive a look at a photo or at the contact: otherwise the words written for an edit
    // would go out as a new message. Looked up afresh each time: a message that has gone is not answered or edited.
    var replyKey by rememberSaveable(peerUserId) { mutableStateOf<String?>(null) }
    var editKey by rememberSaveable(peerUserId) { mutableStateOf<String?>(null) }
    val replyTo = replyKey?.let { k -> messages.firstOrNull { it.kind == MsgKind.TEXT && !it.deleted && it.pickKey() == k } }
    val editing = editKey?.let { k -> messages.firstOrNull { it.kind == MsgKind.TEXT && !it.deleted && it.pickKey() == k } }
    // the preview for the first web address in what is being written
    val previewsOn by c.linkPreviews.on.collectAsStateWithLifecycle()
    var preview by remember { mutableStateOf<LinkPreview?>(null) }
    var noPreviewFor by rememberSaveable { mutableStateOf<String?>(null) }   // taken off by the person for this address
    val address = if (previewsOn && editKey == null) remember(draft) { previewAddress(draft) } else null
    LaunchedEffect(address) {
        preview = null
        if (address != null && address != noPreviewFor) { delay(600); preview = c.linkPreview(address) }   // once the typing pauses
    }
    var askDelete by remember { mutableStateOf(false) }
    var forwarding by remember { mutableStateOf<List<ChatMessage>?>(null) }
    var reactionsOf by remember { mutableStateOf<String?>(null) }
    // a contact card, poll or event being made (SHARE_CONTACT, …), and the message whose votes, guests or calling off is on screen
    var sharing by rememberSaveable { mutableStateOf<String?>(null) }
    var votesOf by remember { mutableStateOf<String?>(null) }
    var guestsOf by remember { mutableStateOf<String?>(null) }
    var mapOf by remember { mutableStateOf<String?>(null) }
    var cancelling by remember { mutableStateOf<String?>(null) }
    var moreEmojiFor by remember { mutableStateOf<String?>(null) }
    var flash by remember { mutableStateOf<String?>(null) }
    var pickMenu by remember { mutableStateOf(false) }
    val selected = remember(messages, picked) { if (picked.isEmpty()) emptyList() else messages.filter { it.kind == MsgKind.TEXT && it.pickKey() in picked } }
    val actions = selectionActions(selected, System.currentTimeMillis(), c.editWindowMs, c.deleteWindowMs, canSend, admin = groupAdmin, canWrite = canWrite)
    // the messages pinned to the top; a pin ends by itself, so the clock is looked at now and then
    val clock by produceState(System.currentTimeMillis()) { while (true) { delay(30_000); value = System.currentTimeMillis() } }
    val pins = remember(messages, clock) { pinnedMessages(messages, clock) }
    var pinShown by remember(peerUserId) { mutableIntStateOf(0) }
    var pinning by remember { mutableStateOf<ChatMessage?>(null) }
    fun unpick() { picked = emptySet(); pickMenu = false }
    fun toggle(m: ChatMessage) { val k = m.pickKey(); picked = if (k in picked) picked - k else picked + k }
    // What was picked has gone meanwhile (deleted on this phone): nothing is left to act on.
    LaunchedEffect(picked, selected.size) { if (picked.isNotEmpty() && selected.isEmpty()) unpick() }
    LaunchedEffect(flash) { if (flash != null) { delay(1400); flash = null } }
    BackHandler(enabled = picked.isNotEmpty()) { unpick() }
    // What was written here and not sent is kept for the next visit — but not the words of a message being changed.
    LaunchedEffect(peerUserId) {
        if (!draftLoaded) { val kept = c.messages.draft(peerUserId); if (draft.isEmpty() && editKey == null) draft = kept; draftLoaded = true }
    }
    val toKeep = if (editKey == null) draft else parked
    LaunchedEffect(toKeep, draftLoaded) { if (draftLoaded) { delay(400); c.messages.setDraft(peerUserId, toKeep) } }
    val unsent by rememberUpdatedState(if (draftLoaded) toKeep else null)
    DisposableEffect(peerUserId) { onDispose { unsent?.let { text -> c.scope.launch { c.messages.setDraft(peerUserId, text) } } } }
    // Once it is known that nothing can be written here any more, words left unsent would only sit in the chat list for good.
    val knownClosed = !canSend && (if (isGroup) group != null else contact != null)
    LaunchedEffect(knownClosed, draftLoaded) { if (knownClosed && draftLoaded) { editKey = null; parked = ""; draft = "" } }
    fun leaveEdit() { editKey = null; draft = parked; parked = "" }
    fun stopEditing() { if (editKey != null) leaveEdit() }
    // What was being edited has gone (deleted meanwhile): its words are not left behind to be sent as a new message.
    LaunchedEffect(stored != null, editKey, editing == null) { if (stored != null && editKey != null && editing == null) leaveEdit() }

    fun tap(m: ChatMessage) {
        val a = m.attachment
        val path = m.filePath()
        when {
            m.deleted -> Unit
            m.outgoing && m.status == MsgStatus.FAILED -> scope.launch { c.retry(m.id) }
            a == null -> Unit
            path == null -> if (m.fileState() == FileState.WAITING) c.download(peerUserId, m.id)
            a.kind == AttachmentKind.VOICE -> c.playVoice(m, path)
            a.kind == AttachmentKind.VIDEO && a.round -> { c.toggleNote(path); if (!m.outgoing) c.markPlayed(peerUserId, m.id) }
            a.kind == AttachmentKind.FILE -> if (!openFile(context, path, a.mime)) Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show()
            else -> onView(m)
        }
    }

    fun shareAction(m: ChatMessage, a: ShareAction) {
        val share = m.share ?: return
        fun orSay(opened: Boolean) { if (!opened) Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show() }
        when (a) {
            is ShareAction.Vote -> if (canSend) scope.launch { c.vote(peerUserId, m.id, a.option) }
            ShareAction.ShowVotes -> votesOf = m.pickKey()
            is ShareAction.Rsvp -> if (canSend) scope.launch { c.rsvp(peerUserId, m.id, a.answer) }
            ShareAction.ShowGuests -> guestsOf = m.pickKey()
            ShareAction.AddToCalendar -> share.event?.let { orSay(addToCalendar(context, it)) }
            ShareAction.CancelEvent -> if (canSend) cancelling = m.id
            // the app asks first, and says who is there
            is ShareAction.JoinCall -> c.callLink.value = a.link
            is ShareAction.Message -> onOpenChat(a.userId)
            ShareAction.SaveContact -> share.contact?.let { orSay(saveContact(context, it)) }
            is ShareAction.Dial -> orSay(dial(context, a.number))
            is ShareAction.Mail -> orSay(mail(context, a.address))
            ShareAction.OpenMap -> mapOf = m.pickKey()
            ShareAction.StopLive -> scope.launch { c.stopLive(peerUserId, m.id) }
        }
    }

    LifecycleResumeEffect(peerUserId) {
        c.openChat.value = peerUserId; resumed = true
        c.watchPresence(peerUserId)
        onPauseOrDispose { c.soundNote.value = null; if (c.openChat.value == peerUserId) { c.openChat.value = null; c.watchPresence(null) }; resumed = false; c.setTyping(peerUserId, false)
            // A voice message goes on playing; only a recording that was being listened to before sending ends here.
            if (c.voicePlayer.now.value?.track == null) c.voicePlayer.stop() }
    }
    val newestKey = messages.lastOrNull()?.let { it.id + it.outgoing }
    LaunchedEffect(newestKey, resumed) { if (resumed) c.markRead(peerUserId) }
    LaunchedEffect(newestKey) { if (listState.firstVisibleItemIndex <= 3) listState.animateScrollToItem(0) }

    val items = remember(messages) { chatTimeline(messages, ZoneId.systemDefault()).asReversed() }
    // Messages one person wrote in a row belong together: they sit closer, the first carries the name (in a group),
    // the last the small corner.
    val runs = remember(messages) {
        val starts = HashSet<String>(); val ends = HashSet<String>()
        fun together(a: ChatMessage, b: ChatMessage) = a.kind == MsgKind.TEXT && b.kind == MsgKind.TEXT && a.outgoing == b.outgoing &&
            a.senderUserId == b.senderUserId && day(a.shownAt()) == day(b.shownAt())
        messages.forEachIndexed { i, m ->
            if (m.kind != MsgKind.TEXT) return@forEachIndexed
            if (i == 0 || !together(messages[i - 1], m)) starts += m.pickKey()
            if (i == messages.lastIndex || !together(m, messages[i + 1])) ends += m.pickKey()
        }
        starts to ends
    }

    /** Brings a message into view and lets it light up for a moment. */
    fun show(messageId: String, animated: Boolean = true): Boolean {
        val i = items.indexOfFirst { it is TimelineItem.Msg && it.message.kind == MsgKind.TEXT && it.message.id == messageId }
        if (i < 0) return false
        val key = (items[i] as TimelineItem.Msg).message.pickKey()
        scope.launch { if (animated) listState.animateScrollToItem(i) else listState.scrollToItem(i); flash = key }
        return true
    }
    // Opened from the list of starred messages: go to that message.
    val focus by c.focus.collectAsStateWithLifecycle()
    LaunchedEffect(focus, items.size) {
        val f = focus
        if (f != null && f.first == peerUserId && items.isNotEmpty()) { c.focus.value = null; show(f.second, animated = false) }
    }

    // The call that is running in this group, if any: it can be joined, and one's own leads back to the call screen.
    val ongoingCalls by c.calls.ongoing.collectAsStateWithLifecycle()
    val currentCall by c.calls.state.collectAsStateWithLifecycle()
    val running = groupId?.let { ongoingCalls[it] }
    val callBar = groupCallBar(running, selfId, currentCall)
    var askGroupCall by remember { mutableStateOf<Boolean?>(null) }   // the video flag of the call asked about
    val groupCall: (Boolean) -> Unit = { video ->
        when (callBar) {
            GroupCallBar.RETURN -> CallActivity.show(context)
            GroupCallBar.JOIN -> groupId?.let { CallActivity.joinGroup(context, it, video) }
            GroupCallBar.NONE -> askGroupCall = video
        }
    }
    askGroupCall?.let { video ->
        groupId?.let { StartGroupCall(it, name, video) { askGroupCall = null } }
    }

    val wallpaper by c.chatLook.wallpaper.collectAsStateWithLifecycle()
    Scaffold(
        containerColor = (wallpaper as? Wallpaper.Plain)?.let { Color(it.argb) } ?: chatColors.chatBackground,
        topBar = {
            if (picked.isNotEmpty()) {
                // Messages are picked: the bar offers what can be done with them.
                val count = stringResource(R.string.selected_count, selected.size)
                TopAppBar(
                    title = { Text(selected.size.toString(), Modifier.semantics { contentDescription = count }) },
                    navigationIcon = { IconButton(onClick = { unpick() }) { Icon(Icons.Filled.Close, stringResource(R.string.action_close_selection)) } },
                    actions = {
                        val one = selected.singleOrNull()
                        if (actions.reply && one != null) IconButton(onClick = { stopEditing(); replyKey = one.pickKey(); unpick() }) { Icon(Icons.AutoMirrored.Filled.Reply, stringResource(R.string.action_reply)) }
                        if (actions.star || actions.unstar) IconButton(onClick = { val list = selected; val on = actions.star; unpick(); scope.launch { c.star(peerUserId, list, on) } }) {
                            if (actions.star) Icon(Icons.Filled.Star, stringResource(R.string.action_star)) else Icon(Icons.Filled.StarBorder, stringResource(R.string.action_unstar))
                        }
                        if (actions.saveAll && canSaveToGallery) IconButton(onClick = { val list = selected; unpick(); saveAll(list) }) {
                            Icon(Icons.Filled.Download, stringResource(R.string.save_all))
                        }
                        IconButton(onClick = { askDelete = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete)) }
                        if (actions.copy) IconButton(onClick = { copyToClipboard(context, copyText(selected)); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show(); unpick() }) {
                            Icon(Icons.Filled.ContentCopy, stringResource(R.string.copy))
                        }
                        if (actions.forward) IconButton(onClick = { forwarding = selected }) { Icon(Icons.AutoMirrored.Filled.Forward, stringResource(R.string.action_forward)) }
                        if (one != null && (actions.edit || actions.save || actions.info || actions.pin || actions.unpin)) {
                            IconButton(onClick = { pickMenu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.menu)) }
                            DropdownMenu(pickMenu, { pickMenu = false }) {
                                if (actions.info) DropdownMenuItem({ Text(stringResource(R.string.action_info)) }, { pickMenu = false; unpick(); onInfo(one) })
                                if (actions.pin) DropdownMenuItem({ Text(stringResource(R.string.action_pin)) }, { pinning = one; unpick() })
                                if (actions.unpin) DropdownMenuItem({ Text(stringResource(R.string.action_unpin)) }, { unpick(); scope.launch { c.pin(peerUserId, one.id, null) } })
                                if (actions.edit) DropdownMenuItem({ Text(stringResource(R.string.action_edit)) }, { replyKey = null; if (editKey == null) parked = draft; editKey = one.pickKey(); draft = one.body; unpick() })
                                if (actions.save) {
                                    DropdownMenuItem({ Text(stringResource(R.string.save)) }, { one.attachment?.let(save); unpick() })
                                    DropdownMenuItem({ Text(stringResource(R.string.share)) }, { val path = one.filePath(); if (path != null) shareFile(context, path, one.attachment!!.mime); unpick() })
                                }
                            }
                        }
                    },
                    colors = brandBarColors(),
                )
            } else TopAppBar(
                title = {
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onContact).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (groupId != null) GroupAvatar(groupId, group?.photo, size = 38.dp) else Avatar(peerUserId, name, contact?.avatarVersion ?: 0, size = 38.dp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            if (isGroup) memberLine?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium) }
                            else if (peerUserId in typingSet) Text(stringResource(R.string.typing), style = MaterialTheme.typography.labelMedium)
                            else if (!removed) presenceLine(context, seenBy[peerUserId], clock)?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (!isGroup && !removed) {
                        IconButton(onClick = { CallActivity.call(context, peerUserId, video = true) }) { Icon(Icons.Filled.Videocam, stringResource(R.string.call_video)) }
                        IconButton(onClick = { CallActivity.call(context, peerUserId, video = false) }) { Icon(Icons.Filled.Call, stringResource(R.string.call_voice)) }
                    }
                    // A group can be called while this phone is in it and it is not alone there.
                    if (isGroup && inGroup && (group?.members?.size ?: 0) >= 2) {
                        IconButton(onClick = { groupCall(true) }) { Icon(Icons.Filled.Videocam, stringResource(if (callBar == GroupCallBar.JOIN) R.string.call_group_join_video else R.string.call_group_video)) }
                        IconButton(onClick = { groupCall(false) }) { Icon(Icons.Filled.Call, stringResource(if (callBar == GroupCallBar.JOIN) R.string.call_group_join_voice else R.string.call_group_voice)) }
                    }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.menu)) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.action_search)) }, { menu = false; onSearch() })
                        if (waiting.isNotEmpty()) DropdownMenuItem({ Text(stringResource(R.string.scheduled_title)) }, { menu = false; showWaiting = true })
                        if (isGroup) {
                            DropdownMenuItem({ Text(stringResource(R.string.group_info)) }, { menu = false; onContact() })
                            DropdownMenuItem({ Text(stringResource(R.string.view_media)) }, { menu = false; onMedia() })
                            DropdownMenuItem({ Text(stringResource(R.string.clear_chat)) }, { menu = false; confirmClear = true })
                            // as in WhatsApp: leave first, and only then can the group be deleted from this phone
                            if (inGroup) DropdownMenuItem({ Text(stringResource(R.string.group_exit)) }, { menu = false; confirmExit = true })
                            else if (group != null) DropdownMenuItem({ Text(stringResource(R.string.group_delete)) }, { menu = false; confirmDelete = true })
                        } else {
                            DropdownMenuItem({ Text(stringResource(R.string.contact_info)) }, { menu = false; onContact() })
                            DropdownMenuItem({ Text(stringResource(R.string.clear_chat)) }, { menu = false; confirmClear = true })
                            DropdownMenuItem({ Text(stringResource(R.string.delete_chat)) }, { menu = false; confirmDelete = true })
                            if (isBlocked) DropdownMenuItem({ Text(stringResource(R.string.unblock_contact)) }, { menu = false; scope.launch { c.unblock(peerUserId) } })
                            else DropdownMenuItem({ Text(stringResource(R.string.block_contact)) }, { menu = false; confirmBlock = true })
                            if (canReport) DropdownMenuItem({ Text(stringResource(R.string.report_contact)) }, { menu = false; reportTo = admins })
                        }
                    }
                },
                colors = brandBarColors(),
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            // People who came with the group's link and wait for a yes: an admin sees it here, and decides on the group's page.
            if (groupAdmin && asking.isNotEmpty()) Text(pluralStringResource(R.plurals.join_requests_banner, asking.size, asking.size),
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).clickable(onClick = onContact).padding(horizontal = 16.dp, vertical = 10.dp),
                color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            NowPlayingBar(hideFor = peerUserId, onOpen = onOpenChat)
            if (isGroup && inGroup) GroupCallBanner(callBar, video = running?.video == true, people = ((running?.members ?: emptySet()) - selfId).map { people[it]?.displayName ?: unknown },
                onJoin = { groupCall(running?.video == true) }, onOpen = { CallActivity.show(context) })
            if (pins.isNotEmpty()) PinnedBar(pins, pinShown.coerceIn(0, pins.size - 1)) { m ->
                if (!show(m.id)) Toast.makeText(context, R.string.pinned_not_here, Toast.LENGTH_SHORT).show()
                pinShown = (pinShown.coerceIn(0, pins.size - 1) + 1) % pins.size   // the next tap leads to the pin before
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                (wallpaper as? Wallpaper.Photo)?.let { WallpaperPhoto(it.path) }
                LazyColumn(Modifier.fillMaxSize(), state = listState, reverseLayout = true,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(items, key = { it.key }) { item ->
                        when (item) {
                            is TimelineItem.Day -> Notice(when (item.date) {
                                LocalDate.now() -> stringResource(R.string.today)
                                LocalDate.now().minusDays(1) -> stringResource(R.string.yesterday)
                                else -> dateFmt.format(item.date)
                            })
                            is TimelineItem.Msg -> when (item.message.kind) {
                                MsgKind.GROUP_NOTE -> groupNoteText(context, item.message, selfId, ::nameOf)?.let { Notice(it) }
                                MsgKind.TEXT -> {
                                    val m = item.message
                                    val key = m.pickKey()
                                    val isPicked = key in picked
                                    val light by animateColorAsState(if (isPicked || flash == key) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent, label = "picked")
                                    Box(Modifier.fillMaxWidth().padding(top = if (key in runs.first) 6.dp else 0.dp).background(light).semantics { this.selected = isPicked }
                                        .padding(horizontal = 10.dp, vertical = 1.dp)) {
                                        SwipeToReply(enabled = canWrite && !m.deleted && picked.isEmpty(), onReply = { stopEditing(); replyKey = m.pickKey() }) {
                                            CompositionLocalProvider(LocalPicking provides picked.isNotEmpty()) { Bubble(m, selfId, ::nameOf,
                                                inGroupChat = isGroup,
                                                sender = m.senderUserId?.takeIf { isGroup && !m.outgoing && key in runs.first }?.let { id -> Sender(id, nameOf(id), people[id]?.avatarVersion ?: 0) },
                                                endsRun = key in runs.second,
                                                linksOpen = picked.isEmpty(),
                                                knows = { id -> people[id]?.removed == false },
                                                onShare = { a -> shareAction(m, a) }, canAnswer = canSend,
                                                onTap = { if (picked.isNotEmpty()) toggle(m) else tap(m) },
                                                onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); toggle(m) },
                                                onQuote = {
                                                    val q = m.replyTo
                                                    if (picked.isNotEmpty()) toggle(m)
                                                    else if (q != null && !show(q.id)) Toast.makeText(context, R.string.original_not_found, Toast.LENGTH_SHORT).show()
                                                },
                                                onReactions = { if (picked.isNotEmpty()) toggle(m) else reactionsOf = key }) }
                                        }
                                        // The one message that is picked can be reacted to at once, right where it is.
                                        if (isPicked && picked.size == 1 && actions.react && !askDelete && forwarding == null) {
                                            val lift = with(LocalDensity.current) { 58.dp.roundToPx() }
                                            val mine = m.reactions[selfId]
                                            Popup(alignment = if (m.outgoing) Alignment.TopEnd else Alignment.TopStart, offset = IntOffset(0, -lift),
                                                properties = PopupProperties(focusable = false)) {
                                                ReactionBar(mine,
                                                    onPick = { emoji -> unpick(); scope.launch { c.react(peerUserId, m.id, if (emoji == mine) "" else emoji) } },
                                                    onMore = { moreEmojiFor = m.id; unpick() })
                                            }
                                        }
                                    }
                                }
                                MsgKind.UNDECRYPTABLE -> Notice(stringResource(R.string.notice_undecryptable))
                                MsgKind.UNSUPPORTED -> Notice(stringResource(R.string.notice_unsupported))
                                MsgKind.CALL -> Box(Modifier.padding(horizontal = 10.dp)) {
                                    CallLine(item.message) { video ->
                                        if (isGroup) { if (inGroup && (group?.members?.size ?: 0) >= 2) groupCall(video) }
                                        else if (!removed) CallActivity.call(context, peerUserId, video)
                                    }
                                }
                                MsgKind.SECURITY_CODE_CHANGED -> Notice(stringResource(R.string.notice_security_changed, name))
                                MsgKind.PIN_NOTE -> Notice(pinNoteText(context, item.message, ::nameOf)) { show(item.message.body) }
                                MsgKind.CHANGE, MsgKind.CLEARED -> Unit   // never handed to the screen
                            }
                        }
                    }
                    // Not before the messages are there: the list would hold on to this line and open at the oldest message.
                    if (stored != null) item(key = "encrypted") { EncryptedNotice() }
                }
                // Far up in the chat: one tap leads back to the newest message.
                val farUp by remember { derivedStateOf { listState.firstVisibleItemIndex > 4 } }
                if (farUp) SmallFloatingActionButton(onClick = { scope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 10.dp),
                    containerColor = chatColors.field, contentColor = MaterialTheme.colorScheme.onSurfaceVariant, shape = CircleShape) {
                    Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.scroll_to_newest))
                }
            }
            if (isGroup && group == null) {
                // not known yet (still loading): neither the input bar nor a notice
            } else if (isGroup && !inGroup) {
                Text(stringResource(R.string.group_not_member), Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (removed) {
                Text(stringResource(R.string.contact_removed_notice, name), Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (isBlocked) {
                BlockedBar { scope.launch { c.unblock(peerUserId) } }
            } else if (!canWrite) {
                Text(stringResource(R.string.group_only_admins_send), Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val answered = replyTo
                val changed = editing
                // "@" and the beginning of a name, in a group: who is meant?
                val calling = if (isGroup && changed == null) app.familychat.core.text.mentionQuery(draft) else null
                if (calling != null) MentionPicker(app.familychat.core.text.mentionCandidates(calling, mentionable),
                    avatar = { id -> if (id == app.familychat.protocol.MENTION_ALL) GroupAvatar(groupId.orEmpty(), group?.photo, size = 32.dp) else Avatar(id, nameOf(id), people[id]?.avatarVersion ?: 0, size = 32.dp) },
                    onPick = { name -> draft = app.familychat.core.text.withMention(draft, name) })
                ScheduledBar(waiting) { showWaiting = true }
                Composer(peerUserId, draft,
                    onDraftChange = {
                        draft = it.take(16_000)
                        val now = System.currentTimeMillis()
                        if (it.isEmpty() || changed != null) { c.setTyping(peerUserId, false); lastTypingSent = 0 }
                        else if (now - lastTypingSent > 3_000) { c.setTyping(peerUserId, true); lastTypingSent = now }
                    },
                    onSend = {
                        val text = draft.trim()
                        if (changed != null) {
                            if (text.isNotEmpty()) {
                                leaveEdit()
                                if (text != changed.body) scope.launch { c.editMessage(peerUserId, changed.id, text) }
                            }
                        } else if (text.isNotEmpty()) {
                            val quote = answered?.quote(selfId)
                            val shown = preview?.takeIf { it.url == address }
                            replyKey = null; draft = ""; lastTypingSent = 0; noPreviewFor = null
                            c.setTyping(peerUserId, false)
                            scope.launch { c.sendText(peerUserId, text, quote, shown); listState.animateScrollToItem(0) }
                        }
                    },
                    takeCaption = { draft.trim().also { if (it.isNotEmpty()) { draft = ""; lastTypingSent = 0; c.setTyping(peerUserId, false) } } },
                    takeReply = { replyTo?.quote(selfId).also { replyKey = null } },
                    editing = changed != null,
                    onShare = { sharing = it },
                    // a message for later is plain words: not while one is being changed or answered
                    onLater = if (changed == null && answered == null) ({ scheduling = true }) else null,
                    above = run {
                        val link = preview?.takeIf { changed == null && it.url == address }
                        when {
                            changed != null -> ({ ReplyBar(title = "", text = changed.body, editing = true, onClose = { stopEditing() }) })
                            answered != null || link != null -> ({
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (answered != null) {
                                        val q = answered.quote(selfId)
                                        ReplyBar(title = nameOf(q.sender), text = quoteText(q), editing = false, onClose = { replyKey = null }, media = q.media)
                                    }
                                    if (link != null) LinkCard(link, onOutgoing = false, modifier = Modifier.fillMaxWidth(), onClick = {}, trailing = {
                                        IconButton({ noPreviewFor = link.url; preview = null }) { Icon(Icons.Filled.Close, stringResource(R.string.preview_remove)) }
                                    })
                                }
                            })
                            else -> null
                        }
                    })
            }
        }
    }

    // ---- what the bar's buttons ask
    if (askDelete && selected.isNotEmpty()) {
        fun done(list: List<ChatMessage>) {
            askDelete = false; unpick()
            if (list.any { it.id == replyTo?.id }) replyKey = null
            if (list.any { it.id == editing?.id }) stopEditing()
        }
        DeleteMessagesDialog(selected.size, forEveryone = actions.deleteForEveryone,
            onForEveryone = { val list = selected; done(list); scope.launch { c.deleteForEveryone(peerUserId, list) } },
            onForMe = { val list = selected; done(list); scope.launch { c.deleteForMe(peerUserId, list) } },
            onDismiss = { askDelete = false })
    }
    forwarding?.let { list ->
        ForwardDialog(onDismiss = { forwarding = null }) { targets ->
            forwarding = null; unpick()
            c.forward(list, targets)
            // as in WhatsApp: passed on to one chat, that chat opens
            targets.singleOrNull()?.takeIf { it != peerUserId }?.let(onOpenChat)
        }
    }
    fun sendShare(share: Share) {
        val quote = replyTo?.quote(selfId)
        replyKey = null
        scope.launch { c.sendShare(peerUserId, share, quote); listState.animateScrollToItem(0) }
    }
    var pickedCard by remember { mutableStateOf<ContactCard?>(null) }
    val addressBook = rememberLauncherForActivityResult(PickPhone()) { uri ->
        if (uri != null) { pickedCard = pickedContact(context, uri); if (pickedCard == null) Toast.makeText(context, R.string.contact_unreadable, Toast.LENGTH_LONG).show() }
    }
    pickedCard?.let { card -> ContactConfirmDialog(card, onDismiss = { pickedCard = null }) { pickedCard = null; sendShare(Share(contact = it)) } }
    // the place of a message on a map of its own; looked up each time, so that a live place moves there too
    mapOf?.let { key ->
        val m = messages.firstOrNull { it.pickKey() == key && it.share?.location != null && !it.deleted }
        if (m == null) mapOf = null
        else MapViewerDialog(m, m.share?.location?.name?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.location_title), onDismiss = { mapOf = null },
            onStop = if (m.outgoing) ({ scope.launch { c.stopLive(peerUserId, m.id) } }) else null)
    }
    when (sharing) {
        SHARE_LOCATION -> LocationPickerDialog(onDismiss = { sharing = null }) { sharing = null; sendShare(Share(location = it)) }
        SHARE_POLL -> PollEditorDialog(onDismiss = { sharing = null }) { sharing = null; sendShare(Share(poll = it)) }
        SHARE_EVENT -> EventEditorDialog(onDismiss = { sharing = null }) { sharing = null; sendShare(Share(event = it)) }
        SHARE_CONTACT -> ContactSourceDialog(
            remember(people, peerUserId) { people.values.filter { !it.removed && it.userId != selfId && it.userId != peerUserId }.sortedBy { it.displayName.lowercase() } },
            onDismiss = { sharing = null },
            onAddressBook = {
                sharing = null
                try { addressBook.launch(Unit) } catch (e: android.content.ActivityNotFoundException) { Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_LONG).show() }
            },
            onMember = { sharing = null; sendShare(Share(contact = ContactCard(it.displayName, userId = it.userId))) })
    }
    votesOf?.let { key ->
        val m = messages.firstOrNull { it.kind == MsgKind.TEXT && it.pickKey() == key }
        val poll = m?.share?.poll
        if (m == null || poll == null) votesOf = null else VotesDialog(poll, m.answers, ::nameOf) { votesOf = null }
    }
    guestsOf?.let { key ->
        val m = messages.firstOrNull { it.kind == MsgKind.TEXT && it.pickKey() == key }
        if (m?.share?.event == null) guestsOf = null else GuestsDialog(m.answers, ::nameOf) { guestsOf = null }
    }
    cancelling?.let { id ->
        AlertDialog(onDismissRequest = { cancelling = null }, title = { Text(stringResource(R.string.event_cancel_title)) }, text = { Text(stringResource(R.string.event_cancel_body)) },
            confirmButton = { TextButton({ cancelling = null; scope.launch { c.cancelEvent(peerUserId, id) } }) { Text(stringResource(R.string.event_cancel)) } },
            dismissButton = { TextButton({ cancelling = null }) { Text(stringResource(R.string.event_cancel_keep)) } })
    }
    reactionsOf?.let { key ->
        val m = messages.firstOrNull { it.kind == MsgKind.TEXT && it.pickKey() == key }
        if (m == null || m.reactions.isEmpty()) reactionsOf = null
        else ReactionsSheet(m.reactions, selfId, ::nameOf, { people[it]?.avatarVersion ?: 0 },
            onRemoveMine = { reactionsOf = null; scope.launch { c.react(peerUserId, m.id, "") } }, onDismiss = { reactionsOf = null })
    }
    moreEmojiFor?.let { id ->
        EmojiSheet(onPick = { emoji -> moreEmojiFor = null; scope.launch { c.react(peerUserId, id, emoji) } }, onDismiss = { moreEmojiFor = null })
    }
    if (confirmExit && groupId != null) {
        AlertDialog(onDismissRequest = { confirmExit = false },
            text = { Text(stringResource(R.string.group_exit_confirm, name)) },
            confirmButton = {
                TextButton({
                    confirmExit = false
                    scope.launch { try { c.leaveGroup(groupId) } catch (e: IllegalStateException) { } catch (e: IllegalArgumentException) { } }
                }) { Text(stringResource(R.string.group_exit_action)) }
            },
            dismissButton = { TextButton({ confirmExit = false }) { Text(stringResource(R.string.cancel)) } })
    }
    pinning?.let { m ->
        PinDialog(replaces = pins.size >= MAX_PINS && pins.none { it.id == m.id }, onDismiss = { pinning = null }) { lasts ->
            pinning = null
            scope.launch { c.pin(peerUserId, m.id, System.currentTimeMillis() + lasts) }
        }
    }
    val resources = LocalResources.current
    if (scheduling) ScheduleDialog(onDismiss = { scheduling = false }) { at ->
        scheduling = false
        val text = draft.trim()
        if (text.isNotEmpty()) {
            draft = ""; lastTypingSent = 0
            c.setTyping(peerUserId, false)
            scope.launch { c.schedule(peerUserId, text, at) }
            Toast.makeText(context, resources.getString(R.string.schedule_done, scheduleText(at)), Toast.LENGTH_SHORT).show()
        }
    }
    if (showWaiting) {
        if (waiting.isEmpty()) showWaiting = false
        else ScheduledListDialog(waiting, onDismiss = { showWaiting = false },
            onSendNow = { id -> scope.launch { c.sendScheduledNow(id) } },
            onMove = { id, at -> scope.launch { c.scheduled.move(id, at) } },
            onDelete = { id -> scope.launch { c.scheduled.remove(id) } })
    }
    if (confirmBlock) BlockDialog(name, onDismiss = { confirmBlock = false }) { confirmBlock = false; scope.launch { c.block(peerUserId) } }
    reportTo?.let { to ->
        ReportDialog(name, to.joinToString(), onDismiss = { reportTo = null }) { alsoBlock ->
            reportTo = null
            val resources = context.resources
            scope.launch {
                val sent = c.report(peerUserId, reportText(resources, name, c.messagesToReport(peerUserId)), alsoBlock)
                Toast.makeText(context, if (sent) R.string.report_sent else R.string.report_failed, Toast.LENGTH_LONG).show()
                if (sent && alsoBlock) onBack()
            }
        }
    }
    if (confirmClear) ClearChatDialog(onDismiss = { confirmClear = false }) { alsoStarred ->
        confirmClear = false; picked = emptySet()
        scope.launch { c.clearChat(peerUserId, keepStarred = !alsoStarred) }
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            text = { Text(if (isGroup) stringResource(R.string.group_delete_confirm, name) else stringResource(R.string.delete_chat_confirm)) },
            confirmButton = { TextButton({ confirmDelete = false; editKey = null; parked = ""; draft = ""; scope.launch { c.deleteChat(peerUserId) }; onBack() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

/** A date line or a note in the middle of the chat. */
@Composable
private fun Notice(text: String, onClick: (() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Surface(color = FamilyChatTheme.chatColors.notice, shape = RoundedCornerShape(10.dp), shadowElevation = 1.dp,
            modifier = if (onClick != null) Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick) else Modifier) {
            Text(text, Modifier.padding(horizontal = 12.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

/** At the very top of every chat: what this app is for. */
@Composable
private fun EncryptedNotice() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Lock, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chat_encrypted_notice), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}

/** This person's own photo behind the messages, toned down so that the bubbles and the notes on it stay readable. */
@Composable
private fun WallpaperPhoto(path: String) {
    val c = container()
    var picture by remember(path) { mutableStateOf(c.cachedWallpaper(path)) }
    LaunchedEffect(path) { if (picture == null) picture = c.wallpaper(path) }
    val dark = FamilyChatTheme.chatColors.chatBackground.luminance() < 0.5f
    picture?.let {
        Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            colorFilter = ColorFilter.tint(if (dark) Color.Black.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.2f), BlendMode.SrcAtop))
    }
}

/** Asks before a chat is emptied, and whether starred messages go too (they stay unless that is ticked). */
@Composable
internal fun ClearChatDialog(onDismiss: () -> Unit, onClear: (alsoStarred: Boolean) -> Unit) {
    var alsoStarred by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.clear_chat)) },
        text = {
            Column {
                Text(stringResource(R.string.clear_chat_body))
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(alsoStarred, role = Role.Checkbox) { alsoStarred = it }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(alsoStarred, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.clear_chat_starred))
                }
            }
        },
        confirmButton = { TextButton({ onClear(alsoStarred) }) { Text(stringResource(R.string.clear_chat_action)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } })
}
