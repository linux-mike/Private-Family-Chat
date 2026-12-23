@file:OptIn(ExperimentalFoundationApi::class)

package app.familychat.android.ui.chat

import androidx.compose.material.icons.filled.PushPin
import app.familychat.core.msg.pinned
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import app.familychat.android.ui.common.container
import app.familychat.core.msg.shownPreview
import app.familychat.protocol.LinkPreview
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import app.familychat.android.ui.theme.LocalChatFontScale
import app.familychat.core.text.styled
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.familychat.android.R
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.groups.senderColor
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.core.msg.MsgStatus
import app.familychat.core.msg.shownAt
import app.familychat.protocol.AttachmentKind
import app.familychat.protocol.Quote
import kotlinx.coroutines.launch
import java.text.BreakIterator
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Who wrote a message in a group chat, shown with the first message of a run. */
internal class Sender(val userId: String, val name: String, val avatarVersion: Int)

/** Reactions as the pill under a message shows them: each emoji with how many people chose it, most used first. */
fun reactionChips(reactions: Map<String, String>): List<Pair<String, Int>> =
    reactions.values.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }

/** What can be done with the messages that are picked in a chat. */
data class SelectionActions(
    val reply: Boolean, val react: Boolean, val copy: Boolean, val forward: Boolean, val star: Boolean, val unstar: Boolean,
    val edit: Boolean, val deleteForEveryone: Boolean, val save: Boolean,
    /** "Message info": how far one's own message got. */
    val info: Boolean = false,
    /** Pin the one picked message to the top of the chat for everyone, or take its pin off. */
    val pin: Boolean = false, val unpin: Boolean = false,
    /** Several are picked and at least one carries a file that is on this phone: those can be saved in one go. */
    val saveAll: Boolean = false,
)

/**
 * [canSend]: this phone can still write to the chat (the person was not removed, it is still in the group).
 * A deleted message can only be taken off this phone; a file that is not here yet cannot be passed on.
 */
fun selectionActions(selected: List<ChatMessage>, now: Long, editWindowMs: Long, deleteWindowMs: Long, canSend: Boolean,
                     /** This person is an admin of the group the messages are in: they may take back what others wrote too. */
                     admin: Boolean = false,
                     /** False in a group where only admins write, for everybody else: no answer, no change of one's words. */
                     canWrite: Boolean = true): SelectionActions {
    val live = selected.isNotEmpty() && selected.none { it.deleted }
    val one = selected.singleOrNull()?.takeIf { !it.deleted }
    return SelectionActions(
        reply = canSend && canWrite && one != null,
        react = canSend && one != null,
        copy = live && selected.any { it.body.isNotEmpty() },
        // a poll and an event belong to the chat they were made in, with its votes and answers
        forward = live && selected.all { it.attachment == null || it.filePath() != null } && selected.none { it.share?.poll != null || it.share?.event != null },
        star = live && selected.any { !it.starred },
        unstar = live && selected.all { it.starred },
        edit = canSend && canWrite && one != null && one.outgoing && one.attachment?.kind != AttachmentKind.VOICE && one.share == null && now - one.sentAt <= editWindowMs,
        deleteForEveryone = canSend && live && selected.all { (it.outgoing || admin) && now - it.sentAt <= deleteWindowMs },
        save = one?.filePath() != null,
        info = one != null && one.outgoing,
        pin = canSend && one != null && !one.pinned(now),
        unpin = canSend && one != null && one.pinned(now),
        saveAll = live && selected.size > 1 && selected.any { it.filePath() != null },
    )
}

/** One to three emoji and nothing else: shown large, as people expect of a lone heart. */
internal fun isBigEmoji(text: String): Boolean {
    if (text.isEmpty() || text.length > 36) return false
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val emoji = cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2190..0x21FF || cp in 0x2B00..0x2BFF || cp in 0xE0020..0xE007F ||
            cp == 0x200D || cp == 0xFE0F || cp == 0x20E3 || cp == 0x00A9 || cp == 0x00AE || cp == 0x203C || cp == 0x2049 || cp == 0x3030 || cp == 0x303D
        if (!emoji) return false
        i += Character.charCount(cp)
    }
    val it = BreakIterator.getCharacterInstance().apply { setText(text) }
    var count = 0
    while (it.next() != BreakIterator.DONE) count++
    return count in 1..3
}

