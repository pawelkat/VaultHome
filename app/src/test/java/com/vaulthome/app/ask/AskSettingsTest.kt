package com.vaulthome.app.ask

import org.junit.Assert.assertEquals
import org.junit.Test

class AskSettingsTest {
    /** Remote chat provider ids as the Ask providers graph gives them (worker ids). */
    private val REMOTE = setOf("nitro5-qwen", "towerx-qwen")

    @Test fun defaults() {
        val s = AskSettings()
        assertEquals(emptySet<String>(), s.excludedProviderIds)
        assertEquals(true, s.askEnabled)
    }

    @Test fun normalize() {
        assertEquals("http://192.168.1.18:8080", AskSettings.normalizeBaseUrl(" 192.168.1.18:8080/ "))
        assertEquals("http://nitro.lan:8080", AskSettings.normalizeBaseUrl("http://nitro.lan:8080/v1/"))
        assertEquals("https://x.example", AskSettings.normalizeBaseUrl("https://x.example"))
        assertEquals("", AskSettings.normalizeBaseUrl("  "))
        assertEquals("https://nitro5.tailf52603.ts.net", AskSettings.normalizeBaseUrl("https://nitro5.tailf52603.ts.net/v1/"))
    }

    @Test fun askModeNeedsAskEnabled() {
        assertEquals(false, AskSettings().askActive)
        assertEquals(true, AskSettings(askMode = true).askActive)
        assertEquals(false, AskSettings(askEnabled = false, askMode = true).askActive)
        assertEquals(AskTarget.Remote, AskSettings().target(REMOTE))
        assertEquals(AskTarget.Remote, AskSettings(excludedProviderIds = setOf("towerx-qwen")).target(REMOTE))
        assertEquals(AskTarget.Local, AskSettings(excludedProviderIds = setOf("nitro5-qwen", "towerx-qwen")).target(REMOTE))
    }

    @Test fun excludeUnpinsAndParseRoundTrips() {
        val pinned = AskSettings(pinnedProviderId = "towerx-qwen")
        val off = pinned.exclude("towerx-qwen", true)
        assertEquals(setOf("towerx-qwen"), off.excludedProviderIds)
        assertEquals(null, off.pinnedProviderId)
        assertEquals(setOf("nitro5-qwen"), off.exclude("nitro5-qwen", true).exclude("towerx-qwen", false).excludedProviderIds)
        assertEquals(setOf("a", "b"), AskSettings.parseIds(" b, a, b, "))
        assertEquals("", AskSettings.encodeIds(emptySet()))
        assertEquals("a,b", AskSettings.encodeIds(setOf("b", "a")))
    }

    @Test fun migrateExcludedOnceFromOldFlags() {
        // The old per-device flags map to the worker ids of that device's chat providers in the bundled ontology.
        AskProviderGraph.instances = com.vaulthome.app.zorg.ZorgOntologyAssets.askInstances(com.vaulthome.app.zorg.ZorgFixtures::open)
        try { migrateWithOntology() } finally { AskProviderGraph.instances = emptyList() }
    }

    private fun migrateWithOntology() {
        assertEquals(emptySet<String>(), AskSettings.migrateExcluded(null, nitroEnabled = true, towerxEnabled = true))
        assertEquals(setOf("nitro5-qwen"), AskSettings.migrateExcluded(null, nitroEnabled = false, towerxEnabled = true))
        assertEquals(setOf("towerx-qwen"), AskSettings.migrateExcluded(null, nitroEnabled = true, towerxEnabled = false))
        assertEquals(setOf("nitro5-qwen", "towerx-qwen"), AskSettings.migrateExcluded(null, nitroEnabled = false, towerxEnabled = false))
        // Already migrated: a present value (even blank) is kept; the old flags are ignored.
        assertEquals(emptySet<String>(), AskSettings.migrateExcluded("", nitroEnabled = false, towerxEnabled = false))
        assertEquals(setOf("mac-qwen"), AskSettings.migrateExcluded("mac-qwen", nitroEnabled = false))
    }

    @Test fun topBarBadgeLabels() {
        assertEquals("Remote · none available", AskBadge.label(AskTarget.Remote))
        assertEquals("Local · on-device", AskBadge.label(AskTarget.Local))
        assertEquals("Remote · none available", AskBadge.label(AskSettings().target(REMOTE)))
    }
}
