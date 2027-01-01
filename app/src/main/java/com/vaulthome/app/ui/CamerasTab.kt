package com.vaulthome.app.ui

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.caps.CameraCatalog
import com.vaulthome.app.caps.CameraCatalogLoader
import com.vaulthome.app.caps.CameraStatus
import com.vaulthome.app.caps.CapsOntologyLoader
import com.vaulthome.app.caps.CatalogCamera
import com.vaulthome.app.caps.CatalogStream
import com.vaulthome.app.caps.DeviceStreamHostLoader
import com.vaulthome.app.caps.OntologyTerms
import com.vaulthome.app.caps.VaultOntologySource
import com.vaulthome.app.devices.RegDevice
import com.vaulthome.app.zorg.ZorgMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class CameraCatalogState(
    val cameras: List<CatalogCamera> = emptyList(),
    val queryDevices: List<String> = emptyList(),
    val loading: Boolean = true,
    val deviceTypes: Map<String, Set<String>> = emptyMap(),
    val hierarchy: com.vaulthome.app.zorg.DeviceClassHierarchy = com.vaulthome.app.zorg.DeviceClassHierarchy.EMPTY,
)

private class CameraSources(
    val ontology: CameraCatalog.Ontology,
    val terms: OntologyTerms,
    val hosts: Map<String, List<String>>,
)

@Composable
internal fun rememberCameraCatalog(
    evidence: Map<String, CapsEvidence>,
    alive: Map<String, Boolean>,
    members: List<ZorgMember>,
    registry: List<RegDevice>,
): CameraCatalogState {
    val ctx = LocalContext.current
    var sources by remember { mutableStateOf<CameraSources?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            sources = withContext(Dispatchers.IO) {
                val graph = (ctx.applicationContext as? VaultHomeApp)?.graph
                CameraSources(
                    ontology = loadOr(CameraCatalog.ontology(emptyList())) { CameraCatalogLoader.load(ctx) },
                    terms = loadOr(CapsOntologyLoader.bundledTerms) {
                        CapsOntologyLoader.load(graph?.let { VaultOntologySource(ctx.applicationContext, it.store) }).terms
                    },
                    hosts = loadOr(emptyMap()) { DeviceStreamHostLoader.load(ctx) },
                )
            }
            delay(15_000)
        }
    }
    val src = sources
    val raws = evidence.mapValues { listOf(it.value.rawJson, it.value.stale.toString(), it.value.source.name, it.value.device) }
    val state by produceState(CameraCatalogState(), src, raws, alive, members, registry) {
        if (src != null) {
            value = withContext(Dispatchers.Default) {
                val types = LinkedHashMap<String, Set<String>>()
                val cameras = loadOr(emptyList()) {
                    CameraCatalog.build(src.ontology, evidence, alive, src.terms, members, registry, src.hosts, types)
                }
                CameraCatalogState(cameras, CameraCatalog.devicesToQuery(src.ontology), loading = false, deviceTypes = types, hierarchy = src.ontology.hierarchy)
            }
        }
    }
    return state
}

private suspend fun <T> loadOr(fallback: T, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    fallback
}

@Composable
internal fun CamerasTabContent(cameras: List<CatalogCamera>, loading: Boolean = false, empty: Boolean = cameras.isEmpty()) {
    if (cameras.isEmpty() && empty) {
        Text(
            if (loading) "Loading cameras…" else "No cameras in the vault ontology or in device caps.",
            color = Muted,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 12.dp),
        )
    }
    cameras.forEach { camera ->
        key(camera.id) {
            Column(
                Modifier.fillMaxWidth()
                    .background(Color(0xFF141414), RoundedCornerShape(8.dp))
                    .border(1.dp, Color(0xFF333333), RoundedCornerShape(8.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(camera.name, color = Ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    CameraStatusBadge(camera.status)
                }
                Text(
                    "Host: " + camera.host + if (camera.proxies.isNotEmpty()) " · via " + camera.proxies.joinToString(", ") else "",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (camera.streams.isEmpty()) {
                    Text("No streams recorded", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                camera.streams.forEach { s -> key(s.info.id) { CatalogStreamRow(camera.id, s) } }
            }
        }
    }
}

@Composable
private fun CameraStatusBadge(status: CameraStatus) {
    val color = when (status) {
        CameraStatus.Live -> Color(0xFF81C784)
        CameraStatus.Planned -> Color(0xFFE0A050)
        CameraStatus.Offline -> Muted
    }
    Text(
        status.label,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun CatalogStreamRow(cameraId: String, item: CatalogStream) {
    val ctx = LocalContext.current
    val s = item.info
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
            val prefix = when (item.kind) {
                "Main" -> "Main stream"
                "Sub" -> "Sub stream"
                else -> "ONVIF"
            }
            Text(
                if (item.kind == "ONVIF") s.title else prefix,
                color = Ink,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            CameraStatusBadge(item.status)
        }
        if (item.kind != "ONVIF") {
            val protocol = s.protocol
            val details = listOfNotNull(
                s.resolution,
                s.codec,
                protocol?.takeIf { s.codec == null },
            ).filter { it.isNotBlank() }.distinct()
            Text(
                details.joinToString(" · ").ifEmpty { "Resolution and codec not recorded" },
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        val address = s.address
        if (address != null) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Color(0xFF0A0A0A), RoundedCornerShape(4.dp))
                    .padding(start = 8.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val open = s.openUrl
                if (open != null) {
                    Text(
                        address,
                        color = Color(0xFF80CBC4),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        textDecoration = TextDecoration.Underline,
                        modifier = Modifier.weight(1f)
                            .clickable(onClickLabel = "Open stream") { StreamIntents.open(ctx, cameraId, open) }
                            .padding(vertical = 8.dp),
                    )
                } else {
                    SelectionContainer(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(address, color = Ink, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
                Text(
                    "Copy",
                    color = Color(0xFF80CBC4),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.clickable(onClickLabel = "Copy stream address") {
                        StreamIntents.copy(ctx, address)
                    }.padding(vertical = 8.dp, horizontal = 4.dp),
                )
            }
        }
        if (!s.isFullUrl) {
            val note = s.addressNote ?: if (item.kind != "ONVIF" && address == null) "No stream URL recorded" else null
            if (note != null) Text(note, color = Muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}
