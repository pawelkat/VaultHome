package com.vaulthome.app.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TagSearchTest {
    @Test fun parsesFrontmatterAndInlineTagsButNotCodeOrHeadings() {
        val md = listOf(
            "---",
            "title: Test",
            "tags:",
            "  - Journal",
            "  - \"#Date/2026-12-20\"",
            "---",
            "# Heading",
            "Text #Android and #date/2026-12-20.",
            "BT#inline-codeBT",
            "BTBTBT",
            "#fenced",
            "BTBTBT",
            "~~~",
            "#tilde",
            "~~~",
            "[[Note#heading]] [web](https://example.com/#anchor) https://example.com/#other #123",
        ).joinToString("\n").replace("BT", 96.toChar().toString())
        assertEquals(setOf("journal", "date/2026-12-20", "android"), TagSearch.extract(md))
        assertEquals(setOf("a", "b/c"), TagSearch.extract("---\r\ntags: [A, \"#b/c\"]\r\n---\r\nbody"))
    }

    @Test fun rangesPointAtTheOriginalText() {
        val b = 96.toChar().toString()
        val md = "---\r\ntags: [Journal, date/2026]\r\n---\r\nHello #World, " + b + "#hidden" + b
        val found = TagSearch.ranges(md).map { md.substring(it.start, it.end) to it.tag }
        assertEquals(listOf("Journal" to "journal", "date/2026" to "date/2026", "#World" to "world"), found)
    }

    @Test fun stacksRemovesAndIgnoresDuplicates() {
        var filters = TagSearch.add(emptySet(), "#Journal")
        filters = TagSearch.add(filters, "ANDROID")
        assertEquals(listOf("journal", "android"), filters.toList())
        assertSame(filters, TagSearch.add(filters, "#JOURNAL"))
        assertSame(filters, TagSearch.add(filters, "  # "))
        assertEquals(setOf("android"), TagSearch.remove(filters, "#Journal"))
    }

    @Test fun filtersRequireAllTagsCaseInsensitively() {
        val notes = mapOf(
            "both.md" to "---\ntags: [Journal]\n---\n#Android",
            "one.md" to "#journal",
            "two.md" to "---\ntags: [android]\n---\n",
            "none.md" to "journal android",
        ).mapValues { TagSearch.extract(it.value) }
        fun run(vararg f: String) = TagSearch.filter(notes.keys.toList(), f.toList(), { it }) { notes.getValue(it) }
        assertEquals(notes.keys.toList(), run())
        assertEquals(listOf("both.md", "one.md"), run("#JOURNAL"))
        assertEquals(listOf("both.md"), run("journal", "Android"))
        assertEquals(emptyList<String>(), run("journal", "missing"))
    }

    @Test fun nestedTagsMatchExactlyOrThroughParentSegments() {
        val child = TagSearch.extract("#Date/2026/12-20 #dates")
        assertTrue(TagSearch.matches(child, "#date/2026/12-20"))
        assertTrue(TagSearch.matches(child, "date/2026"))
        assertTrue(TagSearch.matches(child, "DATE"))
        assertFalse(TagSearch.matches(child, "date/2026/12"))
        assertFalse(TagSearch.matches(child, "dat"))
        assertFalse(TagSearch.matches(TagSearch.extract("#dates"), "date"))
        assertFalse(TagSearch.matches(TagSearch.extract("#date"), "date/2026"))
    }
}
