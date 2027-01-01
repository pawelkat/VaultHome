package com.vaulthome.app.caps

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCapsTest {
    private val live get() = CapsFixtures.res("xperia-m2-live-cameras.json")
    private val id = "https://pawelkat.github.io/vault-ontology/id/"

    private fun build(raw: String, device: String = "xperia-m2", publisher: String = "xperia-m2", hosts: Map<String, String> = emptyMap()): CameraCaps {
        val doc = CapsFixtures.parser().parse(CameraCredentials.sanitize(raw))!!
        return CameraCapsBuilder.of(listOf(CameraCapsBuilder.Source(publisher, doc)), listOf(device), hosts = hosts)
    }
    private fun value(lines: List<CameraLine>, label: String) = lines.firstOrNull { it.label == label }?.value

    @Test fun liveReplyShowsCamerasStreamsPlacesAndReleases() {
        val doc = CapsFixtures.parser().parse(live)!!
        val nodes = CapsRules.flatten(doc.nodes)
        assertEquals(15, nodes.size)
        val added = nodes.filter { n -> listOf("Camera", "CameraStream", "Place", "Software", "SoftwareRelease", "Device").any(n::hasType) }
        assertEquals(12, added.size)
        added.forEach { n ->
            assertTrue(n.title, n.types.all { it.known })
            n.fields.forEach { f -> assertTrue(n.title + ": " + f.key, f.known) }
        }
        assertTrue(CapsRules.evaluate(doc, CapsContext(device = "xperia-m2")).toString(),
            CapsRules.evaluate(doc, CapsContext(device = "xperia-m2")).isEmpty())

        val ui = build(live)
        assertEquals(listOf("Xperia M2 built-in rear camera", "eufy Solo IndoorCam E220 (T8410)"), ui.cameras.map { it.title })
        assertEquals(5, ui.streams.size)
        assertTrue(ui.otherStreams.isEmpty())
        val built = ui.cameras[0]
        assertEquals("Built-in camera · Sony Xperia M2 LTE (D2303)", value(built.lines, "Camera mount"))
        assertEquals("Opole", value(built.lines, "Located in"))
        assertEquals(3, built.streams.size)

        val s = built.streams.first { it.id == id + "stream-xperia-m2-rear-live" }
        assertEquals("RTSPS", value(s.lines, "Stream protocol"))
        assertEquals("Sony Xperia M2 LTE (D2303)", value(s.lines, "Served by"))
        assertEquals("Android IP Camera (com.github.digitallyrefined.androidipcamera) · 0.24.0", value(s.lines, "Software"))
        assertEquals("rtsps · port 8554 · /live", s.address)
        assertFalse(s.isFullUrl)
        assertNull("No host is advertised, so none is invented", s.openUrl)
        assertTrue(ui.streams.all { it.state == "StreamPlanned" && it.stateLabel == "Planned" })

        val eufy = ui.cameras[1]
        assertEquals("Standalone camera", value(eufy.lines, "Camera mount"))
        assertEquals("Opole › Pomarańczowa 7, Opole", value(eufy.lines, "Located in"))
        assertEquals("T8410 · P24", value(eufy.lines, "Model"))
        assertEquals(2, eufy.streams.size)
        eufy.streams.forEach {
            assertEquals("Sony Xperia M2 LTE (D2303)", value(it.lines, "Proxied by"))
            assertNull(it.address)
        }
    }

    @Test fun arrayTypesAreRecognizedAndStreamsAppearOnTheCameraDevice() {
        val doc = CapsFixtures.parser().parse(live)!!
        val eufy = CapsRules.flatten(doc.nodes).first { it.id == id + "eufy-indoorcam-e220-1" }
        assertTrue(eufy.hasType("Device"))
        assertTrue(eufy.hasType("Camera"))

        val ui = build(live, device = "eufy-indoorcam-e220-1")
        assertEquals(1, ui.cameras.size)
        assertEquals("eufy Solo IndoorCam E220 (T8410)", ui.cameras.single().title)
        assertEquals(2, ui.streams.size)
        assertTrue(build(live, device = "towerx").isEmpty)

        val custom = """{"schemaVersion":3,"@graph":[
          {"@id":"vid:cam","@type":["Device","Camera"],"deviceId":"cam","label":"Standalone"},
          {"@id":"vid:proxy-a","@type":"Device","label":"A"},
          {"@id":"vid:proxy-b","@type":"Device","label":"B"},
          {"@id":"vid:s","@type":["CameraStream"],"streamOf":"vid:cam","servedBy":"vid:cam","proxiedBy":["vid:proxy-a","vid:proxy-b"]}
        ]}"""
        for (d in listOf("cam", "proxy-a", "proxy-b")) {
            val r = build(custom, device = d, publisher = d)
            assertEquals(d, "Standalone", r.cameras.single().title)
            assertEquals(d, 1, r.streams.size)
            assertEquals("A, B", value(r.streams.single().lines, "Proxied by"))
        }
    }

    @Test fun optionalFieldsMayBeMissing() {
        val raw = """{"schemaVersion":3,"@graph":[
          {"@id":"vid:c","@type":"Camera","builtInto":"vid:xperia-m2"},
          {"@id":"vid:s","@type":"CameraStream","streamOf":"vid:c"},
          {"@id":"vid:orphan","@type":"CameraStream","streamOf":"vid:missing","servedBy":"vid:xperia-m2"}
        ]}"""
        val ui = build(raw)
        val c = ui.cameras.single()
        assertEquals("camera", c.title.lowercase())
        assertNull(value(c.lines, "Located in"))
        val s = c.streams.single()
        assertNull(s.address)
        assertNull(s.openUrl)
        assertNull(s.state)
        assertNull(s.stateLabel)
        assertTrue(s.lines.isEmpty())
        assertEquals("vid:orphan", ui.otherStreams.single().id)
        assertTrue(build("""{"schemaVersion":3,"@graph":[]}""").isEmpty)
    }

    @Test fun knownHostsProduceFullUrlsWithOptionalVideoDetails() {
        val root = JSONObject(live)
        val g = root.getJSONArray("@graph")
        for (i in 0 until g.length()) {
            val n = g.getJSONObject(i)
            if (n.optString("@id") == id + "stream-xperia-m2-rear-live") {
                n.put("streamState", "StreamObserved")
                n.put("streamResolution", "1920×1080")
                n.put("streamFps", 30)
                n.put("streamFormat", "H.264")
            }
        }
        val ui = build(root.toString(), hosts = mapOf("xperia-m2" to "camera.example.ts.net"))
        val s = ui.streams.first { it.id == id + "stream-xperia-m2-rear-live" }
        assertEquals("rtsps://camera.example.ts.net:8554/live", s.address)
        assertEquals(s.address, s.openUrl)
        assertTrue(s.isFullUrl)
        assertEquals("Observed", s.stateLabel)
        assertEquals("1920×1080 · 30 fps", value(s.lines, "Resolution / frame rate"))
        assertEquals("RTSPS · H.264", value(s.lines, "Stream protocol"))

        val releaseOnly = """{"@graph":[
          {"@id":"vid:sw","@type":"Software","label":"go2rtc"},
          {"@id":"vid:rel","@type":"SoftwareRelease","releaseOf":"vid:sw","softwareVersion":"1.9.9"},
          {"@id":"vid:s","@type":"CameraStream","servedBy":"vid:xperia-m2","streamRelease":"vid:rel"}
        ]}"""
        assertEquals("go2rtc · 1.9.9", value(build(releaseOnly).streams.single().lines, "Software"))
    }

    @Test fun credentialsAreRemovedAndUnsafeSchemesAreNotOpened() {
        val raw = """{"@graph":[
          {"@id":"vid:s","@type":"CameraStream","label":"Main","servedBy":"vid:xperia-m2",
           "streamUrl":"rtsp://admin:hunter2@192.0.2.5:554/live?token=abc123&channel=1","password":"hunter2"},
          {"@id":"vid:bad","@type":"CameraStream","servedBy":"vid:xperia-m2","streamUrl":"javascript://alert(1)/x"}
        ]}"""
        val clean = CameraCredentials.sanitize(raw)
        assertFalse(clean, clean.contains("hunter2"))
        assertFalse(clean, clean.contains("abc123"))
        assertFalse(clean, clean.contains("admin"))
        val ui = build(raw)
        val s = ui.streams.first { it.id == "vid:s" }
        assertEquals("rtsp://192.0.2.5:554/live?channel=1", s.address)
        assertNotNull(s.openUrl)
        assertNull(ui.streams.first { it.id == "vid:bad" }.openUrl)

        val original = live
        assertSame(original, CameraCredentials.sanitize(original))
    }

    @Test fun cyclicPlacesAndDuplicateDocumentsTerminate() {
        val raw = """{"@graph":[
          {"@id":"vid:a","@type":"Place","label":"A","withinPlace":"vid:b"},
          {"@id":"vid:b","@type":"Place","label":"B","withinPlace":"vid:a"},
          {"@id":"vid:c","@type":"Camera","builtInto":"vid:xperia-m2","locatedIn":"vid:a"},
          {"@id":"vid:s","@type":"CameraStream","streamOf":"vid:c"}
        ]}"""
        val doc = CapsFixtures.parser().parse(raw)!!
        val src = CameraCapsBuilder.Source("xperia-m2", doc)
        val ui = CameraCapsBuilder.of(listOf(src, src), listOf("xperia-m2"))
        assertEquals("B › A", value(ui.cameras.single().lines, "Located in"))
        assertEquals(1, ui.streams.size)
    }
}
