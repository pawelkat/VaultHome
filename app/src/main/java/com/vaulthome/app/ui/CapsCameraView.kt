package com.vaulthome.app.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.caps.CameraCaps
import com.vaulthome.app.caps.CameraCapsBuilder
import com.vaulthome.app.caps.CameraCredentials
import com.vaulthome.app.caps.CameraLine
import com.vaulthome.app.caps.CameraStreamInfo
import com.vaulthome.app.caps.CapsDoc
import com.vaulthome.app.caps.DeviceStreamHostLoader
import com.vaulthome.app.caps.DeviceStreamHosts
import com.vaulthome.app.caps.CapsOntologyLoader
import com.vaulthome.app.caps.CapsParser
import com.vaulthome.app.caps.OntologyTerms
import com.vaulthome.app.caps.VaultOntologySource
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.zorg.ZorgMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Parsed camera documents shared by all device cards, so one reply is not parsed once per card. */
private object CameraDocCache {
    private data class Key(val raw: String, val terms: OntologyTerms)
    private val cache = object : LinkedHashMap<Key, CapsDoc?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, CapsDoc?>?) = size > 32
    }

    @Synchronized
    fun get(raw: String, terms: OntologyTerms): CapsDoc? {
        val key = Key(raw, terms)
        if (cache.containsKey(key)) return cache[key]
        val doc = CapsParser(terms, CapsOntologyLoader.bundledContext).parse(CameraCredentials.sanitize(raw))
        cache[key] = doc
        return doc
    }
}

private object HostDocCache {
    private val cache = object : LinkedHashMap<String, Map<String, List<String>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, List<String>>>?) = size > 32
    }

    @Synchronized
    fun get(raw: String): Map<String, List<String>> {
        cache[raw]?.let { return it }
        val h = DeviceStreamHosts()
        runCatching { h.caps(raw) }
        return h.map().also { cache[raw] = it }
    }
}

/** Recorded device addresses from the vault and bundled ontology, loaded off the main thread. */
@Composable
internal fun rememberStreamHosts(enabled: Boolean = true): Map<String, List<String>> {
    val ctx = LocalContext.current
    val hosts by produceState(DeviceStreamHostLoader.current(), enabled) {
        if (enabled) value = runCatching { DeviceStreamHostLoader.load(ctx) }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            emptyMap()
        }
    }
    return if (enabled) hosts else emptyMap()
}

internal fun deviceCameraCaps(
    devices: Collection<String>,
    evidence: Map<String, CapsEvidence>,
    terms: OntologyTerms = CapsOntologyLoader.bundledTerms,
    members: List<ZorgMember> = emptyList(),
    registry: List<RegDevice> = emptyList(),
    own: CapsDoc? = null,
    recordedHosts: Map<String, List<String>> = emptyMap(),
): CameraCaps {
    val sources = ArrayList<CameraCapsBuilder.Source>()
    val primary = devices.firstOrNull()
    if (own != null) sources += CameraCapsBuilder.Source(primary, own)
    val ordered = evidence.entries.sortedWith(
        compareBy<Map.Entry<String, CapsEvidence>>(
            { if (it.key in devices || it.value.device in devices) 0 else 1 },
            { if (it.value.stale) 1 else 0 },
        ),
    )
    for ((key, ev) in ordered) {
        if (ev.source == CapsSource.Registry || !CameraCapsBuilder.relevant(ev.rawJson)) continue
        val doc = CameraDocCache.get(ev.rawJson, terms) ?: continue
        sources += CameraCapsBuilder.Source(key, doc)
    }
    if (sources.isEmpty()) return CameraCaps()
    val hosts = DeviceStreamHosts()
    hosts.merge(recordedHosts)
    for (m in members) {
        hosts.add(m.id, m.tailnet)
        hosts.add(m.iri, m.tailnet)
    }
    for (r in registry) {
        val values = listOf("tailnet", "lan", "tailnetIp").mapNotNull { r.endpoints[it] } + listOfNotNull(r.chatProxy)
        for (v in values) {
            hosts.add(r.id, v)
            members.firstOrNull { it.id == r.id }?.let { hosts.add(it.iri, v) }
        }
    }
    // A proxy may publish no camera of its own; its listeners are still usable.
    for ((_, ev) in ordered.sortedBy { if (it.value.stale) 1 else 0 }) {
        if (ev.source != CapsSource.Registry) hosts.merge(HostDocCache.get(ev.rawJson))
    }
    return CameraCapsBuilder.of(sources, devices, terms, deviceHosts = hosts.map())
}

