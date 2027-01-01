package com.vaulthome.app.caps

import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.zorg.DeviceCard
import com.vaulthome.app.zorg.DeviceTabs
import com.vaulthome.app.zorg.NewInZorg
import com.vaulthome.app.zorg.Z
import com.vaulthome.app.zorg.ZorgClass
import com.vaulthome.app.zorg.ZorgDevicesView
import com.vaulthome.app.zorg.ZorgFixtures
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal object CameraCatalogFixture {
    val ttl = """
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
        @prefix zorg: <https://pawelkat.github.io/vault-ontology/zorg#> .
        @prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .
        vid:xperia-m2 a vault:Device, zorg:Phone ; rdfs:label "Sony Xperia M2 LTE (D2303)" ;
            vault:deviceId "xperia-m2" ; vault:tailnetName "xperia-m2-opole.tailf52603.ts.net" ; vault:lanIp "192.168.1.20" .
        vid:xperia-m2-rear-camera a vault:Camera ; rdfs:label "Xperia M2 built-in rear camera" ; vault:builtInto vid:xperia-m2 .
        vid:stream-xperia-m2-rear-live-sub a vault:CameraStream ; rdfs:label "Sub" ;
            vault:streamOf vid:xperia-m2-rear-camera ; vault:streamProtocol vault:ProtocolRtsps ;
            vault:streamScheme "rtsps" ; vault:streamPort 8554 ; vault:streamPath "/live/sub" ;
            vault:servedBy vid:xperia-m2 ; vault:streamState vault:StreamPlanned .
        vid:stream-xperia-m2-rear-live a vault:CameraStream ; rdfs:label "Main" ;
            vault:streamOf vid:xperia-m2-rear-camera ; vault:streamProtocol vault:ProtocolRtsps ;
            vault:streamScheme "rtsps" ; vault:streamPort 8554 ; vault:streamPath "/live" ;
            vault:servedBy vid:xperia-m2 ; vault:streamState vault:StreamPlanned .
        vid:stream-xperia-m2-rear-onvif a vault:CameraStream ; rdfs:label "Xperia ONVIF" ;
            vault:streamOf vid:xperia-m2-rear-camera ; vault:streamProtocol vault:ProtocolOnvif ;
            vault:servedBy vid:xperia-m2 ; vault:streamState vault:StreamPlanned .
        vid:eufy-indoorcam-e220-1 a vault:Device, vault:Camera ; rdfs:label "eufy Solo IndoorCam E220 (T8410)" ;
            vault:deviceId "eufy-indoorcam-e220-1" .
        vid:stream-eufy-e220-rtsp a vault:CameraStream ; rdfs:label "Eufy RTSP" ;
            vault:streamOf vid:eufy-indoorcam-e220-1 ; vault:streamProtocol vault:ProtocolRtsp ;
            vault:servedBy vid:eufy-indoorcam-e220-1 ; vault:proxiedBy vid:xperia-m2 ; vault:streamState vault:StreamPlanned .
    """.trimIndent()

    fun evidence(edit: (JSONObject) -> Unit = {}, stale: Boolean = false): Map<String, CapsEvidence> {
        val o = JSONObject(CapsFixtures.res("xperia-m2-live-cameras.json"))
        edit(o)
        return mapOf("xperia-m2" to CapsEvidence("xperia-m2", o.toString(), CapsSource.Zenoh, 1000L, stale = stale))
    }

    fun xperia(o: JSONObject, state: String) {
        val g = o.getJSONArray("@graph")
        for (i in 0 until g.length()) {
            val n = g.getJSONObject(i)
            val id = n.optString("@id")
            if (id.endsWith("stream-xperia-m2-rear-live") || id.endsWith("stream-xperia-m2-rear-live-sub")) {
                val sub = id.endsWith("-sub")
                n.put("streamState", state)
                n.put("streamWidth", if (sub) 640 else 1280)
                n.put("streamHeight", if (sub) 360 else 720)
                n.put("codec", "H.264")
            }
        }
    }
}

