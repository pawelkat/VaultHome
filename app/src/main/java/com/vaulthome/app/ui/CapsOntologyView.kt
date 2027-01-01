package com.vaulthome.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vaulthome.app.ask.CapsEvidence
import com.vaulthome.app.ask.CapsJson
import com.vaulthome.app.caps.CapsContext
import com.vaulthome.app.caps.CapsDoc
import com.vaulthome.app.caps.CapsField
import com.vaulthome.app.caps.CapsIssue
import com.vaulthome.app.caps.CapsNode
import com.vaulthome.app.caps.CapsParser
import com.vaulthome.app.caps.CapsProgress
import com.vaulthome.app.caps.CapsRules
import com.vaulthome.app.caps.CapsTime
import com.vaulthome.app.caps.CapsValue
import com.vaulthome.app.caps.JsonLdContext
import com.vaulthome.app.caps.OntologyTerms
import com.vaulthome.app.caps.Severity
import com.vaulthome.app.caps.CapsDisplayHints

private val WarnColor = Color(0xFFE0A050)
private val ErrorColor = Color(0xFFE05A5A)
private val CardBg = Color(0xFF141414)

/** Pure view state for the ontology caps view: parsed document plus the mismatch issues. */
data class CapsOntologyState(val doc: CapsDoc?, val issues: List<CapsIssue>, val terms: OntologyTerms? = null)

fun buildCapsOntologyState(ev: CapsEvidence, terms: OntologyTerms, context: JsonLdContext, ctx: CapsContext): CapsOntologyState {
    val doc = CapsParser(terms, context).parse(com.vaulthome.app.caps.CameraCredentials.sanitize(ev.rawJson))
    return CapsOntologyState(doc, if (doc == null) emptyList() else CapsRules.evaluate(doc, ctx), terms)
}

/** Ontology-rendered caps: labels and help from the ontology, one card per node, relative times, progress, mismatches. */
@Composable
fun CapsOntologyBody(ev: CapsEvidence, state: CapsOntologyState, nowMs: Long = System.currentTimeMillis()) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(CapsJson.sourceLabel(ev) + if (ev.stale) " (stale)" else "", color = Ink, style = MaterialTheme.typography.bodyMedium)
        CapsJson.receivedLine(ev.atMs, nowMs)?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
        val doc = state.doc
        if (doc == null) {
            Text("This payload is not JSON, so there is nothing to render from the ontology. Use Raw JSON.", color = Muted, style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        if (!doc.isGraph) Text("No JSON-LD graph in this document; shown as one node.", color = Muted, style = MaterialTheme.typography.bodySmall)
        CapsRules.general(state.issues).forEach { IssueRow(it) }
        val cameraContext = androidx.compose.ui.platform.LocalContext.current
        val cameraMonitor by com.vaulthome.app.ask.ProviderMonitor.state.collectAsStateWithLifecycle()
        val cameraApp = cameraContext.applicationContext as? com.vaulthome.app.VaultHomeApp
        val recordedHosts = rememberStreamHosts(doc.nodes.isNotEmpty() && (com.vaulthome.app.caps.CameraCapsBuilder.relevant(ev.rawJson) || cameraMonitor.evidence.isNotEmpty()))
        val cameraData = remember(ev.device, ev.rawJson, state, cameraMonitor.evidence, recordedHosts) {
            val device = ev.device.removeSuffix(com.vaulthome.app.ask.ProviderMonitor.HUB_SUFFIX)
            val members = cameraApp?.graph?.zorg?.state?.value?.members.orEmpty()
            val registry = cameraApp?.graph?.deviceRegistry?.state?.value?.registry?.devices.orEmpty()
            val ids = (listOf(device) + members.filter { it.id == device }.map { it.iri }).distinct()
            val others = cameraMonitor.evidence.filter { (k, v) -> !(k == ev.device && v.rawJson == ev.rawJson) }
            deviceCameraCaps(
                ids, others, state.terms ?: com.vaulthome.app.caps.CapsOntologyLoader.bundledTerms,
                members, registry, own = doc, recordedHosts = recordedHosts,
            )
        }
        CapsCameraSection(cameraData)
        if (doc.nodes.isEmpty()) Text("The graph has no nodes.", color = Muted, style = MaterialTheme.typography.bodySmall)
        doc.nodes.forEach { NodeCard(it, state.issues, nowMs, depth = 0) }
        doc.schemaVersion?.let { Text("schemaVersion $it", color = Muted, style = MaterialTheme.typography.labelSmall) }
    }
}

