package app.familychat.core.msg

import app.familychat.protocol.Content
import app.familychat.protocol.MAX_GROUP_NAME
import app.familychat.protocol.contentFromJson
import app.familychat.protocol.toJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

/** How many of a group's admins an invitation names: each of them is asked, the first phone to see it answers. */
const val MAX_INVITE_ADMINS = 5

/**
 * What a group's invitation link carries: the group, the secret that opens it ([token]), its name to show before
 * joining, and whom to ask ([admins]). The server knows nothing of groups, so everything is in the link itself —
 * in the part after "#", which a browser does not send anywhere.
 */
data class GroupInvite(val groupId: String, val token: String, val name: String, val admins: List<String>) {
    /** The part after "#": letters, digits, "-" and "_". */
    fun encode(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(buildJsonObject {
        put("g", JsonPrimitive(groupId)); put("t", JsonPrimitive(token)); put("n", JsonPrimitive(name)); put("a", JsonArray(admins.map(::JsonPrimitive)))
    }.toString().toByteArray())

    /** The link to pass on, on the server at [serverUrl]. */
    fun link(serverUrl: String): String = serverUrl.trimEnd('/') + "/g/#" + encode()
}

private val ID = Regex("[0-9a-fA-F-]{36}")
private val TOKEN = Regex("[A-Za-z0-9_-]{16,64}")

/**
 * Reads an invitation from its link — the web address (".../g/#code") or the app's own ("familychat://group/code") —
 * or from the code alone. Null: this is none.
 */
fun decodeGroupInvite(text: String): GroupInvite? {
    val code = text.trim().substringAfterLast('#').substringAfterLast('/')
    if (code.isEmpty() || code.length > 4000) return null
    return try {
        val o = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(code))).jsonObject
        val invite = GroupInvite(o.getValue("g").jsonPrimitive.content, o.getValue("t").jsonPrimitive.content,
            o.getValue("n").jsonPrimitive.content.filterNot { it.isISOControl() }.trim().take(MAX_GROUP_NAME),
            o.getValue("a").jsonArray.map { it.jsonPrimitive.content }.distinct().take(MAX_INVITE_ADMINS))
        invite.takeIf { ID.matches(it.groupId) && TOKEN.matches(it.token) && it.name.isNotEmpty() && it.admins.isNotEmpty() && it.admins.all(ID::matches) }
    } catch (e: Exception) { null }   // not base64, not JSON, a part missing: not an invitation
}

/** The invitation a link written in a chat stands for, if it is a group's link of the server at [serverUrl] (or the app's own form of one). */
fun ownGroupLink(link: String, serverUrl: String): GroupInvite? {
    val l = link.trim()
    return if (l.startsWith(serverUrl.trimEnd('/') + "/g/#") || l.startsWith("familychat://group/") || l.startsWith("familychat://group#")) decodeGroupInvite(l) else null
}

/** This group's invitation, if it has a link. */
fun Group.invite(): GroupInvite? = settings.link?.let { link -> GroupInvite(id, link, name, members.filter { it.admin }.map { it.userId }.take(MAX_INVITE_ADMINS)) }

/** A new secret for a group's link: 128 random bits. */
fun newLinkToken(): String = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

/** Someone with the link who waits for an admin's yes. */
data class JoinRequest(val groupId: String, val userId: String, val at: Long)

/** A message from before, as it is passed on: who wrote it ([by]) and the message. */
fun historyValue(by: String, message: Content.Text): String =
    buildJsonObject { put("by", JsonPrimitive(by)); put("m", JsonPrimitive(message.toJson())) }.toString()

fun parseHistory(value: String): Pair<String, Content.Text>? = try {
    val o = Json.parseToJsonElement(value).jsonObject
    val by = o.getValue("by").jsonPrimitive.content
    (contentFromJson(o.getValue("m").jsonPrimitive.content) as? Content.Text)?.takeIf { ID.matches(by) }?.let { by to it }
} catch (e: Exception) { null }