/**
 * One message of a chat. [sender] is given for the first message of someone's run in a group chat; [endsRun] for the
 * last of a run, which carries the small corner. Taps on the quoted message and on the reactions have their own targets.
 */
@Composable
internal fun Bubble(
    m: ChatMessage, selfId: String, nameOf: (String) -> String,
    inGroupChat: Boolean = false, sender: Sender? = null, endsRun: Boolean = true,
    onTap: () -> Unit, onLongPress: () -> Unit, onQuote: () -> Unit, onReactions: () -> Unit,
    /** A tap on a web address opens it. Off while messages are being picked: then a tap picks, wherever it lands. */
    linksOpen: Boolean = true,
    /** Whether someone is a member this person can write to (for a contact card). */
    knows: (String) -> Boolean = { false },
    /** What the person does with a poll, an event or a contact card; null where nothing can be done with it. */
    onShare: ((ShareAction) -> Unit)? = null,
    /** Whether this person can still write in the chat: if not, a poll or an event is shown but takes no answer. */
    canAnswer: Boolean = true,
) {
    val colors = FamilyChatTheme.chatColors
    // The address under the finger, noted when it comes down: the bubble's own tap then opens it. The words take no
    // touches for themselves, so a long press on an address still picks the message.
    val touched = remember { arrayOfNulls<String>(1) }
    val opener = LocalUriHandler.current
    val ownLink = LocalOwnLinks.current
    val failed = m.outgoing && m.status == MsgStatus.FAILED && !m.deleted
    val att = m.attachment
    val picture = att != null && (att.kind == AttachmentKind.IMAGE || att.kind == AttachmentKind.VIDEO)
    val bg = when { failed -> MaterialTheme.colorScheme.error; m.outgoing -> colors.outgoingBubble; else -> colors.incomingBubble }
    val fg = when { failed -> MaterialTheme.colorScheme.onError; m.outgoing -> colors.onOutgoingBubble; else -> colors.onIncomingBubble }
    val quiet = when { failed -> fg; m.outgoing -> colors.tick; else -> MaterialTheme.colorScheme.onSurfaceVariant }
    val round = 18.dp
    val tail = if (endsRun) 4.dp else round
    val shape = if (m.outgoing) RoundedCornerShape(round, round, tail, round) else RoundedCornerShape(round, round, round, tail)
    val widest = (LocalConfiguration.current.screenWidthDp * 0.8f).dp.coerceIn(220.dp, 360.dp)
    val chips = remember(m.reactions) { reactionChips(m.reactions) }
    val side = if (picture) 4.dp else 10.dp

    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.outgoing) Arrangement.End else Arrangement.Start) {
        if (inGroupChat && !m.outgoing) {
            // the writer's picture beside the first message of their run; the rest line up under it
            if (sender != null) Avatar(sender.userId, sender.name, sender.avatarVersion, size = 28.dp) else Spacer(Modifier.width(28.dp))
            Spacer(Modifier.width(6.dp))
        }
        Column(horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start) {
            Column(
                Modifier.widthIn(max = widest).width(IntrinsicSize.Max)
                    .shadow(1.dp, shape).clip(shape).background(bg)
                    .combinedClickable(onClick = {
                        val url = touched[0].also { touched[0] = null }
                        if (url != null && linksOpen) { if (!ownLink(url)) try { opener.openUri(url) } catch (e: Exception) { /* nothing on this phone opens it */ } } else onTap()
                    }, onLongClick = { touched[0] = null; onLongPress() })
                    .padding(horizontal = side, vertical = if (picture) 4.dp else 6.dp),
            ) {
                val inset = if (picture) Modifier.padding(horizontal = 6.dp) else Modifier
                if (sender != null) Text(sender.name, color = senderColor(sender.userId), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = inset.padding(bottom = 2.dp))
                val passedOn = m.sharedBy
                if (passedOn != null && !m.deleted) Text(stringResource(R.string.shared_by, nameOf(passedOn)), inset.padding(bottom = 2.dp),
                    color = quiet, style = MaterialTheme.typography.labelSmall, fontStyle = FontStyle.Italic)
                if (m.forwarded && !m.deleted) Row(inset.padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.Forward, null, Modifier.size(14.dp), tint = quiet)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.forwarded), color = quiet, style = MaterialTheme.typography.labelMedium, fontStyle = FontStyle.Italic)
                }
                val quote = m.replyTo
                if (quote != null && !m.deleted) {
                    QuoteBlock(quote, m.outgoing && !failed, if (quote.story) nameOf(quote.sender) + " · " + stringResource(R.string.story_quote) else nameOf(quote.sender), onQuote, Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp))
                }
                if (att != null && !m.deleted) AttachmentBody(m, fg, Modifier.padding(bottom = if (m.body.isEmpty()) 0.dp else 4.dp))
                val link = remember(m.body, m.preview, m.deleted) { m.shownPreview() }
                if (link != null) LinkCard(link, m.outgoing && !failed, Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
                    onClick = { if (linksOpen) { if (!ownLink(link.url)) try { opener.openUri(link.url) } catch (e: Exception) { /* nothing on this phone opens it */ } } else onTap() },
                    onLongClick = onLongPress)

                // A poll, an event or a contact card is drawn as what it is. Its words say the same for other apps.
                val share = m.share?.takeIf { !m.deleted && drawn(it) }
                if (share != null) ShareBody(m, selfId, nameOf, fg, quiet, knows, onShare?.takeIf { linksOpen }, canAnswer, onLongPress, Modifier.padding(top = 2.dp))
                // the people the words call by name, as they are named on this phone
                val everyone = stringResource(R.string.mention_all)
                val ownName = LocalOwnName.current
                // (worked out each time: a name that is only known later must show then)
                val called = if (m.mentions.isEmpty()) emptyList() else mentionNames(m.mentions, selfId, ownName, everyone, nameOf)
                val meta: @Composable () -> Unit = { Meta(m, quiet, if (failed) (if (att?.failure != null) failureText(att) else stringResource(R.string.status_failed)) else null) }
                when {
                    m.deleted -> TextWithMeta(inset, meta) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Block, null, Modifier.size(16.dp), tint = quiet)
                            Spacer(Modifier.width(6.dp))
                            Text(when (val by = m.deletedBy) {
                                    null -> stringResource(if (m.outgoing) R.string.deleted_by_you else R.string.deleted_message)
                                    selfId -> stringResource(R.string.deleted_as_admin)
                                    else -> stringResource(R.string.deleted_by_admin, nameOf(by))
                                }, color = quiet,
                                style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic)
                        }
                    }
                    share != null -> Box(inset.align(Alignment.End).padding(top = 2.dp)) { meta() }
                    m.body.isNotEmpty() -> {
                        val big = att == null && quote == null && remember(m.body) { isBigEmoji(m.body) }
                        FlowingText(m.body, fg, big, inset, meta, called) { touched[0] = it }
                    }
                    else -> Box(inset.align(Alignment.End).padding(top = 2.dp)) { meta() }
                }
            }
            if (chips.isNotEmpty() && !m.deleted) ReactionPill(chips, m.reactions.size, onReactions)
        }
    }
}

