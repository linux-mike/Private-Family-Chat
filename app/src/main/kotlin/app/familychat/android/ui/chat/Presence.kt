package app.familychat.android.ui.chat

import android.content.Context
import android.text.format.DateFormat
import app.familychat.android.R
import app.familychat.core.presence.Seen
import app.familychat.core.presence.SeenDay
import app.familychat.core.presence.seenDay
import java.time.ZoneId
import java.util.Date

/**
 * The line under a person's name in their chat: "online", or when they were last seen. Null if nothing is known —
 * they do not share it, this phone's owner does not, or there is no connection.
 */
fun presenceLine(context: Context, seen: Seen?, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String? {
    if (seen == null) return null
    if (seen.online) return context.getString(R.string.presence_online)
    val at = seen.lastSeen ?: return null
    val time = DateFormat.getTimeFormat(context).format(Date(at))
    return when (seenDay(at, now, zone)) {
        SeenDay.TODAY -> context.getString(R.string.last_seen_today, time)
        SeenDay.YESTERDAY -> context.getString(R.string.last_seen_yesterday, time)
        SeenDay.EARLIER -> context.getString(R.string.last_seen_on, DateFormat.getDateFormat(context).format(Date(at)))
    }
}
