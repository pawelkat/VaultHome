package com.vaulthome.app.zorg

import com.pawelkat.vaultgraph.VaultGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * The SPARQL Oxigraph runs in debug builds and the Kotlin evaluator release builds use must give the same rows on the
 * bundled graph. Needs a host build of vault-graph (tools/build-vault-graph-host.sh); skipped without one.
 */
class ZorgOxigraphParityTest {
    companion object {
        private var graph: VaultGraph? = null

        @BeforeClass @JvmStatic fun load() {
            val dir = System.getProperty("vaultgraph.hostLibDir") ?: return
            if (!File(dir, "libvault_graph.so").isFile) return
            System.setProperty("jna.library.path", dir)
            // The bundled graph plus the vault drift findings file, as ZorgGraphStore loads them.
            graph = VaultGraph.newInMemory().also { g -> ZorgFixtures.filesWithDrift().forEach { g.loadFile(it.name, it.text) } }
        }
    }

    private fun oxigraph(): VaultGraph {
        assumeTrue("host libvault_graph.so not built (tools/build-vault-graph-host.sh)", graph != null)
        return graph!!
    }

    private fun ox(q: ZorgQuery): ZorgRows = oxigraph().query(q.sparql).let { ZorgRows(it.vars, it.rows) }

    @Test fun everyQueryGivesTheSameRows() {
        for (q in ZorgQueries.ALL) {
            val o = ox(q)
            val k = ZorgFixtures.driftEngine.select(q)
            assertEquals(q.name + " vars", q.vars.toSet(), o.vars.toSet())
            assertTrue(q.name + " has rows", o.rows.isNotEmpty())
            assertEquals(q.name, o.asSet(), k.asSet())
        }
    }

    @Test fun sameModelFromBothEngines() {
        val g = oxigraph()
        val engine = object : ZorgQueryEngine {
            override val label = "Oxigraph (host)"
            override fun select(q: ZorgQuery) = g.query(q.sparql).let { ZorgRows(it.vars, it.rows) }
        }
        val kt = ZorgFixtures.driftModel
        val fromOx = ZorgModel.build(engine, kt.pinned, driftSource = kt.driftSource)
        assertEquals(kt.members, fromOx.members)
        assertEquals(kt.agents, fromOx.agents)
        assertEquals(kt.controlPaths, fromOx.controlPaths)
        assertEquals(kt.controllableBy, fromOx.controllableBy)
        assertEquals(kt.drift, fromOx.drift)
        assertTrue(fromOx.agents.size == 6 && fromOx.controlPaths.size == 4 && fromOx.drift.isNotEmpty())
    }
}