/** Star, "Edited", the time and — for one's own messages — how far it got. */
@Composable
private fun Meta(m: ChatMessage, color: Color, failure: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (m.pinned(System.currentTimeMillis())) { Icon(Icons.Filled.PushPin, stringResource(R.string.pinned), Modifier.size(12.dp), tint = color); Spacer(Modifier.width(3.dp)) }
        if (m.starred && !m.deleted) { Icon(Icons.Filled.Star, stringResource(R.string.starred), Modifier.size(12.dp), tint = color); Spacer(Modifier.width(3.dp)) }
        if (m.editedAt != null && !m.deleted) { Text(stringResource(R.string.edited), color = color, style = MaterialTheme.typography.labelSmall); Spacer(Modifier.width(4.dp)) }
        Text(failure ?: formatTime(m.shownAt()), color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        if (m.outgoing && !m.deleted) { Spacer(Modifier.width(4.dp)); StatusTick(m.status, onBubble = true, Modifier.size(16.dp)) }
    }
}

/** The message's words with the time flowing after them: beside the last line when there is room, under it otherwise. */
@Composable
private fun FlowingText(text: String, color: Color, big: Boolean, modifier: Modifier, meta: @Composable () -> Unit, mentions: List<String> = emptyList(),
                        onTouch: (url: String?) -> Unit = {}) {
    val result = remember { arrayOfNulls<TextLayoutResult>(1) }
    val scale = LocalChatFontScale.current
    val base = MaterialTheme.typography.bodyLarge
    val style = if (big) base.copy(fontSize = 34.sp * scale, lineHeight = 42.sp * scale) else base.copy(fontSize = base.fontSize * scale, lineHeight = base.lineHeight * scale)
    val code = color.copy(alpha = 0.12f)
    // a web address is written in the words' own colour, underlined: readable on every bubble
    val words = remember(text, color, big, mentions) { if (big) AnnotatedString(text) else richText(text, linkColor = color, codeBackground = code, mentions = mentions) }
    val watch = Modifier.pointerInput(Unit) {
        awaitEachGesture { onTouch(result[0]?.urlAt(awaitFirstDown(requireUnconsumed = false).position)) }   // looks only: nothing is consumed
    }
    Layout(content = { Text(words, watch, color = color, style = style, onTextLayout = { result[0] = it }); meta() }, modifier = modifier,
        measurePolicy = remember { FlowPolicy { result[0] } })
}