@Composable
private fun IssueRow(issue: CapsIssue) {
    val color = when (issue.severity) { Severity.Error -> ErrorColor; Severity.Warn -> WarnColor; Severity.Info -> Muted }
    val mark = when (issue.severity) { Severity.Error -> "✖"; Severity.Warn -> "⚠"; Severity.Info -> "ⓘ" }
    Row(Modifier.semantics { contentDescription = "mismatch ${issue.ruleId}" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(mark, color = color, style = MaterialTheme.typography.bodySmall)
        Text(issue.message, color = color, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun NodeCard(node: CapsNode, issues: List<CapsIssue>, nowMs: Long, depth: Int, via: List<String> = emptyList()) {
    val mine = CapsRules.forNode(issues, node)
    val border = when {
        mine.any { it.severity == Severity.Error } -> ErrorColor
        mine.any { it.severity == Severity.Warn } -> WarnColor
        else -> Color(0xFF333333)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = (depth * 10).dp)
            .background(CardBg, RoundedCornerShape(8.dp))
            .border(1.dp, border, RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (via.isNotEmpty()) Text(via.joinToString(" · "), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text(node.title, color = Ink, style = MaterialTheme.typography.titleSmall)
        val typeLine = (node.types.map { it.label } + listOfNotNull(node.shortId.takeIf { it.isNotEmpty() && it != node.title })).joinToString(" · ")
        if (typeLine.isNotEmpty()) Text(typeLine, color = Muted, style = MaterialTheme.typography.labelSmall)
        node.comment?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
        mine.forEach { IssueRow(it) }
        val hints = CapsDisplayHints.bundled
        val byKey = node.fields.associateBy { it.key }
        var lastGroup: String? = null
        val syncLike = node.types.any { it.wire in HINTED_TYPES }
        for (key in (if (syncLike) hints.order(node.fields.map { it.key }) else node.fields.map { it.key })) {
            val f = byKey[key] ?: continue
            if (syncLike) {
                val g = hints.groupOf(key)
                if (g != null && g != lastGroup) {
                    Text(g, color = Muted, style = MaterialTheme.typography.labelSmall)
                    lastGroup = g
                }
            }
            FieldRow(f, nowMs)
        }
        node.progress.forEach { ProgressRow(it) }
        node.children.forEach { NodeCard(it.node, issues, nowMs, depth + 1, it.via) }
    }
}

@Composable
private fun FieldRow(f: CapsField, nowMs: Long) {
    var helpOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "field ${f.key}" }) {
        Text(f.label, color = if (f.known) Ink else Muted, style = MaterialTheme.typography.labelMedium)
        if (f.values.isEmpty()) {
            Text(if (f.isList) "none" else "—", color = Muted, style = MaterialTheme.typography.bodySmall)
        } else {
            f.values.forEach { ValueLine(it, nowMs) }
        }
        f.help?.let {
            Text(
                it,
                color = Muted.copy(alpha = 0.8f),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = if (helpOpen) Int.MAX_VALUE else 2,
                modifier = Modifier.combinedClickableToggle { helpOpen = !helpOpen },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableToggle(onToggle: () -> Unit): Modifier =
    this.combinedClickable(onClick = onToggle, onLongClick = onToggle)

@Composable
private fun ValueLine(v: CapsValue, nowMs: Long) {
    when (v) {
        is CapsValue.Time -> TimeLine(v, nowMs)
        is CapsValue.Flag -> Text(v.text, color = Ink, style = MaterialTheme.typography.bodyMedium)
        is CapsValue.Num -> Text(v.text, color = Ink, style = MaterialTheme.typography.bodyMedium)
        is CapsValue.Link -> Text(v.text, color = Ink, style = MaterialTheme.typography.bodyMedium)
        is CapsValue.Term -> Text(if (v.text == v.wire) v.text else "${v.text} (${v.wire})", color = Ink, style = MaterialTheme.typography.bodyMedium)
        is CapsValue.Embedded -> Text(v.text, color = Ink, style = MaterialTheme.typography.bodyMedium)
        is CapsValue.Text -> Text(v.text, color = Ink, style = MaterialTheme.typography.bodyMedium, fontFamily = if (v.text.contains('/') || v.text.contains(':')) FontFamily.Monospace else null)
    }
}

/** Relative time; tap or long-press swaps in the absolute time (and back). */
@Composable
private fun TimeLine(v: CapsValue.Time, nowMs: Long) {
    var absolute by remember { mutableStateOf(false) }
    Text(
        if (absolute) CapsTime.absolute(v.epochMs) else CapsTime.relative(v.epochMs, nowMs),
        color = Ink,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .semantics { contentDescription = "time ${v.raw}" }
            .combinedClickableToggle { absolute = !absolute },
    )
}

@Composable
private fun ProgressRow(p: CapsProgress) {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "progress ${p.doneKey}" }) {
        Text(p.label, color = Ink, style = MaterialTheme.typography.labelMedium)
        LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Text(
            "${com.vaulthome.app.caps.CapsNumbers.plain(p.done)} / ${com.vaulthome.app.caps.CapsNumbers.plain(p.total)} (${(p.fraction * 100).toInt()}%)",
            color = Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        p.help?.let { Text(it, color = Muted.copy(alpha = 0.8f), fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2) }
    }
}

private val HINTED_TYPES = setOf("AgentSyncStatus", "HubSyncStatus", "SyncStatus", "SoftwareInventory", "InstalledSoftware")
