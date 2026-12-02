package com.vaulthome.app.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Debug
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pawelkat.vaultgraph.VaultGraph
import com.pawelkat.vaultgraph.graphBenchIris
import com.pawelkat.vaultgraph.graphBenchQueries
import com.pawelkat.vaultgraph.graphHasRocksdb
import com.pawelkat.vaultgraph.graphOxigraphVersion
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.app.ui.Ink
import com.vaulthome.app.ui.Muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Debug-only Settings entry: loads the .ttl files under the vault Ontology folder into Oxigraph and times queries. */
@Composable
fun OxigraphCheckSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var onDisk by remember { mutableStateOf(false) }
    var events by remember { mutableStateOf(20_000) }
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("") }
    val load = remember { OxigraphNative.load(ctx) }
    val rocks = remember(load) {
        load.fold(
            onSuccess = { runCatching { graphHasRocksdb() } },
            onFailure = { Result.failure(it) },
        )
    }

    Text("Oxigraph check (debug)", style = MaterialTheme.typography.titleMedium, color = Ink)
    Text(
        "Feasibility spike: loads the vault Ontology folder (.ttl) into an embedded Oxigraph SPARQL store " +
            "through UniFFI and times a few queries. Nothing is written to the vault.",
        color = Muted, style = MaterialTheme.typography.bodySmall,
    )
    rocks.fold(
        onFailure = { err ->
            Text(
                "Native library failed to load.\n" +
                    "${err::class.java.simpleName}: ${err.message}\n" +
                    (err.cause?.let { "cause: ${it::class.java.simpleName}: ${it.message}\n" } ?: "") +
                    "If libvault_graph.so is missing from the APK, rebuild with tools/build-vault-graph.sh rocksdb.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        },
        onSuccess = { hasRocks ->
            Text("Library: Oxigraph ${graphOxigraphVersion()}, RocksDB ${if (hasRocks) "included" else "not included"}", color = Muted)
            Choice("In-memory store", !onDisk) { onDisk = false }
            Choice(if (hasRocks) "RocksDB on-disk store (app cache dir)" else "RocksDB on-disk (not in this build)", onDisk, enabled = hasRocks) { onDisk = true }
            Text("Synthetic dated events (xsd:dateTime filter test; the ontology has none)", color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 20_000, 100_000).forEach { n ->
                    if (events == n) Button(onClick = { events = n }) { Text("$n") }
                    else OutlinedButton(onClick = { events = n }) { Text("$n") }
                }
            }
            Button(
                enabled = !running,
                onClick = {
                    running = true
                    report = "Running…"
                    scope.launch {
                        report = withContext(Dispatchers.Default) {
                            runCatching { runCheck(ctx, onDisk && hasRocks, events) }
                                .getOrElse { "FAILED: ${it::class.java.simpleName}: ${it.message}\n${it.stackTraceToString().take(1500)}" }
                        }
                        running = false
                    }
                },
            ) { Text(if (running) "Running…" else "Run check") }
            if (report.isNotEmpty()) {
                OutlinedButton(onClick = {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("oxigraph-check", report))
                }) { Text("Copy report") }
                SelectionContainer {
                    Text(report, color = Ink, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
        },
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, color = if (enabled) Ink else Color(0xFF555555), modifier = Modifier.padding(start = 8.dp))
    }
}

private fun median(xs: List<Double>) = xs.sorted()[xs.size / 2]

private fun f(x: Double) = "%.2f".format(x)

internal fun runCheck(ctx: Context, onDisk: Boolean, events: Int): String {
    val app = ctx.applicationContext as VaultHomeApp
    val out = StringBuilder()
    fun line(s: String) { out.appendLine(s) }

    val nativeBefore = Debug.getNativeHeapAllocatedSize() / 1024
    val dbDir = File(ctx.cacheDir, "vault-graph-bench")
    val graph = if (onDisk) {
        dbDir.deleteRecursively()
        VaultGraph.openOnDisk(dbDir.absolutePath)
    } else {
        VaultGraph.newInMemory()
    }
    graph.use { g ->
        line("build: ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.SUPPORTED_ABIS.first()}")
        line("oxigraph ${graphOxigraphVersion()}; variant: ${g.variant()}")
        val rssStart = g.processRssKb().toLong()

        val t0 = System.nanoTime()
        val files = app.graph.reader.scanTurtle().filter { it.relativePath.startsWith("Ontology/") }
        val texts = files.mapNotNull { vf -> app.graph.reader.readText(vf.uri)?.let { vf.relativePath to it } }
        val readMs = (System.nanoTime() - t0) / 1e6
        if (files.isEmpty()) {
            line("No Ontology/ .ttl files found in the granted vault (is the vault granted in Settings?).")
            return out.toString()
        }
        var loadMs = 0.0
        var parseErrors = 0
        texts.forEach { (name, text) ->
            try {
                loadMs += g.loadTurtle(name, text).elapsedMs
            } catch (e: Exception) {
                parseErrors++
                line("  load error $name: ${e.message}")
            }
        }
        line("ontology: ${texts.size}/${files.size} files read via SAF in ${f(readMs)} ms; Oxigraph load ${f(loadMs)} ms; parse errors $parseErrors")
        line("triples: ${g.tripleCount()}")
        line("rss: start $rssStart kB, after ontology ${g.processRssKb()} kB")

        if (events > 0) {
            val s = g.synthesizeEvents(events.toUInt())
            line("synthetic: +$events events = +${s.triplesAdded} triples in ${f(s.elapsedMs)} ms; total ${g.tripleCount()}")
            line("rss after synthetic: ${g.processRssKb()} kB")
        }

        line("")
        line("query                                              rows  cold  median(5)  ms")
        graphBenchQueries().forEach { q ->
            if (events == 0 && q.name.contains("needs synthetic")) {
                line("${q.name.take(48).padEnd(48)}  skipped (0 synthetic events)")
                return@forEach
            }
            val first = g.query(q.sparql)
            val warm = (1..5).map { g.query(q.sparql).elapsedMs }
            line("${q.name.take(48).padEnd(48)}  ${first.rows.size.toString().padStart(4)}  ${f(first.elapsedMs)}  ${f(median(warm))}")
        }
        line("")
        graphBenchIris().forEach { iri ->
            val d = g.definitionOf(iri)
            val u = g.usages(iri)
            line("definitionOf ${iri.substringAfterLast('/').substringAfterLast('#')}: ${d.rows.size} rows ${f(d.elapsedMs)} ms; usages: ${u.rows.size} rows ${f(u.elapsedMs)} ms")
        }
        line("")
        val nativeAfter = Debug.getNativeHeapAllocatedSize() / 1024
        line("native heap allocated: before $nativeBefore kB, after ${nativeAfter} kB (delta ${nativeAfter - nativeBefore} kB)")
        line("process rss at end: ${g.processRssKb()} kB (delta ${g.processRssKb().toLong() - rssStart} kB)")
        if (onDisk) {
            val size = dbDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1024
            line("rocksdb directory on disk: $size kB")
        }
    }
    if (onDisk) dbDir.deleteRecursively()
    return out.toString()
}
