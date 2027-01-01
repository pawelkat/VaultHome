package com.vaulthome.app.zorg

import com.vaulthome.app.caps.CameraCatalog
import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.ui.DeviceTabIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

internal object DeviceHierarchyFixture {
    val prefixes = """
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix owl: <http://www.w3.org/2002/07/owl#> .
        @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
        @prefix zorg: <https://pawelkat.github.io/vault-ontology/zorg#> .
        @prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .
    """.trimIndent() + 10.toChar()

    fun file(path: String): String {
        val f = listOf(File(path), File("app", path), File("../app", path)).firstOrNull { it.isFile }
            ?: error("Missing " + path)
        return f.readText()
    }

    val bundledDocs: List<String> by lazy {
        listOf(
            file("src/main/assets/ontology/ontology/core.ttl"),
            file("src/main/assets/ontology/ontology/zorg.ttl"),
            file("src/main/resources/caps/cameras.ttl"),
        )
    }
    val bundled: DeviceClassHierarchy by lazy { DeviceClassHierarchy.parse(bundledDocs) }
}

class DeviceTabsTest {
    private val empty = DeviceRegistry(1, emptyList())
    private val base = ZorgFixtures.model.members.first()
    private val f = DeviceHierarchyFixture

    private fun card(id: String, natures: List<String> = emptyList(), roles: List<String> = emptyList()): DeviceCard {
        val m = base.copy(
            id = id, iri = Z.VID + id, label = id,
            natures = natures.map { ZorgClass(if (it == "Camera") Z.CAMERA else Z.ZORG + it, it) },
            roles = roles.map { ZorgClass(Z.ZORG + it, it) },
            types = emptyList(),
        )
        return ZorgDevicesView.card(m, empty)
    }

    @Test fun classHierarchyGivesSortedLabelledTabsAndHidesEmptyOnes() {
        val cards = listOf(
            card("p1", listOf("Phone"), listOf("RouterHost")),
            card("pc", listOf("Laptop")),
            card("esp", listOf("MicrocontrollerBoard")),
            card("unknown", listOf("SomethingNew")),
        )
        val tabs = DeviceTabs.build(cards, emptyList(), empty, hierarchy = f.bundled)
        assertEquals(
            listOf("All 4", "Computing device 2", "Embedded device 1", "Zorg member 1"),
            tabs.map { it.label },
        )
        assertEquals(
            setOf(Z.VAULT + "InventoryItem", Z.ZORG + "ComputingDevice", Z.ZORG + "EmbeddedDevice", Z.ZORG + "ZorgMember"),
            f.bundled.tabClasses().filterNot { it.cameraFallback }.map { it.iri }.toSet(),
        )
        assertTrue(tabs.none { it.title == "Inventory item" })
        assertEquals(listOf("All 0"), DeviceTabs.build(emptyList(), emptyList(), empty, hierarchy = f.bundled).map { it.label })
    }

    @Test fun cameraOutsideDeviceHierarchyUsesMarkedFallbackUntilOntologyDeclaresIt() {
        assertFalse(f.bundled.isA(listOf(Z.CAMERA), Z.VAULT + "Device"))
        val fallback = f.bundled.tabClasses().single { it.iri == Z.CAMERA }
        assertEquals("camera", fallback.label)
        assertTrue(fallback.cameraFallback)

        val fixed = DeviceClassHierarchy.parse(f.bundledDocs + (f.prefixes + "vault:Camera rdfs:subClassOf vault:Device ."))
        val camera = fixed.tabClasses().single { it.iri == Z.CAMERA }
        assertFalse(camera.cameraFallback)
        assertTrue(camera.camera)

        val tabs = DeviceTabs.build(listOf(card("cam", listOf("Camera"))), emptyList(), empty, hierarchy = fixed)
        assertEquals(listOf("All 1", "camera 1"), tabs.map { it.label })
    }

    @Test fun matchesTransitiveSubclassesAndAnyOfSeveralTypes() {
        val extra = f.prefixes + "zorg:FoldingPhone rdfs:subClassOf zorg:Phone . zorg:SpecialPhone rdfs:subClassOf zorg:FoldingPhone . zorg:Loop rdfs:subClassOf zorg:Loop ."
        val h = DeviceClassHierarchy.parse(f.bundledDocs + extra)
        val c = card("multi")
        val withTypes = c.copy(member = c.member.copy(types = listOf(Z.ZORG + "SpecialPhone", Z.ZORG + "MicrocontrollerBoard")))
        val tabs = DeviceTabs.build(
            listOf(withTypes), emptyList(), empty, hierarchy = h,
            deviceTypes = mapOf("new" to setOf(Z.ZORG + "Laptop")),
        )
        assertEquals(listOf("multi"), tabs.single { it.title == "Computing device" }.cards.map { it.id })
        assertEquals(listOf("multi"), tabs.single { it.title == "Embedded device" }.cards.map { it.id })

        val foreign = c.copy(member = c.member.copy(types = listOf("https://example.org/Phone")))
        assertEquals(listOf("All 1"), DeviceTabs.build(listOf(foreign), emptyList(), empty, hierarchy = h).map { it.label })

        val newcomers = DeviceTabs.build(
            emptyList(), listOf(NewInZorg("new", listOf("presence"), null)), empty, hierarchy = h,
            deviceTypes = mapOf("new" to setOf(Z.ZORG + "Laptop")),
        )
        assertEquals(listOf("new"), newcomers.single { it.title == "Computing device" }.newcomers.map { it.id })
    }