/** The same flow for something that is not plain text (the note of a deleted message). */
@Composable
private fun TextWithMeta(modifier: Modifier, meta: @Composable () -> Unit, content: @Composable () -> Unit) {
    Layout(content = { content(); meta() }, modifier = modifier, measurePolicy = remember { FlowPolicy { null } })
}

private class FlowPolicy(private val lastLayout: () -> TextLayoutResult?) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val meta = measurables[1].measure(loose)
        val text = measurables[0].measure(loose)
        val gap = 10.dp.roundToPx()
        val r = lastLayout()?.takeIf { it.lineCount > 0 }
        val last = r?.lineCount?.minus(1)
        val rtl = r != null && last != null && r.getParagraphDirection(r.getLineStart(last)) == ResolvedTextDirection.Rtl
        val lastWidth = if (r != null && last != null) ceil(r.getLineRight(last)).toInt() else text.width
        val beside = !rtl && lastWidth + gap + meta.width <= constraints.maxWidth
        val w = (if (beside) max(text.width, lastWidth + gap + meta.width) else max(text.width, meta.width)).coerceIn(constraints.minWidth, max(constraints.minWidth, constraints.maxWidth))
        val h = if (beside) max(text.height, meta.height) else text.height + 2.dp.roundToPx() + meta.height
        return layout(w, h) {
            text.placeRelative(0, 0)
            meta.placeRelative(w - meta.width, h - meta.height)
        }
    }
    // Asked how wide it would like to be: the words on one line with the time beside them.
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        measurables[0].maxIntrinsicWidth(height) + 10.dp.roundToPx() + measurables[1].maxIntrinsicWidth(height)
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        max(measurables[0].minIntrinsicWidth(height), measurables[1].minIntrinsicWidth(height))
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        measurables[0].minIntrinsicHeight(width) + measurables[1].minIntrinsicHeight(width)
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        measurables[0].maxIntrinsicHeight(width) + measurables[1].maxIntrinsicHeight(width)
}

/** What a quote says when the quoted message had no words: the kind of file it was. */
@Composable
internal fun quoteText(q: Quote): String = q.text.ifEmpty {
    when (q.media) {
        AttachmentKind.IMAGE.name -> stringResource(R.string.kind_photo)
        AttachmentKind.VIDEO.name -> stringResource(R.string.kind_video)
        AttachmentKind.VOICE.name -> stringResource(R.string.kind_voice)
        null -> ""
        else -> stringResource(R.string.kind_file)
    }
}

@Composable
private fun mediaIcon(media: String?) = when (media) {
    null -> null
    AttachmentKind.IMAGE.name -> Icons.Filled.PhotoCamera
    AttachmentKind.VIDEO.name -> Icons.Filled.Videocam
    AttachmentKind.VOICE.name -> Icons.Filled.Mic
    else -> Icons.Filled.Description
}