class CameraCatalogTest {
    private val f = CameraCatalogFixture
    private val empty = DeviceRegistry(1, emptyList())
    private fun ontology() = CameraCatalog.ontology(listOf(f.ttl))
    private fun id(s: String) = VAULT_ID_NS + s

    private fun card(id: String, nature: String): DeviceCard {
        val base = ZorgFixtures.model.members.first()
        val m = base.copy(
            id = id, iri = Z.VID + id, label = id,
            natures = listOf(ZorgClass(if (nature == "Camera") Z.CAMERA else Z.ZORG + nature, nature)),
            roles = emptyList(),
            types = emptyList(),
        )
        return ZorgDevicesView.card(m, empty)
    }

    @Test fun listsHostedAndStandaloneCamerasFromOntologyWithoutCaps() {
        val c = CameraCatalog.build(ontology(), emptyMap())
        assertEquals(listOf(id("xperia-m2-rear-camera"), id("eufy-indoorcam-e220-1")), c.map { it.id })
        assertEquals("Sony Xperia M2 LTE (D2303)", c[0].host)
        assertEquals("eufy Solo IndoorCam E220 (T8410)", c[1].host)
        assertEquals(listOf("Sony Xperia M2 LTE (D2303)"), c[1].proxies)
        assertEquals(listOf("Main", "Sub", "ONVIF"), c[0].streams.map { it.kind })
        assertEquals(
            listOf(
                "rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live",
                "rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live/sub",
            ),
            c[0].streams.mapNotNull { it.info.openUrl },
        )
        assertTrue(c.all { it.status == CameraStatus.Planned })
        assertEquals(null, c[1].streams.single().info.openUrl)
        assertEquals(setOf("xperia-m2", "eufy-indoorcam-e220-1"), CameraCatalog.devicesToQuery(ontology()).toSet())
    }

    @Test fun cameraTabCountsEachCameraOnceAndIncludesItsHost() {
        val h = com.vaulthome.app.zorg.DeviceHierarchyFixture.bundled
        val blank = DeviceTabs.build(emptyList(), emptyList(), empty, cameras = emptyList(), hierarchy = h)
        assertEquals(listOf("All 0"), blank.map { it.label })

        val c = CameraCatalog.build(ontology(), f.evidence())
        val cards = listOf(
            card("xperia-m2", "Phone"),
            card("eufy-indoorcam-e220-1", "Camera"),
            card("esp", "MicrocontrollerBoard"),
        )
        val tabs = DeviceTabs.build(cards, emptyList(), empty, cameras = c, hierarchy = h)
        assertEquals(listOf("All 3", "camera 3", "Computing device 1", "Embedded device 1"), tabs.map { it.label })
        assertEquals(listOf("xperia-m2"), tabs[1].cards.map { it.id })
        assertEquals(2, tabs[1].cameras!!.size)
        assertEquals(listOf("xperia-m2"), tabs[2].cards.map { it.id })

        val more = DeviceTabs.build(
            listOf(card("other-cam", "Camera")),
            listOf(NewInZorg("old-cam", listOf("presence"), null)),
            empty,
            cameras = c,
            hierarchy = h,
            deviceTypes = mapOf("old-cam" to setOf(Z.CAMERA)),
        )
        val tab = more.single { it.classIri == Z.CAMERA }
        assertEquals(4, tab.count)
        assertEquals(listOf("other-cam"), tab.cards.map { it.id })
        assertEquals(listOf("old-cam"), tab.newcomers.map { it.id })
    }