@Composable
internal fun DeviceCameraCaps(
    devices: List<String>,
    evidence: Map<String, CapsEvidence>,
    members: List<ZorgMember>,
    registry: List<RegDevice>,
): CameraCaps {
    val cameraEvidence = evidence.filterValues { it.source != CapsSource.Registry && CameraCapsBuilder.relevant(it.rawJson) }
    val ctx = LocalContext.current
    val hasCameras = cameraEvidence.isNotEmpty()
    val terms by produceState(CapsOntologyLoader.bundledTerms, hasCameras) {
        if (hasCameras) {
            val graph = (ctx.applicationContext as? VaultHomeApp)?.graph
            value = withContext(Dispatchers.IO) {
                runCatching {
                    CapsOntologyLoader.load(graph?.let { VaultOntologySource(ctx.applicationContext, it.store) }).terms
                }.getOrDefault(CapsOntologyLoader.bundledTerms)
            }
        }
    }
    val recordedHosts = rememberStreamHosts(hasCameras)
    val raws = evidence.mapValues { Triple(it.value.rawJson, it.value.stale, it.value.source) }
    return remember(devices, raws, terms, members, registry, recordedHosts) {
        if (cameraEvidence.isEmpty()) CameraCaps()
        else deviceCameraCaps(devices, evidence, terms, members, registry, recordedHosts = recordedHosts)
    }
}

@Composable
fun CapsCameraSection(data: CameraCaps, showHeading: Boolean = true) {
    if (data.isEmpty) return
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showHeading) Text("Cameras & streams", color = Ink, style = MaterialTheme.typography.titleSmall)
        data.cameras.forEach { camera ->
            Column(
                Modifier.fillMaxWidth()
                    .background(Color(0xFF141414), RoundedCornerShape(8.dp))
                    .border(1.dp, Color(0xFF333333), RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(camera.title, color = Ink, style = MaterialTheme.typography.titleSmall)
                camera.lines.forEach { CameraLineRow(it) }
                camera.streams.forEach { CameraStreamCard(it) }
            }
        }
        data.otherStreams.forEach { CameraStreamCard(it) }
    }
}

@Composable
private fun CameraLineRow(line: CameraLine) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(line.label, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.32f))
        Text(line.value, color = Ink, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.68f))
    }
}

@Composable
private fun CameraStreamCard(stream: CameraStreamInfo) {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxWidth()
            .border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(6.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stream.title, color = Ink, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            stream.stateLabel?.let { label ->
                val color = when (stream.state) {
                    "StreamObserved" -> Color(0xFF81C784)
                    "StreamPlanned" -> Color(0xFFE0A050)
                    else -> Muted
                }
                Text(
                    label,
                    color = color,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .background(color.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        stream.lines.forEach { CameraLineRow(it) }
        stream.address?.let { address ->
            Column(Modifier.fillMaxWidth()) {
                Text(if (stream.isFullUrl) "Stream URL" else "Stream endpoint", color = Muted, style = MaterialTheme.typography.labelSmall)
                val open = stream.openUrl
                val rowModifier = if (open != null) Modifier.fillMaxWidth().clickable(onClickLabel = "Open in external player") {
                    openStream(ctx, open)
                } else Modifier.fillMaxWidth()
                Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val url = stream.openUrl
                    if (url != null) {
                        Text(
                            address,
                            color = Color(0xFF80CBC4),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            textDecoration = TextDecoration.Underline,
                            modifier = Modifier.weight(1f).clickable(onClickLabel = "Open in external player") {
                                openStream(ctx, url)
                            },
                        )
                    } else {
                        SelectionContainer(Modifier.weight(1f)) {
                            Text(address, color = Ink, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                    Text(
                        "Copy",
                        color = Color(0xFF80CBC4),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clickable(onClickLabel = "Copy stream address") {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("stream", CameraCredentials.redact(address)))
                            Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
                        }.padding(vertical = 6.dp, horizontal = 4.dp),
                    )
                }
                if (!stream.isFullUrl && stream.addressNote != null) {
                    Text(stream.addressNote, color = Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

internal fun streamViewIntent(url: String): Intent? =
    if (CameraCapsBuilder.playable(url)) Intent(Intent.ACTION_VIEW, Uri.parse(url)) else null

private fun openStream(ctx: Context, url: String) {
    val intent = streamViewIntent(url) ?: return
    if (ctx is Application) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(intent) }.onFailure {
        Toast.makeText(ctx, "No app can open this stream", Toast.LENGTH_SHORT).show()
    }
}
