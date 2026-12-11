package com.vaulthome.app.vault

import android.provider.DocumentsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FastTreeScanTest {
    private val dir = DocumentsContract.Document.MIME_TYPE_DIR
    private fun d(id: String, name: String) = DocEntry(id, name, dir, 0)
    private fun f(id: String, name: String, mtime: Long = 1) = DocEntry(id, name, "application/octet-stream", mtime)

    /** A fake provider: document id -> children, counting one query per directory listed. */
    private class Tree(val kids: Map<String, List<DocEntry>>) {
        val listed = mutableListOf<String>()
        val list: (String) -> List<DocEntry> = { id -> listed += id; kids[id].orEmpty() }
    }

    @Test fun looksInOntologyFirstAndDoesNotTouchTheRestOfTheVault() {
        val t = Tree(mapOf(
            "root" to listOf(d("att", "Attachments"), d("ont", "Ontology"), d("notes", "Notes"), f("a", "a.md")),
            "ont" to listOf(f("c", "core.ttl", 7), f("r", "readme.md"), d("sub", "shapes")),
            "sub" to listOf(f("s", "x.shacl.ttl")),
            "att" to listOf(f("p", "pic.jpg")),
            "notes" to listOf(f("o", "other.ttl")),
        ))
        val found = FastTreeScan.findTurtle("root", t.list("root"), t.list)
        assertEquals(listOf("Ontology/core.ttl", "Ontology/shapes/x.shacl.ttl"), found.map { it.path })
        assertEquals(7L, found.first().mtime)
        assertEquals(listOf("root", "ont", "sub"), t.listed) // Attachments and Notes were never queried
    }

    @Test fun fallsBackToTheWholeTreeWhenOntologyHasNoTurtle() {
        val t = Tree(mapOf(
            "root" to listOf(d("ont", "Ontology"), d("n", "Notes"), f("t", "top.ttl")),
            "ont" to listOf(f("r", "readme.md")),
            "n" to listOf(f("o", "other.ttl")),
        ))
        val found = FastTreeScan.findTurtle("root", t.list("root"), t.list)
        assertEquals(listOf("Notes/other.ttl", "top.ttl"), found.map { it.path }.sorted())
    }

    @Test fun fallsBackWhenThereIsNoOntologyFolder() {
        val t = Tree(mapOf("root" to listOf(d("n", "Notes")), "n" to listOf(f("o", "a.TTL"))))
        assertEquals(listOf("Notes/a.TTL"), FastTreeScan.findTurtle("root", t.list("root"), t.list).map { it.path })
    }

    @Test fun skipsHiddenEntriesBeforeDescending() {
        val t = Tree(mapOf(
            "root" to listOf(d("g", ".git"), d("o", ".obsidian"), f("h", ".hidden.ttl"), d("n", "Notes")),
            "g" to listOf(f("x", "x.ttl")),
            "o" to listOf(f("y", "y.ttl")),
            "n" to listOf(f("z", "z.ttl")),
        ))
        val found = FastTreeScan.findTurtle("root", t.list("root"), t.list)
        assertEquals(listOf("Notes/z.ttl"), found.map { it.path })
        assertFalse("g" in t.listed || "o" in t.listed)
    }

    @Test fun anOntologyFileNamedLikeTheFolderIsNotADirectory() {
        val t = Tree(mapOf("root" to listOf(f("x", "Ontology"), f("t", "a.ttl"))))
        assertEquals(listOf("a.ttl"), FastTreeScan.findTurtle("root", t.list("root"), t.list).map { it.path })
    }
}
