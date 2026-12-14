package com.vaulthome.app.zorg

import android.content.Context
import com.pawelkat.vaultgraph.VaultGraph
import com.pawelkat.vaultgraph.graphOxigraphVersion
import com.vaulthome.app.debug.OxigraphNative

/** Debug builds: the Zorg graph in an in-memory Oxigraph store; the Kotlin evaluator if the native library fails. */
object ZorgEngines {
    fun create(context: Context, files: List<OntologySourceFile>): ZorgQueryEngine = try {
        OxigraphZorgEngine.create(context.applicationContext, files)
    } catch (e: Throwable) {
        val why = e.message?.lineSequence()?.firstOrNull() ?: e.javaClass.simpleName
        KotlinZorgEngine(files, "Kotlin evaluator (Oxigraph failed: $why)")
    }
}

class OxigraphZorgEngine private constructor(private val graph: VaultGraph, override val label: String) : ZorgQueryEngine {
    override fun select(q: ZorgQuery): ZorgRows {
        val r = graph.query(q.sparql)
        return ZorgRows(r.vars, r.rows)
    }

    companion object {
        fun create(context: Context, files: List<OntologySourceFile>): OxigraphZorgEngine {
            val prepared = OxigraphNative.prepare(context)
            check(prepared.activeLib != null) { "native library vault-graph did not load" }
            val graph = VaultGraph.newInMemory()
            files.forEach { graph.loadFile(it.name, it.text) }
            return OxigraphZorgEngine(graph, "Oxigraph ${graphOxigraphVersion()}, in-memory")
        }
    }
}
