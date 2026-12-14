package com.vaulthome.app.zorg

import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.devices.DeviceRegistryJson
import com.vaulthome.app.devices.PowerDescriptor
import com.vaulthome.app.devices.RegDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZorgDevicesViewTest {
    private val model = ZorgFixtures.model
    private val bundled = DeviceRegistryJson.bundled()
    private val empty = DeviceRegistry(1, emptyList())

    private fun ids(r: DeviceRegistry) = ZorgDevicesView.sections(model, r).associate { s -> s.key to s.cards.map { it.id } }

    @Test fun groupedByPrimaryRoleWithCandidatesApart() {
        val s = ZorgDevicesView.sections(model, empty)
        assertEquals(listOf("RouterHost", "HubHost", "WorkerHost", "ZorgEdgeDevice", "candidates"), s.map { it.key })
        val g = ids(empty)
        assertEquals(listOf("nitro5", "note4c"), g["RouterHost"]) // label order: "Nitro 5" < "note4c (SM-N910C)"
        assertEquals(listOf("box"), g["HubHost"])
        assertEquals(listOf("s24", "towerx"), g["WorkerHost"])
        assertEquals(listOf("towerx-power"), g["ZorgEdgeDevice"])
        assertEquals(listOf("latitude"), g["candidates"])
        assertTrue(s.single { it.key == "candidates" }.candidates)
        assertFalse(s.single { it.key == "WorkerHost" }.candidates)
    }

    @Test fun devicesJsonOverridesNamesOrderAndHidden() {
        val r = DeviceRegistry(1, listOf(
            RegDevice("towerx", "Tower", RegDevice.KIND_PC),
            RegDevice("s24", "My phone", RegDevice.KIND_PHONE),
            RegDevice("box", "box", "cloud", hidden = true),
        ))
        val s = ZorgDevicesView.sections(model, r)
        val workers = s.single { it.key == "WorkerHost" }.cards
        assertEquals(listOf("towerx", "s24"), workers.map { it.id }) // array order wins over labels
        assertEquals(listOf("Tower", "My phone"), workers.map { it.name })
        assertFalse(s.any { sec -> sec.cards.any { it.id == "box" } })
        assertTrue(ZorgDevicesView.newInZorg(model, r, mapOf("box" to true), emptyMap(), listOf("box")).isEmpty())
    }

    @Test fun existingDevicesJsonStillWorks() {
        // Today's file (the bundled defaults): nitro5, towerx with a power descriptor, towerx-power board.
        val cards = ZorgDevicesView.sections(model, bundled).flatMap { it.cards }.associateBy { it.id }
        assertEquals("Nitro 5", cards.getValue("nitro5").name)
        assertEquals("TowerX power board", cards.getValue("towerx-power").name)
        assertTrue(cards.getValue("towerx").hasRegistryEntry)
        assertFalse(cards.getValue("s24").hasRegistryEntry)
        assertEquals(RegDevice.KIND_PHONE, cards.getValue("s24").reg.kind)
        assertEquals(RegDevice.KIND_POWER_BOARD, ZorgDevicesView.regFor(model.member("towerx-power")!!, empty).kind)
        assertEquals("cloud", cards.getValue("box").reg.kind)
        assertEquals(RegDevice.KIND_PC, cards.getValue("latitude").reg.kind)
        assertTrue(ZorgDevicesView.newInZorg(model, bundled, emptyMap(), emptyMap(), emptyList()).isEmpty())
    }

    @Test fun powerComesFromTheChainWithDevicesJsonRules() {
        val towerx = model.member("towerx")!!
        val withRules = ZorgDevicesView.powerFor(towerx, bundled.byId("towerx"))!!
        assertEquals(PowerDescriptor("towerx-power", "devices/towerx-power", listOf("on", "off", "status"), 45, listOf("off"), 6), withRules)
        val noEntry = ZorgDevicesView.powerFor(towerx, null)!!
        assertEquals("devices/towerx-power", noEntry.key)
        assertEquals(listOf("status", "on", "off"), noEntry.actions)
        assertEquals(listOf("off"), noEntry.confirm)
        assertEquals(0, noEntry.cooldownS)
        // A devices.json key or controller no longer decides: the graph does.
        val stale = bundled.byId("towerx")!!.let { it.copy(power = it.power!!.copy(key = "devices/old", controller = "old")) }
        assertEquals("devices/towerx-power", ZorgDevicesView.powerFor(towerx, stale)!!.key)
        assertNull(ZorgDevicesView.powerFor(model.member("nitro5")!!, bundled.byId("nitro5")))
        assertNull(ZorgDevicesView.powerFor(model.member("towerx-power")!!, bundled.byId("towerx-power")))
    }

    @Test fun livenessFromLivelinessKeyPresenceOrSelf() {
        val cards = ZorgDevicesView.sections(model, bundled).flatMap { it.cards }.associateBy { it.id }
        val tokens = mapOf("devices/towerx-power" to true)
        val board = ZorgDevicesView.liveSource(cards.getValue("towerx-power"), "s24", { tokens[it] }) { null }
        assertEquals(LiveSource(true, "liveliness devices/towerx-power"), board)
        val gone = ZorgDevicesView.liveSource(cards.getValue("towerx-power"), "", { false }) { true }
        assertEquals(false, gone.alive)
        val tower = ZorgDevicesView.liveSource(cards.getValue("towerx"), "", { null }) { if (it == "towerx") true else null }
        assertEquals(LiveSource(true, "presence vault/presence/towerx"), tower)
        assertEquals(LiveSource(true, "this phone"), ZorgDevicesView.liveSource(cards.getValue("s24"), "s24", { null }) { null })
        assertNull(ZorgDevicesView.liveSource(cards.getValue("box"), "", { null }) { null }.alive)
    }

    @Test fun newInZorgMatchesPresenceTokensWorkersAndCaps() {
        val n = ZorgDevicesView.newInZorg(
            model, bundled,
            presence = mapOf("nitro5" to true, "towerx" to false, "x4tab" to true),
            liveliness = mapOf(
                "devices/towerx-power" to true,     // a member's livelinessKey
                "devices/garage-door" to true,      // unknown board
                "devices/note4c" to true,           // devices/<member id>
                "vault/presence/x4tab" to true,     // presence: reported once, via the presence map
                "vault/workers/towerx-qwen" to true, // hosted worker
                "vault/workers/pi-whisper" to false, // unknown worker
            ),
            capsIds = listOf("nitro5", "nitro5-hub", "box-hub", "rpi5", "rpi5-hub"),
        ).associateBy { it.id }
        assertEquals(setOf("x4tab", "garage-door", "pi-whisper", "rpi5"), n.keys)
        assertEquals(listOf("presence"), n.getValue("x4tab").sources)
        assertEquals(true, n.getValue("x4tab").alive)
        assertEquals(listOf("liveliness devices/garage-door"), n.getValue("garage-door").sources)
        assertEquals(false, n.getValue("pi-whisper").alive)
        assertEquals(listOf("caps"), n.getValue("rpi5").sources)
        assertNull(n.getValue("rpi5").alive)
    }

    @Test fun registryOnlyEntriesShowAsNew() {
        val r = DeviceRegistry(1, bundled.devices + RegDevice("x4tab", "X4 tablet", RegDevice.KIND_PHONE, presence = "x4"))
        val n = ZorgDevicesView.newInZorg(model, r, mapOf("x4tab" to true), emptyMap(), emptyList())
        assertEquals(1, n.size)
        assertEquals("x4tab", n[0].id)
        assertEquals("X4 tablet", n[0].name)
        assertEquals(listOf("devices.json", "presence"), n[0].sources)
        assertEquals(true, n[0].alive)
    }

    @Test fun presenceOverrideOfAMemberIsNotNew() {
        val r = DeviceRegistry(1, listOf(RegDevice("s24", "S24", RegDevice.KIND_PHONE, presence = "s24ultra")))
        assertTrue(ZorgDevicesView.newInZorg(model, r, mapOf("s24ultra" to true), emptyMap(), emptyList()).isEmpty())
    }
}
