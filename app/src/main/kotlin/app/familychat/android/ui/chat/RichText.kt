package app.familychat.android.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import app.familychat.core.text.Style
import app.familychat.core.text.Styled
import app.familychat.core.text.links
import app.familychat.core.text.occurrences
import app.familychat.core.text.styled

/** The tag under which [richText] notes where a web address stands and what it opens. */
const val URL_TAG = "url"

/**
 * A message's words as they are shown: `*bold*`, `_italic_`, `~struck~` and `` `code` `` without their marks, web
 * addresses underlined (what each opens is noted under [URL_TAG]; whoever draws the text opens it), and [highlight]
 * (what someone searched for) marked. [plain]: [raw] is shown text already, its marks are gone.
 */
fun richText(
    raw: String, linkColor: Color, codeBackground: Color = Color.Unspecified,
    highlight: String = "", highlightStyle: SpanStyle = SpanStyle(fontWeight = FontWeight.Bold), plain: Boolean = false,
    /** The names of the people the message calls ("@Anna"): shown in bold where they stand. */
    mentions: List<String> = emptyList(),
): AnnotatedString {
    val shown = if (plain) Styled(raw, emptyList()) else styled(raw)
    return buildAnnotatedString {
        append(shown.text)
        for (s in shown.spans) addStyle(when (s.style) {
            Style.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            Style.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            Style.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            Style.MONO -> SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)
        }, s.start, s.end)
        for (l in links(shown.text)) {
            addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline), l.start, l.end)
            addStringAnnotation(URL_TAG, l.url, l.start, l.end)
        }
        for (r in app.familychat.core.text.mentionRanges(shown.text, mentions)) addStyle(SpanStyle(fontWeight = FontWeight.Bold), r.first, r.last + 1)
        for (r in occurrences(shown.text, highlight)) addStyle(highlightStyle, r.first, r.last + 1)
    }
}

/** The web address written at [position] of a laid-out [richText], if there is one right there. */
fun TextLayoutResult.urlAt(position: Offset): String? {
    if (position.y < 0f || position.y > size.height) return null
    val line = getLineForVerticalPosition(position.y)
    if (position.x < getLineLeft(line) || position.x > getLineRight(line)) return null
    val at = getOffsetForPosition(position)
    return layoutInput.text.getStringAnnotations(URL_TAG, at, at).firstOrNull()?.item
}
