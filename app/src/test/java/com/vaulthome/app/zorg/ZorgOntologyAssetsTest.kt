package com.vaulthome.app.zorg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZorgOntologyAssetsTest {
    private val bundled = ZorgFixtures.files()

    @Test fun bundlesTheZorgFiles() {
        assertEquals(ZorgOntologyAssets.FILES, bundled.map { it.name })
        assertTrue(bundled.single { it.name == "ontology/zorg.ttl" }.text.contains("zorg:ZorgMember a owl:Class"))
        assertTrue(Regex("[0-9a-f]{40}").matches(ZorgOntologyAssets.pinned(ZorgFixtures::open)))
    }

    @Test fun zorgAwareVaultCopyReplacesTheBundledOne() {
        val newer = bundled.single { it.name == "instances/devices.ttl" }.text + "\n# vault edit\n"
        val o = ZorgOntologyAssets.overlay(bundled, mapOf("Ontology/devices.ttl" to newer))
        assertEquals(listOf("Ontology/devices.ttl"), o.replaced)
        assertEquals(newer, o.files.single { it.name == "instances/devices.ttl" }.text)
    }

    @Test fun staleVaultCopyWithoutZorgIsSkipped() {
        val old = "@prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .\n"
        val o = ZorgOntologyAssets.overlay(bundled, mapOf("Ontology/devices.ttl" to old, "Ontology/ontology/core.ttl" to old, "Ontology/other.ttl" to old))
        assertTrue(o.replaced.isEmpty())
        assertEquals(listOf("Ontology/ontology/core.ttl", "Ontology/devices.ttl"), o.skipped)
        assertEquals(bundled, o.files)
    }

    @Test fun termFilesMapToOntologyFolder() {
        assertEquals(listOf("Ontology/ontology/zorg.ttl"), ZorgOntologyAssets.vaultNames("ontology/zorg.ttl"))
        assertEquals(listOf("Ontology/instances/zorg.ttl"), ZorgOntologyAssets.vaultNames("instances/zorg.ttl"))
        assertEquals(listOf("Ontology/instances/devices.ttl", "Ontology/devices.ttl"), ZorgOntologyAssets.vaultNames("instances/devices.ttl"))
    }
}
