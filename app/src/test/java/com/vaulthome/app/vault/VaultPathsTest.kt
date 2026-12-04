package com.vaulthome.app.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Real vault Ontology Turtle file names (as of 2026-12-04) plus a SAF-style tree walk.
 * The phone resolves files through DocumentFile (exact display name, then case-insensitive).
 */
class VaultPathsTest {
    private val realTtl = listOf(
        "Ontology/core.ttl",
        "Ontology/devices.ttl",
        "Ontology/doorbell.shacl.ttl",
        "Ontology/doorbell.ttl",
        "Ontology/esp32-instances.ttl",
        "Ontology/esp32.ttl",
        "Ontology/example-providers.ttl",
        "Ontology/inventory.shacl.ttl",
        "Ontology/models.ttl",
        "Ontology/provider-capabilities.shacl.ttl",
        "Ontology/sync-and-models.shacl.ttl",
        "Ontology/sync.ttl",
        "Ontology/workers.ttl",
    )

    // Folder to child names, like DocumentFile.listFiles() names.
    private val tree: Map<String, List<String>> = mapOf(
        "" to listOf("Ontology", "Notes", "Daily"),
        "Ontology" to realTtl.map { it.substringAfter('/') },
        "Notes" to listOf("readme.md"),
        "Daily" to listOf("2026-12-04.md"),
    )
    private val files = (realTtl + listOf("Notes/readme.md", "Daily/2026-12-04.md")).toSet()

    private fun find(path: String) = VaultPaths.findInTree(
        path,
        childrenOf = { tree[it].orEmpty() },
        isFile = { it in files },
    )

    @Test fun everyRealTtlResolvesByItsExactPath() {
        assertEquals(13, realTtl.size)
        for (path in realTtl) {
            assertEquals(path, VaultPaths.resolve(path, realTtl))
            assertEquals("tree walk failed for $path", path, find(path))
        }
    }

    @Test fun caseVariantsResolveToTheRealEsp32AndCoreFiles() {
        assertEquals("Ontology/esp32.ttl", VaultPaths.resolve("Ontology/ESP32.ttl", realTtl))
        assertEquals("Ontology/esp32.ttl", find("Ontology/ESP32.ttl"))
        assertEquals("Ontology/esp32.ttl", find("ontology/ESP32.TTL"))
        assertEquals("Ontology/core.ttl", find("Ontology/Core.TTL"))
        assertEquals("Ontology/esp32-instances.ttl", find("Ontology/ESP32-instances.ttl"))
    }

    @Test fun missingFilesAreNotResolved() {
        assertNull(VaultPaths.resolve("Ontology/missing.ttl", realTtl))
        assertNull(find("Ontology/missing.ttl"))
        assertNull(find("Notes/esp32.ttl"))
    }

    @Test fun matchNamePrefersTheExactDisplayName() {
        assertEquals("esp32.ttl", VaultPaths.matchName("esp32.ttl", listOf("ESP32.ttl", "esp32.ttl")))
        assertEquals("esp32.ttl", VaultPaths.matchName("ESP32.ttl", listOf("esp32.ttl")))
        assertNull(VaultPaths.matchName("esp32.ttl", listOf("devices.ttl")))
    }
}
