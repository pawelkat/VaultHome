package com.vaulthome.app.graph

import android.content.Context
import com.pawelkat.vaultgraph.GraphSnapshot
import com.pawelkat.vaultgraph.VaultGraph
import com.pawelkat.vaultgraph.graphOxigraphVersion
import com.vaulthome.app.debug.OxigraphNative

/** Debug builds: the in-memory Oxigraph store through the vault-graph UniFFI binding. */
object GraphBackendFactory {
    fun provider(context: Context) = TtlGraphBackendProvider { OxigraphBackend.create(context.applicationContext) }

    /** Fresh in-memory store with Markdown notes, snapshots and link resolution (Step 3 + Step 1a). */
    fun vaultProvider(context: Context) = VaultGraphBackendProvider { OxigraphBackend.create(context.applicationContext) }
}

internal class OxigraphBackend private constructor(private val graph: VaultGraph, override val label: String) : VaultGraphBackend {
    override fun loadFile(path: String, ttl: String): Long = graph.loadFile(path, ttl).triples.toLong()

    override fun loadNote(path: String, markdown: String): Long = graph.loadNote(path, markdown).triples.toLong()

    override fun removeFile(path: String): Long = graph.removeFile(path).toLong()

    override fun loadedFiles(): List<GraphFileInfo> = graph.loadedFiles().map { GraphFileInfo(it.path, it.triples.toLong()) }

    override fun totalTriples(): Long = graph.tripleCount().toLong()

    override fun fileHash(path: String): String? = graph.fileHash(path)

    override fun snapshot(): GraphSnapshotData = graph.snapshot().let { GraphSnapshotData(it.manifest, it.nquads) }

    override fun restore(snap: GraphSnapshotData) = graph.restore(GraphSnapshot(snap.manifest, snap.nquads))

    override fun resolveLinks(): GraphResolveInfo = graph.resolveLinks().let { r ->
        GraphResolveInfo(
            triples = r.triples.toLong(),
            resolvedLinks = r.resolvedLinks.toLong(),
            unresolvedLinks = r.unresolvedLinks.toLong(),
            mismatches = r.mismatches.map { GraphLinkMismatch(it.path, it.key, it.kind, it.detail) },
        )
    }

    override fun linkMismatches(): List<GraphLinkMismatch> =
        graph.linkMismatches().map { GraphLinkMismatch(it.path, it.key, it.kind, it.detail) }

    override fun query(sparql: String): List<List<String>> = graph.query(sparql).rows

    companion object {
        @Volatile
        private var labelCache: String? = null

        fun labelOrNull(): String? = labelCache

        fun create(context: Context): OxigraphBackend {
            val prepared = OxigraphNative.prepare(context)
            if (prepared.activeLib == null) {
                // The full load log carries the dlopen / JNA error text; the page makes it selectable and copyable.
                throw IllegalStateException("Native library vault-graph did not load.\n${prepared.log}")
            }
            val graph = VaultGraph.newInMemory()
            val label = "Oxigraph ${graphOxigraphVersion()}, in-memory store (${prepared.activeLib})"
            labelCache = label
            return OxigraphBackend(graph, label)
        }
    }
}