    @Test fun liveCapsProvideStatusResolutionAndCodec() {
        val ev = f.evidence({ f.xperia(it, "StreamObserved") })
        val c = CameraCatalog.build(ontology(), ev)
        assertEquals(2, c.size)
        assertEquals(CameraStatus.Live, c[0].status)
        assertEquals("1280 × 720", c[0].streams[0].info.resolution)
        assertEquals("H.264", c[0].streams[0].info.codec)
        assertEquals("640 × 360", c[0].streams[1].info.resolution)
        assertEquals("rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live", c[0].streams[0].info.openUrl)
        assertEquals(CameraStatus.Planned, c[1].status)

        assertEquals(CameraStatus.Offline, CameraCatalog.build(ontology(), f.evidence({ f.xperia(it, "StreamObserved") }, stale = true))[0].status)
        assertEquals(CameraStatus.Offline, CameraCatalog.build(ontology(), ev, alive = mapOf("xperia-m2" to false))[0].status)
        assertEquals(CameraStatus.Offline, CameraCatalog.build(ontology(), f.evidence({ f.xperia(it, "StreamOffline") }))[0].status)
    }

    @Test fun capsOnlyCamerasAndOrphanStreamsAreIncluded() {
        val caps = CameraCatalog.build(CameraCatalog.ontology(emptyList()), f.evidence())
        assertEquals(2, caps.size)

        val raw = """
            {"@graph":[
              {"@id":"vid:proxy-stream","@type":"CameraStream","label":"Proxy stream","streamOf":"vid:missing-camera",
               "proxiedBy":"vid:xperia-m2","streamScheme":"rtsps","streamPort":8554,"streamPath":"/door/live","streamState":"StreamObserved"},
              {"@id":"vid:loose-stream","@type":"CameraStream","label":"Loose stream",
               "streamUrl":"rtsp://user:secret@camera.example/live","streamState":"StreamObserved"}
            ]}
        """.trimIndent()
        val hosts = mapOf("xperia-m2" to listOf("192.168.1.20"))
        val c = CameraCatalog.build(
            CameraCatalog.ontology(emptyList()),
            mapOf("xperia-m2" to CapsEvidence("xperia-m2", raw, CapsSource.Zenoh, 1000L)),
            recordedHosts = hosts,
        )
        assertEquals(2, c.size)
        assertEquals(id("missing-camera"), c[0].id)
        assertEquals("rtsp://camera.example/live", c[1].streams.single().info.openUrl)
        assertTrue(c.flatMap { it.streams }.any { it.info.openUrl == "rtsps://192.168.1.20:8554/door/live" })
        assertFalse(c.toString().contains("secret"))
    }

    @Test fun vaultOntologyWinsOverBundledAndRegistryEvidenceIsIgnored() {
        val bundled = f.ttl
            .replace("Xperia M2 built-in rear camera", "Bundled camera name")
            .replace("xperia-m2-opole.tailf52603.ts.net", "bundled.example.ts.net")
        val c = CameraCatalog.build(CameraCatalog.ontology(listOf(f.ttl, bundled)), emptyMap())
        assertEquals("Xperia M2 built-in rear camera", c[0].name)
        assertEquals("rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live", c[0].streams[0].info.openUrl)

        val registry = mapOf("xperia-m2" to f.evidence().getValue("xperia-m2").copy(source = CapsSource.Registry))
        assertTrue(CameraCatalog.build(CameraCatalog.ontology(emptyList()), registry).isEmpty())
    }

    @Test fun supportsCameraSubclassesAndIgnoresClassDefinitions() {
        val ttl = """
            @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
            @prefix owl: <http://www.w3.org/2002/07/owl#> .
            @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
            @prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .
            vault:Camera a owl:Class .
            vault:DoorCamera a owl:Class ; rdfs:subClassOf vault:Camera .
            vid:door a vault:DoorCamera ; rdfs:label "Front door" ; vault:builtInto vid:phone .
        """.trimIndent()
        val c = CameraCatalog.build(CameraCatalog.ontology(listOf(ttl)), emptyMap())
        assertEquals(listOf("Front door"), c.map { it.name })
        assertEquals("phone", c.single().host)
        assertEquals(CameraStatus.Offline, c.single().status)
    }
}