    @Test fun devicesHostingServingOrProxyingCamerasCountAsCameras() {
        val ttl = """
            vid:phone a zorg:Phone .
            vid:server a zorg:Server .
            vid:proxy a zorg:Server .
            vid:built-in a vault:Camera ; vault:builtInto vid:phone .
            vid:stream a vault:CameraStream ; vault:streamOf vid:other-camera ;
                vault:servedBy vid:server ; vault:proxiedBy vid:proxy .
            vid:unrelated a zorg:Laptop .
        """
        val types = LinkedHashMap<String, Set<String>>()
        val cs = CameraCatalog.build(CameraCatalog.ontology(listOf(f.prefixes + ttl)), emptyMap(), deviceTypes = types)
        val cards = listOf(
            card("phone", listOf("Phone")),
            card("server", listOf("Server")),
            card("proxy", listOf("Server")),
            card("unrelated", listOf("Laptop")),
        )
        val tabs = DeviceTabs.build(cards, emptyList(), empty, cameras = cs, hierarchy = f.bundled, deviceTypes = types)
        val tab = tabs.single { it.classIri == Z.CAMERA }
        assertEquals(setOf(Z.VID + "built-in", Z.VID + "other-camera"), tab.cameras!!.map { CameraIds.full(it.id) }.toSet())
        assertEquals(listOf("phone", "server", "proxy"), tab.cards.map { it.id })
        assertEquals(5, tab.count)
        assertEquals(4, tabs.single { it.title == "Computing device" }.count)
    }

    @Test fun newlyAddedOntologyClassCreatesANewTab() {
        val c = card("tv").let { it.copy(member = it.member.copy(types = listOf(Z.VAULT + "SmartTv"))) }
        assertEquals(listOf("All 1"), DeviceTabs.build(listOf(c), emptyList(), empty, hierarchy = f.bundled).map { it.label })

        val added = f.prefixes + """
            vault:Television a owl:Class ; rdfs:subClassOf vault:Device ; rdfs:label "Television"@en ; rdfs:label "Fernseher"@de .
            vault:SmartTv a owl:Class ; rdfs:subClassOf vault:Television .
        """
        val h = DeviceClassHierarchy.parse(listOf(f.prefixes + added) + f.bundledDocs)
        val tabs = DeviceTabs.build(listOf(c, card("p", listOf("Phone"))), emptyList(), empty, hierarchy = h)
        assertEquals(listOf("All 2", "Computing device 1", "Television 1"), tabs.map { it.label })
        assertEquals(DeviceTabIcons.fallback, DeviceTabIcons.forClass(Z.VAULT + "Television"))
    }

    @Test fun vaultLabelsAndHierarchyTakePrecedenceOverBundledFallback() {
        val vault = mapOf(
            "Ontology/ontology/zorg.ttl" to (f.prefixes + """
                zorg:Phone rdfs:subClassOf vault:Device ; rdfs:label "Handset" .
            """),
        )
        val bundled = listOf(
            "zorg.ttl" to (f.prefixes + """zorg:Computer rdfs:subClassOf vault:Device ; rdfs:label "Computer" ."""),
            "core.ttl" to (f.prefixes + """vault:Sensor rdfs:subClassOf vault:Device ; rdfs:label "Sensor" ."""),
        )
        val selected = com.vaulthome.app.caps.hierarchyDocuments(vault, bundled)
        val h = DeviceClassHierarchy.parse(selected)
        assertEquals(listOf("Handset", "Sensor"), h.tabClasses().filterNot { it.cameraFallback }.map { it.label })

        val fallback = DeviceClassHierarchy.parse(com.vaulthome.app.caps.hierarchyDocuments(emptyMap(), bundled))
        assertEquals(listOf("Computer", "Sensor"), fallback.tabClasses().filterNot { it.cameraFallback }.map { it.label })
    }

    @Test fun hiddenDevicesStayHiddenAndMissingSelectionReturnsToAll() {
        val model = ZorgFixtures.model
        val hidden = DeviceRegistry(1, listOf(RegDevice("s24", "S24", RegDevice.KIND_PHONE, hidden = true)))
        val cards = ZorgDevicesView.sections(model, hidden).flatMap { it.cards }
        val tabs = DeviceTabs.build(cards, emptyList(), hidden, hierarchy = f.bundled)
        assertEquals(model.members.size - 1, tabs.first().count)
        assertEquals(false, tabs.any { t -> t.cards.any { it.id == "s24" } })
        assertEquals(0, DeviceTabs.indexOf(tabs, "removed"))
        assertTrue(tabs.drop(1).all { it.count > 0 })
    }

    private object CameraIds {
        fun full(id: String) = Z.VID + com.vaulthome.app.caps.CameraCapsBuilder.normalize(id)
    }

}
