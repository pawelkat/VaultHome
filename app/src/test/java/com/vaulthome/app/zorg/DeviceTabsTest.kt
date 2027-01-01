package com.vaulthome.app.zorg

import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.devices.RegDevice
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceTabsTest {
    private val empty = DeviceRegistry(1, emptyList())
    private val base = ZorgFixtures.model.members.first()

    private fun card(id: String, natures: List<String> = emptyList(), roles: List<String> = emptyList(), registry: DeviceRegistry = empty): DeviceCard {
        val m = base.copy(
            id = id, iri = Z.VID + id, label = id,
            natures = natures.map { ZorgClass(if (it == "Camera") Z.CAMERA else Z.ZORG + it, it) },
            roles = roles.map { ZorgClass(Z.ZORG + it, it) },
        )
        return ZorgDevicesView.card(m, registry)
    }

    @Test fun groupsByOntologyNatureWithAllFirstAndCounts() {
        val cards = listOf(
            card("p1", listOf("Phone"), listOf("RouterHost")),
            card("p2", listOf("Phone")),
            card("pc", listOf("Laptop")),
            card("server", listOf("Server")),
            card("cam", listOf("Camera")),
            card("esp", listOf("MicrocontrollerBoard")),
            card("unknown", listOf("SomethingNew")),
            card("none"),
        )
        val tabs = DeviceTabs.build(cards, emptyList(), empty)
        assertEquals(
            listOf("All 8", "Phones 2", "Computers 2", "Cameras 1", "Embedded devices 1", "Other 2"),
            tabs.map { it.label },
        )
        assertEquals(listOf("unknown", "none"), tabs.last().cards.map { it.id })
        assertEquals(cards.size, tabs.drop(1).sumOf { it.count })
    }

    @Test fun fallsBackToRegistryAndRolesOnlyWithoutNature() {
        val reg = DeviceRegistry(1, listOf(RegDevice("r", "R", RegDevice.KIND_PC)))
        assertEquals(DeviceType.Computers, DeviceTabs.typeOf(card("r", registry = reg)))
        assertEquals(DeviceType.Phones, DeviceTabs.typeOf(card("r", listOf("Phone"), registry = reg)))
        assertEquals(DeviceType.Routers, DeviceTabs.typeOf(card("router", roles = listOf("RouterHost"))))
        assertEquals(DeviceType.Workers, DeviceTabs.typeOf(card("worker", roles = listOf("WorkerHost"))))
        assertEquals(DeviceType.Other, DeviceTabs.typeOf(card("client", roles = listOf("ZorgClient"))))
    }

    @Test fun includesNewcomersAndEveryDeviceOnce() {
        val reg = DeviceRegistry(1, listOf(RegDevice("old-pc", "Old PC", RegDevice.KIND_PC)))
        val news = listOf(
            NewInZorg("old-pc", listOf("devices.json"), null),
            NewInZorg("worker", listOf("worker token vault/workers/worker"), true),
            NewInZorg("mystery", listOf("presence"), true),
        )
        val tabs = DeviceTabs.build(listOf(card("p", listOf("Phone"))), news, reg)
        assertEquals(listOf("All 4", "Phones 1", "Computers 1", "Workers 1", "Other 1"), tabs.map { it.label })
        assertEquals(listOf("mystery"), tabs.last().newcomers.map { it.id })
    }

    @Test fun hiddenDevicesStayHiddenAndMissingSelectionReturnsToAll() {
        val model = ZorgFixtures.model
        val hidden = DeviceRegistry(1, listOf(RegDevice("s24", "S24", RegDevice.KIND_PHONE, hidden = true)))
        val cards = ZorgDevicesView.sections(model, hidden).flatMap { it.cards }
        val tabs = DeviceTabs.build(cards, emptyList(), hidden)
        assertEquals(model.members.size - 1, tabs.first().count)
        assertEquals(false, tabs.any { t -> t.cards.any { it.id == "s24" } })
        assertEquals("Phones", tabs[DeviceTabs.indexOf(tabs, "Phones")].key)
        assertEquals(0, DeviceTabs.indexOf(tabs, "Cameras"))
        val blank = DeviceTabs.build(emptyList(), emptyList(), empty)
        assertEquals(listOf("All 0"), blank.map { it.label })
    }
}
