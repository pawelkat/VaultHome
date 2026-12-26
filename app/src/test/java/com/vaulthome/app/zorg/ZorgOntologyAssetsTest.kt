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
        assertEquals(
            listOf("Ontology/instances/shared/zorg.ttl", "Ontology/instances/zorg.ttl"),
            ZorgOntologyAssets.vaultNames("instances/zorg.ttl"),
        )
        assertEquals(
            listOf("Ontology/instances/shared/devices.ttl", "Ontology/instances/devices.ttl", "Ontology/devices.ttl"),
            ZorgOntologyAssets.vaultNames("instances/devices.ttl"),
        )
    }

    @Test fun partitionedSharedAndZoneInstancesAreLoadedAndPruned() {
        val sharedDevices = bundled.single { it.name == "instances/devices.ttl" }.text + "\n# shared partition\n"
        val zonePawel = "@prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .\n# pawel zone\n"
        val zoneSimon = "@prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .\n# simon zone\n"

        assertTrue(ZorgOntologyAssets.isPartitionedInstance("Ontology/instances/shared/devices.ttl"))
        assertTrue(ZorgOntologyAssets.isPartitionedInstance("Ontology/instances/zones/pawel/private.ttl"))
        assertTrue(!ZorgOntologyAssets.isPartitionedInstance("Ontology/instances/devices.ttl"))
        assertTrue(!ZorgOntologyAssets.isPartitionedInstance("Ontology/instances/zones/pawel/.hidden.ttl"))

        val withZones = ZorgOntologyAssets.overlay(
            bundled,
            mapOf(
                "Ontology/instances/shared/devices.ttl" to sharedDevices,
                "Ontology/instances/zones/pawel/private.ttl" to zonePawel,
                "Ontology/instances/zones/simon-infra/box.ttl" to zoneSimon,
            ),
        )
        assertEquals(sharedDevices, withZones.files.single { it.name == "instances/devices.ttl" }.text)
        assertEquals(zonePawel, withZones.files.single { it.name == "instances/zones/pawel/private.ttl" }.text)
        assertEquals(zoneSimon, withZones.files.single { it.name == "instances/zones/simon-infra/box.ttl" }.text)

        // When pawel zone TTL is narrowed/removed from the vault, reloading drops it cleanly.
        val afterPrune = ZorgOntologyAssets.overlay(
            bundled,
            mapOf(
                "Ontology/instances/shared/devices.ttl" to sharedDevices,
                "Ontology/instances/zones/simon-infra/box.ttl" to zoneSimon,
            ),
        )
        assertTrue(afterPrune.files.none { it.name == "instances/zones/pawel/private.ttl" })
        assertEquals(zoneSimon, afterPrune.files.single { it.name == "instances/zones/simon-infra/box.ttl" }.text)
    }

    @Test fun zonePartitionedBundledFileReplacesWithoutDuplicate() {
        val zoneControlPaths = bundled.single { it.name == "instances/zorg-controlpaths.ttl" }.text + "\n# pawel zone edit\n"
        val o = ZorgOntologyAssets.overlay(
            bundled,
            mapOf("Ontology/instances/zones/pawel/zorg-controlpaths.ttl" to zoneControlPaths),
        )
        assertEquals(listOf("Ontology/instances/zones/pawel/zorg-controlpaths.ttl"), o.replaced)
        assertEquals(zoneControlPaths, o.files.single { it.name == "instances/zorg-controlpaths.ttl" }.text)
        assertTrue(o.files.none { it.name == "instances/zones/pawel/zorg-controlpaths.ttl" })
    }
}
