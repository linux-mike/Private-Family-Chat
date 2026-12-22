package app.familychat.android.ui.groups

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Group
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.familychat.android.R
import app.familychat.android.data.ContactEntity
import app.familychat.android.ui.common.Avatar
import app.familychat.android.ui.common.avatarColor
import app.familychat.android.ui.common.container
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.msg.ChatMessage
import app.familychat.protocol.Content
import app.familychat.protocol.GroupAction
import app.familychat.protocol.contentFromJson

/** Side and quality of a group's picture: small enough to travel inside every change of the group. */
const val GROUP_PHOTO_SIDE = 256
const val GROUP_PHOTO_QUALITY = 80

/** Colours for the names above messages in a group chat; each readable on the incoming bubble (4.5:1 or better). */
val senderColorsLight = listOf(0xFF1E4FD8, 0xFF8B5000, 0xFF00695C, 0xFF6A1B9A, 0xFFAD1457, 0xFF37474F, 0xFF1F6B2A, 0xFF4527A0).map { Color(it) }
val senderColorsDark = listOf(0xFF9DB4FF, 0xFFFFB870, 0xFF6FD8C8, 0xFFD6A4F5, 0xFFFF9EC4, 0xFFB7C6CE, 0xFF9BD79F, 0xFFBBA8FF).map { Color(it) }

/** The colour of a person's name in group chats: always the same for the same person. */
@Composable
fun senderColor(userId: String): Color {
    val list = if (FamilyChatTheme.chatColors.incomingBubble.luminance() < 0.5f) senderColorsDark else senderColorsLight
    return list[(userId.hashCode() and 0x7FFFFFFF) % list.size]
}

/** The group's picture, or a group symbol on the group's own colour. */
@Composable
fun GroupAvatar(groupId: String, photo: String?, size: Dp = 48.dp, modifier: Modifier = Modifier) {
    val c = container()
    val picture = remember(photo) { photo?.let { c.preview(it) } }
    Box(modifier.size(size).clip(CircleShape).background(avatarColor(groupId)).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (picture != null) Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        else Icon(Icons.Filled.Group, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.58f))
    }
}

/**
 * The line a change of a group shows as in its chat, or null when it is not shown to this person: as in WhatsApp,
 * only the person concerned is told about becoming or no longer being an admin.
 */
fun groupNoteText(context: Context, note: ChatMessage, selfId: String, nameOf: (String) -> String): String? {
    val u = try { contentFromJson(note.body) as? Content.GroupUpdate } catch (e: IllegalArgumentException) { null } ?: return null
    val actorId = if (note.outgoing) selfId else note.senderUserId ?: return null
    val byMe = actorId == selfId
    val actor = nameOf(actorId)
    val aboutMe = selfId in u.subjects
    val others = u.subjects.filter { it != selfId }.joinToString(", ") { nameOf(it) }
    fun s(id: Int, vararg args: Any) = context.getString(id, *args)
    if (u.kind == Content.GroupUpdate.RULES) return if (byMe) s(R.string.note_rules_you) else s(R.string.note_rules, actor)
    if (u.kind == Content.GroupUpdate.LINK) return if (byMe) s(R.string.note_link_you) else s(R.string.note_link, actor)
    // Whose phone let them in does not matter: they came by themselves.
    if (u.kind == Content.GroupUpdate.JOINED) return if (aboutMe && !byMe) s(R.string.note_joined_me) else s(R.string.note_joined, others)
    return when (u.action) {
        GroupAction.CREATED -> if (byMe) s(R.string.note_created_you, u.name) else s(R.string.note_created, actor, u.name)
        GroupAction.RENAMED -> if (byMe) s(R.string.note_renamed_you, u.name) else s(R.string.note_renamed, actor, u.name)
        GroupAction.DESCRIPTION -> if (byMe) s(R.string.note_description_you) else s(R.string.note_description, actor)
        GroupAction.PHOTO -> if (byMe) s(R.string.note_photo_you) else s(R.string.note_photo, actor)
        GroupAction.ADDED -> when { byMe -> s(R.string.note_added_you, others); aboutMe -> s(R.string.note_added_me, actor); else -> s(R.string.note_added, actor, others) }
        GroupAction.REMOVED -> when { byMe -> s(R.string.note_removed_you, others); aboutMe -> s(R.string.note_removed_me, actor); else -> s(R.string.note_removed, actor, others) }
        GroupAction.LEFT -> if (byMe) s(R.string.note_left_you) else s(R.string.note_left, actor)
        GroupAction.PROMOTED -> if (aboutMe && !byMe) s(R.string.note_promoted_me) else null
        GroupAction.DEMOTED -> if (aboutMe && !byMe) s(R.string.note_demoted_me) else null
    }
}

/** A row of the people list used when picking members: tap to select or unselect. */
@Composable
fun PickRow(contact: ContactEntity, picked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox, onClick = onToggle).semantics { selected = picked }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box {
            Avatar(contact.userId, contact.displayName, contact.avatarVersion)
            if (picked) Icon(Icons.Filled.CheckCircle, stringResource(R.string.selected), tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.align(Alignment.BottomEnd).size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(contact.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (contact.about.isNotBlank()) Text(contact.about, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
