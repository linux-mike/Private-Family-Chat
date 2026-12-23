package app.familychat.android.ui.status

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.familychat.android.R
import app.familychat.android.ui.chat.formatTime
import app.familychat.android.ui.common.Avatar
import app.familychat.core.story.StoryAge
import app.familychat.core.story.storyAge
import app.familychat.protocol.STORY_BACKGROUNDS
import java.time.ZoneId

/**
 * The colours a status of words can stand on, in the order the phones agree on (a status says which by its number).
 * White words are readable on every one of them (4.5:1 or better).
 */
internal val STATUS_BACKGROUNDS = listOf(
    Color(0xFF1D4ED8), Color(0xFFC2410C), Color(0xFF0F766E), Color(0xFF6D28D9),
    Color(0xFFBE185D), Color(0xFF334155), Color(0xFF15803D), Color(0xFFB91C1C),
).also { check(it.size == STORY_BACKGROUNDS) }

internal fun statusBackground(index: Int): Color = STATUS_BACKGROUNDS.getOrElse(index) { STATUS_BACKGROUNDS[0] }

/** Few words stand large, many small enough to fit. */
internal fun statusTextSize(length: Int): TextUnit = when {
    length <= 60 -> 30.sp
    length <= 160 -> 24.sp
    length <= 320 -> 19.sp
    else -> 16.sp
}

/** "Just now", "5 minutes ago", "Today, 14:05", "Yesterday, 22:10". */
@Composable
internal fun statusAge(postedAt: Long, now: Long): String = when (val age = storyAge(postedAt, now, ZoneId.systemDefault())) {
    StoryAge.JustNow -> stringResource(R.string.story_just_now)
    is StoryAge.Minutes -> pluralStringResource(R.plurals.story_minutes_ago, age.count, age.count)
    is StoryAge.Today -> stringResource(R.string.story_today, formatTime(age.at))
    is StoryAge.Yesterday -> stringResource(R.string.story_yesterday, formatTime(age.at))
}

/**
 * A person's picture inside a ring that says how many statuses they have: one piece of the ring for each, the ones
 * not looked at yet in the accent colour. Without statuses ([total] 0) there is no ring.
 */
@Composable
internal fun RingedAvatar(userId: String, name: String, avatarVersion: Int, total: Int, unseen: Int, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    val fresh = MaterialTheme.colorScheme.secondary
    val looked = MaterialTheme.colorScheme.outlineVariant
    Box(modifier.size(size + 10.dp), contentAlignment = Alignment.Center) {
        if (total > 0) Canvas(Modifier.size(size + 10.dp)) {
            val stroke = 2.5.dp.toPx()
            val pieces = total.coerceAtMost(MAX_RING_PIECES)
            val gap = if (pieces == 1) 0f else 8f
            val sweep = 360f / pieces - gap
            val seen = (total - unseen).coerceIn(0, total) * pieces / total
            for (i in 0 until pieces) {
                drawArc(if (i < seen) looked else fresh, startAngle = -90f + i * (sweep + gap) + gap / 2, sweepAngle = sweep, useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2), size = Size(this.size.width - stroke, this.size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        Avatar(userId, name, avatarVersion, size)
    }
}

/** More pieces than this cannot be told apart around a small picture. */
private const val MAX_RING_PIECES = 16
