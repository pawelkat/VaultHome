package com.vaulthome.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteStackTest {
    @Test fun pushPop() {
        var s = listOf("2026-10-12.md")
        s = NoteStack.push(s, "QiMap.md"); s = NoteStack.push(s, "QiMap.md"); s = NoteStack.push(s, "note4c.md")
        assertEquals(listOf("2026-10-12.md", "QiMap.md", "note4c.md"), s)
        s = NoteStack.pop(NoteStack.pop(s))
        assertEquals(listOf("2026-10-12.md"), s)
        assertEquals(s, NoteStack.pop(s))
    }

    @Test fun arrowShowsWheneverBackGoesSomewhere() {
        assertEquals(false, NoteBack.showArrow(1, canLeave = false, canReturnToAnswer = false))
        assertEquals(true, NoteBack.showArrow(2, canLeave = false, canReturnToAnswer = false))
        assertEquals(true, NoteBack.showArrow(1, canLeave = true, canReturnToAnswer = false))
        assertEquals(true, NoteBack.showArrow(1, canLeave = false, canReturnToAnswer = true))
    }

    @Test fun forRootDoesNotReuseADifferentFilesStack() {
        assertEquals(listOf("Ontology/core.ttl"), NoteStack.forRoot("Ontology/core.ttl", null))
        assertEquals(
            listOf("Ontology/core.ttl", "Ontology/devices.ttl"),
            NoteStack.forRoot("Ontology/core.ttl", listOf("Ontology/core.ttl", "Ontology/devices.ttl")),
        )
        assertEquals(
            listOf("Ontology/devices.ttl"),
            NoteStack.forRoot("Ontology/devices.ttl", listOf("Ontology/core.ttl")),
        )
        assertEquals(
            listOf("Ontology/esp32.ttl"),
            NoteStack.forRoot("Ontology/esp32.ttl", listOf("Ontology/devices.ttl")),
        )
    }
}
