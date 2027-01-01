package com.vaulthome.app.search

import com.vaulthome.app.markdown.MarkdownBlocks
import java.util.Locale

/**
 * Tag filters of one search. Matching is case-insensitive. A filter matches the same tag and its nested children:
 * #date matches #date and #date/2026-12-20, but not #dates. A child filter never matches a note that only has the parent.
 * Several filters are combined with AND.
 */
object TagSearch {
    val inline = Regex("""(?<![\p{L}\p{N}&/#])#([\p{L}_][\p{L}\p{N}_/\-]*)""")

    data class Range(val start: Int, val end: Int, val tag: String)

    fun normalize(tag: String): String =
        tag.trim().removePrefix("#").trim().trimEnd('/').lowercase(Locale.ROOT)

    fun add(current: Set<String>, tag: String): Set<String> {
        val t = normalize(tag)
        if (t.isEmpty() || current.any { normalize(it) == t }) return current
        return LinkedHashSet(current).apply { add(t) }
    }

    fun remove(current: Set<String>, tag: String): Set<String> {
        val t = normalize(tag)
        return current.filterNot { normalize(it) == t }.toCollection(LinkedHashSet())
    }

    fun matches(noteTags: Collection<String>, filter: String): Boolean {
        val f = normalize(filter)
        if (f.isEmpty()) return false
        return noteTags.any { raw ->
            val t = normalize(raw)
            t == f || t.startsWith(f + "/")
        }
    }

    fun matchesAll(noteTags: Collection<String>, filters: Collection<String>): Boolean =
        filters.all { matches(noteTags, it) }

    fun <T> filter(items: List<T>, filters: Collection<String>, pathOf: (T) -> String, tagsOf: (String) -> Collection<String>): List<T> =
        if (filters.isEmpty()) items else items.filter { matchesAll(tagsOf(pathOf(it)), filters) }

    /** Exact tags from frontmatter and body (lowercased), without adding parent tags. Code is ignored. */
    fun extract(markdown: String): Set<String> {
        val out = LinkedHashSet<String>()
        MarkdownBlocks.splitFrontmatter(markdown).tags.map(::normalize).filterTo(out) { it.isNotEmpty() }
        ranges(markdown).forEach { out += it.tag }
        return out
    }

    private val ignored = Regex("""`+[^`]*`+|\]\([^)]*\)|\[\[[^\[\]|]*#[^\[\]|]*|(?:https?://|www\.)[^\s<>]+""")
    private val kv = Regex("""^([A-Za-z0-9_\-]+):\s*(.*)$""")
    private val item = Regex("""^\s*-\s+""")
    private val endFront = Regex("""^---[ \t]*$""")

    /** Clickable tag ranges in the original Markdown, including frontmatter tag values. */
    fun ranges(markdown: String): List<Range> {
        val out = mutableListOf<Range>()
        val lines = markdown.split('\n')
        val offsets = IntArray(lines.size)
        for (i in 1 until lines.size) offsets[i] = offsets[i - 1] + lines[i - 1].length + 1
        fun clean(i: Int) = lines[i].removeSuffix("\r")

        var start = 0
        if (clean(0).removePrefix("\uFEFF") == "---") {
            val end = (1 until lines.size).firstOrNull { endFront.matches(clean(it)) }
            if (end != null) {
                var inTags = false
                for (i in 1 until end) {
                    val line = clean(i)
                    val m = kv.find(line)
                    if (m != null) {
                        inTags = m.groupValues[1] == "tags"
                        if (inTags) frontmatterRanges(line, offsets[i], line.indexOf(':') + 1, out)
                    } else if (inTags) {
                        item.find(line)?.let { frontmatterRanges(line, offsets[i], it.range.last + 1, out) }
                    }
                }
                start = end + 1
            }
        }

        var fence: String? = null
        for (i in start until lines.size) {
            val line = clean(i)
            val trimmed = line.trimStart()
            val marker = when {
                trimmed.startsWith("```") -> "```"
                trimmed.startsWith("~~~") -> "~~~"
                else -> null
            }
            if (fence != null) {
                if (marker == fence) fence = null
                continue
            }
            if (marker != null) {
                fence = marker
                continue
            }
            val chars = line.toCharArray()
            ignored.findAll(line).forEach { m -> for (k in m.range) chars[k] = ' ' }
            inline.findAll(String(chars)).forEach { m ->
                val raw = m.groupValues[1].trimEnd('/')
                if (raw.isNotEmpty()) {
                    out += Range(offsets[i] + m.range.first, offsets[i] + m.range.first + 1 + raw.length, normalize(raw))
                }
            }
        }
        return out
    }

    private fun frontmatterRanges(line: String, offset: Int, from: Int, out: MutableList<Range>) {
        var i = from
        while (i <= line.length) {
            var j = i
            while (j < line.length && line[j] != ',') j++
            var a = i
            var b = j
            fun skip(c: Char) = c.isWhitespace() || c == '[' || c == ']' || c.code == 34 || c.code == 39
            while (a < b && skip(line[a])) a++
            while (b > a && skip(line[b - 1])) b--
            if (a < b) {
                val t = normalize(line.substring(a, b))
                if (t.isNotEmpty()) out += Range(offset + a, offset + b, t)
            }
            i = j + 1
        }
    }
}
