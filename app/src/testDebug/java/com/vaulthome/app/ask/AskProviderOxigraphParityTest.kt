package com.vaulthome.app.ask

import com.pawelkat.vaultgraph.VaultGraph
import com.vaulthome.app.zorg.ZorgFixtures
import com.vaulthome.app.zorg.ZorgOntologyAssets
import com.vaulthome.app.zorg.ZorgRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** `ask-providers.rq` on Oxigraph (named graphs, GRAPH/COALESCE/EXISTS) gives the same rows as the Kotlin evaluator. */
class AskProviderOxigraphParityTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("caps/$name")!!.readText()

    @Before fun setUp() { AskProviderGraph.instances = ZorgOntologyAssets.askInstances(ZorgFixtures::open) }
    @After fun tearDown() { AskProviderGraph.instances = emptyList(); AskProviderGraph.oxigraph = null }

    private fun graphOrSkip(): Boolean {
        val dir = System.getProperty("vaultgraph.hostLibDir")
        val ok = dir != null && File(dir, "libvault_graph.so").isFile
        if (ok) System.setProperty("jna.library.path", dir)
        assumeTrue("host libvault_graph.so not built (tools/build-vault-graph-host.sh)", ok)
        return ok
    }

    @Test fun sameRowsOnOxigraphAndKotlin() {
        graphOrSkip()
        for (name in listOf("towerx-live-20261201.json", "nitro5-live-20261201.json", "caps-v3-towerx-coding-agent.json")) {
            val json = res(name)
            val g = VaultGraph.newInMemory()
            AskProviderGraph.filesFor(json).forEach { g.loadFile(it.name, it.text) }
            val ox = g.query(AskProviderQuery.SPARQL).let { ZorgRows(it.vars, it.rows) }
            val kt = AskProviderQuery.QUERY.evalKotlin(
                com.vaulthome.app.zorg.ZorgTriples.parse(AskProviderGraph.filesFor(json)),
            )
            assertEquals(name + " vars", AskProviderQuery.VARS.toSet(), ox.vars.toSet())
            assertTrue(name + " has rows", ox.rows.isNotEmpty())
            assertEquals(name, ox.asSet(), kt.asSet())
            assertTrue(name + " has a live row", AskProviderQuery.fold(ox).any { it.live })
        }
    }

    @Test fun graphUsesOxigraphWhenSet() {
        graphOrSkip()
        val kotlinRows = AskProviderGraph.liveRows(res("towerx-live-20261201.json"))
        AskProviderGraph.oxigraph = { files ->
            val g = VaultGraph.newInMemory().also { v -> files.forEach { v.loadFile(it.name, it.text) } }
            object : com.vaulthome.app.zorg.ZorgQueryEngine {
                override val label = "Oxigraph (host)"
                override fun select(q: com.vaulthome.app.zorg.ZorgQuery) = g.query(q.sparql).let { ZorgRows(it.vars, it.rows) }
            }
        }
        assertEquals(kotlinRows, AskProviderGraph.liveRows(res("towerx-live-20261201.json")))
        assertEquals(10, kotlinRows.single().askPriority)
    }
}
