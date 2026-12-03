package com.vaulthome.app.graph

import android.content.Context
import com.pawelkat.vaultgraph.VaultGraph
import com.pawelkat.vaultgraph.graphHasRocksdb
import com.pawelkat.vaultgraph.graphOxigraphVersion
import com.vaulthome.app.debug.OxigraphNative

/** Debug builds: the in-memory Oxigraph store through the vault-graph UniFFI binding. */
object GraphBackendFactory {
    fun provider(context: Context) = TtlGraphBackendProvider { OxigraphBackend.create(context.applicationContext) }
}

internal class OxigraphBackend private constructor(private val graph: VaultGraph, override val label: String) : TtlGraphBackend {
    override fun loadFile(path: String, ttl: String): Long = graph.loadFile(path, ttl).triples.toLong()

    override fun removeFile(path: String): Long = graph.removeFile(path).toLong()

    override fun loadedFiles(): List<GraphFileInfo> = graph.loadedFiles().map { GraphFileInfo(it.path, it.triples.toLong()) }

    override fun totalTriples(): Long = graph.tripleCount().toLong()

    companion object {
        fun create(context: Context): OxigraphBackend {
            val prepared = OxigraphNative.prepare(context)
            if (prepared.activeLib == null) {
                // The full load log carries the dlopen / JNA error text; the page makes it selectable and copyable.
                throw IllegalStateException("Native library vault-graph did not load.\n${prepared.log}")
            }
            val graph = VaultGraph.newInMemory()
            val kind = if (graphHasRocksdb()) "lib with RocksDB, in-memory store" else "in-memory store"
            return OxigraphBackend(graph, "Oxigraph ${graphOxigraphVersion()}, $kind (${prepared.activeLib})")
        }
    }
}