/** The message a reply answers, inside the reply's bubble. A tap leads to the original. */
@Composable
private fun QuoteBlock(q: Quote, onOutgoing: Boolean, name: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = FamilyChatTheme.chatColors
    val accent = if (onOutgoing) colors.quoteAccentOnOutgoing else MaterialTheme.colorScheme.primary
    val words = if (onOutgoing) colors.onOutgoingBubble else MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.height(IntrinsicSize.Min).clip(RoundedCornerShape(10.dp)).background(if (onOutgoing) colors.quoteOnOutgoing else colors.quoteOnIncoming)
        .clickable(role = Role.Button, onClick = onClick)) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(accent))
        Column(Modifier.padding(start = 8.dp, end = 10.dp, top = 5.dp, bottom = 6.dp)) {
            Text(name, color = accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                mediaIcon(q.media)?.let { Icon(it, null, Modifier.size(14.dp), tint = words); Spacer(Modifier.width(4.dp)) }
                Text(styled(quoteText(q)).text, color = words, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * What the web address in a message leads to, as its sender's phone found it: a small picture, the page's title, a
 * line of what it says, and the site. Nothing is fetched to show it.
 */
@Composable
fun LinkCard(p: LinkPreview, onOutgoing: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val colors = FamilyChatTheme.chatColors
    val words = if (onOutgoing) colors.onOutgoingBubble else MaterialTheme.colorScheme.onSurface
    val quiet = if (onOutgoing) colors.onOutgoingBubble.copy(alpha = 0.75f) else MaterialTheme.colorScheme.onSurfaceVariant
    val c = container()
    val picture = remember(p.image) { p.image?.let { c.preview(it) } }
    Row(modifier.height(IntrinsicSize.Min).clip(RoundedCornerShape(10.dp)).background(if (onOutgoing) colors.quoteOnOutgoing else colors.quoteOnIncoming)
        .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick), verticalAlignment = Alignment.CenterVertically) {
        if (picture != null) Image(picture, null, Modifier.size(64.dp), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 7.dp)) {
            Text(p.title, color = words, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (p.description.isNotBlank()) Text(p.description, color = quiet, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(previewHost(p.url), color = quiet, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

/** The reactions to a message, tucked under its lower edge. A tap shows who reacted. */
@Composable
private fun ReactionPill(chips: List<Pair<String, Int>>, total: Int, onClick: () -> Unit) {
    val colors = FamilyChatTheme.chatColors
    val label = pluralStringResource(R.plurals.reactions_count, total, total)
    Row(
        Modifier.padding(horizontal = 8.dp).offset(y = (-5).dp).shadow(1.dp, CircleShape).clip(CircleShape).background(colors.reactionChip)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }.padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.take(3).forEach { (emoji, _) -> Text(emoji, fontSize = 15.sp) }
        if (total > 1) { Spacer(Modifier.width(4.dp)); Text(total.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/**
 * Lets what is inside be pulled to the right to answer it, as in WhatsApp: an arrow appears behind it, a short buzz
 * says "far enough", and letting go there calls [onReply]. It always springs back.
 */
@Composable
fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, content: @Composable () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val reply by rememberUpdatedState(onReply)
    val far = with(LocalDensity.current) { 56.dp.toPx() }
    val most = with(LocalDensity.current) { 88.dp.toPx() }
    var pulled by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableStateOf(false) }
    fun settle() { armed = false; scope.launch { animate(pulled, 0f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { v, _ -> pulled = v } } }
    Box(
        Modifier.fillMaxWidth().then(if (!enabled) Modifier else Modifier.pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragEnd = { if (armed) reply(); settle() },
                onDragCancel = { settle() },
            ) { change, amount ->
                val next = (pulled + amount * 0.7f).coerceIn(0f, most)
                if (next != pulled) change.consume()
                pulled = next
                val now = next >= far
                if (now && !armed) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                armed = now
            }
        }),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (pulled > 0f) {
            val shown = (pulled / far).coerceIn(0f, 1f)
            Box(Modifier.padding(start = 6.dp).size(32.dp).graphicsLayer { alpha = shown; scaleX = 0.6f + 0.4f * shown; scaleY = 0.6f + 0.4f * shown }
                .clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.Reply, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box(Modifier.offset { IntOffset(pulled.roundToInt(), 0) }) { content() }
    }
}

/** Above the writing field: the message that is being answered, or the one that is being edited. */
@Composable
fun ReplyBar(title: String, text: String, editing: Boolean, onClose: () -> Unit, modifier: Modifier = Modifier, media: String? = null) {
    val colors = FamilyChatTheme.chatColors
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(14.dp)).background(colors.quoteOnIncoming), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 6.dp, bottom = 7.dp)) {
            Text(if (editing) stringResource(R.string.editing_message) else title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                mediaIcon(media)?.let { Icon(it, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(4.dp)) }
                Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.cancel), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Where a preview leads, as its address says it: what a page calls itself is not shown in this place, since any page can call itself anything. */
internal fun previewHost(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').removePrefix("www.")
