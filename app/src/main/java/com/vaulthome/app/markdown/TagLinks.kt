package com.vaulthome.app.markdown

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import com.vaulthome.app.search.TagSearch

/** Opens vault search with the tapped tag added to the current search's filters. */
val LocalTagClick = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Raw Markdown or a search snippet with its #tags made clickable. */
fun taggedText(text: String, onTag: ((String) -> Unit)?, color: Color): AnnotatedString {
    if (onTag == null || !text.contains('#')) {
        // Frontmatter tags may be written without '#'; check those too.
        if (onTag == null || !text.removePrefix("\uFEFF").startsWith("---")) return AnnotatedString(text)
    }
    val ranges = TagSearch.ranges(text)
    if (ranges.isEmpty() || onTag == null) return AnnotatedString(text)
    return buildAnnotatedString {
        var pos = 0
        for (r in ranges) {
            if (r.start < pos) continue
            append(text.substring(pos, r.start))
            withLink(LinkAnnotation.Clickable("tag:" + r.tag, TextLinkStyles(SpanStyle(color = color))) { onTag(r.tag) }) { append(text.substring(r.start, r.end)) }
            pos = r.end
        }
        append(text.substring(pos))
    }
}
