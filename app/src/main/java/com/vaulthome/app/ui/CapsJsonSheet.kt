package com.vaulthome.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.vaulthome.app.ask.ProviderHealth
import com.vaulthome.app.caps.CapsContext
import com.vaulthome.app.caps.CapsOntologyLoader
import com.vaulthome.app.caps.VaultOntologySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsJson
import com.vaulthome.app.ask.CapsSource
import com.vaulthome.app.ask.ProviderMonitor
import com.vaulthome.app.ask.ProviderRouting

/**
 * Dialog showing the exact raw caps payload (pretty-printed, monospace, selectable) plus source and age.
 * Synthesized fallbacks also show the underlying /health and /props bodies; devices.json shows the entry.
 */
@Composable
fun CapsJsonSheet(device: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val ps by ProviderMonitor.state.collectAsStateWithLifecycle()
    val registry = (ctx.applicationContext as? VaultHomeApp)
        ?.graph?.deviceRegistry?.state?.value?.registry?.devices
        ?: emptyList()
    // Ask for a fresh copy when the sheet opens, so it does not keep showing an older one.
    androidx.compose.runtime.LaunchedEffect(device) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ProviderMonitor.refresh(device) }
    }
    val ev = ps.evidence[device] ?: ProviderMonitor.evidenceFor(device, registry)
    val hubEv = ps.evidence[device + ProviderMonitor.HUB_SUFFIX]?.takeIf { !device.endsWith(ProviderMonitor.HUB_SUFFIX) }
    val fallbackCameras = ev == null || ev.source == CapsSource.Registry
    val recordedHosts = rememberStreamHosts(fallbackCameras)
    val cameraData = remember(device, ps.evidence, recordedHosts) {
        if (!fallbackCameras) null else deviceCameraCaps(
            listOf(device), ps.evidence, registry = registry,
            members = (ctx.applicationContext as? VaultHomeApp)?.graph?.zorg?.state?.value?.members.orEmpty(),
            recordedHosts = recordedHosts,
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Caps · ${hostLabel(device, registry)}") },
        text = {
            if (ev != null && !(ev.source == CapsSource.Registry && cameraData != null && !cameraData.isEmpty)) CapsSheetContent(device, ev, hubEv)
            else if (cameraData != null && !cameraData.isEmpty) Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { CapsCameraSection(cameraData) }
            else Text("No caps document for $device yet.", color = Muted)
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                com.vaulthome.app.ask.ProvidersNav.show()
            }) { Text("Ask providers") }
        },
    )
}

/** Ontology view by default; "Raw JSON" keeps the exact payload one tap away. */
@Composable
private fun CapsSheetContent(device: String, ev: CapsEvidence, hubEv: CapsEvidence? = null) {
    val ctx = LocalContext.current
    var raw by rememberSaveable { mutableStateOf(false) }
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !raw, onClick = { raw = false }, label = { Text("Ontology") })
            FilterChip(selected = raw, onClick = { raw = true }, label = { Text("Raw JSON") })
        }
        Spacer(Modifier.height(8.dp))
        if (raw) {
            CapsJsonBody(ev)
        } else {
            val loaded by produceState<CapsOntologyLoader.Loaded?>(null) {
                val graph = (ctx.applicationContext as? VaultHomeApp)?.graph
                value = withContext(Dispatchers.IO) {
                    CapsOntologyLoader.load(graph?.let { VaultOntologySource(ctx.applicationContext, it.store) })
                }
            }
            val terms = loaded
            if (terms == null) {
                Text("Loading ontology…", color = Muted, style = MaterialTheme.typography.bodySmall)
            } else {
                val now = System.currentTimeMillis()
                hubEv?.let { HubCapsSection(device, it, terms, now) }
                val health = ProviderHealth.sample(device)
                val capsCtx = CapsContext(
                    device = device,
                    stale = ev.stale,
                    atMs = ev.atMs,
                    advertised = ev.source.isAdvertised,
                    presenceOnline = ProviderMonitor.alive(device),
                    healthOk = health?.ok,
                    healthDetail = health?.detail,
                    nowMs = now,
                )
                val state = remember(ev.rawJson, terms, ev.stale, health, capsCtx.presenceOnline) {
                    buildCapsOntologyState(ev, terms.terms, CapsOntologyLoader.bundledContext, capsCtx)
                }
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    CapsOntologyBody(ev, state, now)
                    Text(
                        if (terms.vaultFiles > 0) "Labels: vault Ontology (${terms.vaultFiles} files) over the bundled copy" else "Labels: bundled ontology (vault Ontology folder not readable)",
                        color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** The hub's own document from vault/caps/<device>-hub, shown under the device's caps when it answered. */
@Composable
private fun HubCapsSection(device: String, hubEv: CapsEvidence, terms: CapsOntologyLoader.Loaded, now: Long) {
    val capsCtx = CapsContext(device = device, stale = hubEv.stale, atMs = hubEv.atMs, advertised = hubEv.source.isAdvertised, nowMs = now)
    val state = remember(hubEv.rawJson, terms, hubEv.stale) {
        buildCapsOntologyState(hubEv, terms.terms, CapsOntologyLoader.bundledContext, capsCtx)
    }
    Column(Modifier.padding(top = 12.dp)) {
        Text(hubEv.zenohKey ?: "vault/caps/$device-hub", color = Ink, style = MaterialTheme.typography.labelMedium)
        CapsOntologyBody(hubEv, state, now)
    }
}

@Composable
internal fun CapsJsonBody(ev: CapsEvidence, nowMs: Long = System.currentTimeMillis()) {
    val ctx = LocalContext.current
    val pretty = CapsJson.pretty(com.vaulthome.app.caps.CameraCredentials.sanitize(ev.rawJson))
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Text(CapsJson.sourceLabel(ev) + if (ev.stale) " (stale)" else "", color = Ink, style = MaterialTheme.typography.bodyMedium)
        CapsJson.receivedLine(ev.atMs, nowMs)?.let {
            Text(it, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
        }
        if (ev.source == CapsSource.HealthProps) {
            Text("This document is synthesized, not advertised.", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            ev.healthJson?.let { snippet ->
                Text("GET /health", color = Ink, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                JsonBlock(CapsJson.pretty(snippet))
            }
            ev.propsJson?.let { snippet ->
                Text("GET /props", color = Ink, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                JsonBlock(CapsJson.pretty(snippet))
            }
            Text("Synthesized caps", color = Ink, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
        }
        if (ev.source == CapsSource.Registry) {
            Text("devices.json entry", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Text("JSON", color = Ink, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { copy(ctx, pretty) }) { Text("Copy") }
        }
        JsonBlock(pretty)
    }
}

@Composable
private fun JsonBlock(text: String) {
    SelectionContainer {
        Text(
            text,
            color = Ink,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "caps JSON" }
                .padding(top = 4.dp),
        )
    }
}

/** Device name from devices.json (or the built-in registry), else the device id; no host names in code. */
private fun hostLabel(device: String, registry: List<com.vaulthome.app.devices.RegDevice>) =
    registry.firstOrNull { it.id == device }?.name?.takeIf { it.isNotBlank() } ?: device

private fun copy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("caps", text))
}
