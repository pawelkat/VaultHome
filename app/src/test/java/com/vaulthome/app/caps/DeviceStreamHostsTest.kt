package com.vaulthome.app.caps

import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.ui.deviceCameraCaps
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class DeviceStreamHostsTest {
    private val live get() = CapsFixtures.res("xperia-m2-live-cameras.json")
    private val prefixes = """
        @prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
        @prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .
    """.trimIndent() + "\n"

    private fun src(raw: String, publisher: String = "xperia-m2") =
        CameraCapsBuilder.Source(publisher, CapsFixtures.parser().parse(CameraCredentials.sanitize(raw))!!)

    private fun stream(
        extra: String = "",
        hosts: List<String> = emptyList(),
        proxied: Boolean = false,
    ): CameraStreamInfo {
        val proxy = if (proxied) ""","proxiedBy":"vid:proxy"""" else ""
        val more = if (extra.isEmpty()) "" else ",$extra"
        val raw = """{"@graph":[
          {"@id":"vid:xperia-m2","@type":"Device","label":"Sony Xperia M2"},
          {"@id":"vid:proxy","@type":"Device","label":"Proxy phone"},
          {"@id":"vid:s","@type":"CameraStream","servedBy":"vid:xperia-m2"$proxy,
           "streamScheme":"rtsps","streamPort":8554,"streamPath":"/live"$more}
        ]}"""
        val h = mapOf(
            "xperia-m2" to hosts,
            "proxy" to listOf("proxy.example.ts.net"),
        )
        return CameraCapsBuilder.of(listOf(src(raw)), listOf("xperia-m2"), deviceHosts = h).streams.single()
    }

    @Test fun prefersMagicDnsThenTailnetIpThenLanIp() {
        val unusable = listOf("tcp/0.0.0.0:7447", "tcp/[::]:7447", "localhost", "tcp/127.0.0.1:7447", "tcp/127.0.0.2:7447", "tcp/[::1]:7447")
        val lan = "tcp/192.168.1.20:7447"
        val tailIp = "tcp/100.101.210.64:7447"
        val dns = "camera.example.ts.net"
        assertEquals("rtsps://camera.example.ts.net:8554/live", stream(hosts = unusable + listOf(lan, tailIp, dns)).address)
        assertEquals("rtsps://100.101.210.64:8554/live", stream(hosts = unusable + listOf(lan, tailIp)).address)
        assertEquals("rtsps://192.168.1.20:8554/live", stream(hosts = unusable + lan).address)
        assertNull(stream(hosts = unusable).openUrl)
        assertEquals(1, DeviceStreamHosts.rank("100.64.0.1"))
        assertEquals(4, DeviceStreamHosts.rank("100.128.0.1"))
    }

    @Test fun proxiedStreamUsesProxyHostWithoutFallingBackToServer() {
        val h = mapOf("xperia-m2" to listOf("server.example.ts.net"), "proxy" to listOf("proxy.example.ts.net"))
        val root = JSONObject(live)
        val g = root.getJSONArray("@graph")
        for (i in 0 until g.length()) {
            val n = g.getJSONObject(i)
            if (n.optString("@id").endsWith("/stream-eufy-e220-rtsp")) {
                n.put("streamScheme", "rtsp").put("streamPort", 8554).put("streamPath", "/eufy")
            }
        }
        val known = DeviceStreamHosts()
        known.ontology(prefixes + """
            vid:eufy-indoorcam-e220-1 a vault:Device, vault:Camera ; vault:lanAddress "192.168.1.30" .
            vid:xperia-m2 a vault:Device ; vault:tailnetName "xperia-m2-opole.tailf52603.ts.net" .
        """.trimIndent())
        val ui = CameraCapsBuilder.of(listOf(src(root.toString())), listOf("eufy-indoorcam-e220-1"), deviceHosts = known.map())
        assertEquals("rtsp://xperia-m2-opole.tailf52603.ts.net:8554/eufy", ui.cameras.single().streams.first().address)

        val onlyServer = DeviceStreamHosts().apply { add("eufy-indoorcam-e220-1", "192.168.1.30") }
        val missing = CameraCapsBuilder.of(listOf(src(root.toString())), listOf("eufy-indoorcam-e220-1"), deviceHosts = onlyServer.map())
            .cameras.single().streams.first()
        assertEquals("rtsp · port 8554 · /eufy", missing.address)
        assertEquals("No address known for Sony Xperia M2 LTE (D2303)", missing.addressNote)
        assertEquals("rtsps://proxy.example.ts.net:8554/live", stream(hosts = h.getValue("xperia-m2"), proxied = true).address)
    }

    @Test fun streamUrlAndStreamHostOverrideDeviceAddresses() {
        val hosts = listOf("device.example.ts.net")
        assertEquals("rtsps://explicit.example:8554/live", stream(""""streamHost":"explicit.example"""", hosts).address)
        val full = stream(""""streamUrl":"rtsp://admin:hunter2@full.example:554/cam?token=secret","streamHost":"explicit.example"""", hosts, proxied = true)
        assertEquals("rtsp://full.example:554/cam", full.address)
        assertFalse(full.toString().contains("hunter2"))
        assertFalse(full.toString().contains("secret"))
        val device = stream(hosts = listOf("http://admin:hunter2@192.168.1.4:8080/path"))
        assertEquals("rtsps://192.168.1.4:8554/live", device.address)
        assertFalse(device.toString().contains("hunter2"))
    }

    @Test fun liveFixtureUsesRecordedOntologyAddressAndNeverTheRouter() {
        val known = DeviceStreamHosts()
        for (f in listOf("devices.ttl", "sync.ttl")) known.ontology(File("src/main/assets/ontology/instances/$f").readText())
        assertEquals(listOf("n910c.tailf52603.ts.net"), known.map()["note4c"])

        fun main(h: Map<String, List<String>>): CameraStreamInfo =
            CameraCapsBuilder.of(listOf(src(live)), listOf("xperia-m2"), deviceHosts = h)
                .streams.first { it.id.endsWith("/stream-xperia-m2-rear-live") }

        val current = main(known.map())
        assertEquals("rtsps · port 8554 · /live", current.address)
        assertNull(current.openUrl)
        assertEquals("No address known for Sony Xperia M2 LTE (D2303)", current.addressNote)

        // The address recorded in the vault's Xperia SSH thread, as an ontology instance would publish it.
        known.ontology(prefixes + """vid:xperia-m2 a vault:Device ; vault:tailnetName "xperia-m2-opole.tailf52603.ts.net" .""")
        val resolved = main(known.map())
        assertEquals("rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live", resolved.address)
        assertEquals(resolved.address, resolved.openUrl)
        assertNull(resolved.addressNote)
    }

    @Test fun collectsRegistrySharedEndpointsAndOtherDevicesListeners() {
        val h = DeviceStreamHosts()
        h.shared("""{"routers":[{"id":"router","endpoint":"tcp/router.example.ts.net:7447"}],
            "devices":{"other":{"listen":["tcp/192.168.1.8:7447"]}}}""")
        assertEquals(listOf("router.example.ts.net"), h.map()["router"])
        assertEquals(listOf("192.168.1.8"), h.map()["other"])

        val registry = listOf(RegDevice(
            id = "xperia-m2", name = "Xperia", kind = "phone",
            endpoints = mapOf("lan" to "http://192.168.1.9:8082", "tailnet" to "https://100.100.1.2"),
        ))
        fun main(reg: List<RegDevice>, other: String? = null): CameraStreamInfo {
            val ev = linkedMapOf("xperia-m2" to CapsEvidence("xperia-m2", live, CapsSource.Zenoh, null))
            if (other != null) ev["mirror"] = CapsEvidence("mirror", other, CapsSource.Zenoh, null)
            return deviceCameraCaps(listOf("xperia-m2"), ev, registry = reg).streams
                .first { it.id.endsWith("/stream-xperia-m2-rear-live") }
        }
        assertEquals("rtsps://100.100.1.2:8554/live", main(registry).address)
        val other = """{"@graph":[{"@id":"vid:z","@type":"ZenohSession","hostedOn":"vid:xperia-m2",
            "listenEndpoints":["tcp/0.0.0.0:7447","tcp/other.example.ts.net:7447"],
            "connectEndpoints":["tcp/router.example.ts.net:7447"]}]}"""
        assertEquals("rtsps://other.example.ts.net:8554/live", main(registry, other).address)
        assertEquals("rtsps · port 8554 · /live", main(emptyList()).address)
    }
}
