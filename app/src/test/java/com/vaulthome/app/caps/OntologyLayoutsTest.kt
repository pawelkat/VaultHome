package com.vaulthome.app.caps

import com.vaulthome.app.ttl.Turtle
import com.vaulthome.app.zorg.OntologySourceFile
import com.vaulthome.app.zorg.ZorgOntologyAssets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The vault `Ontology/` copy in both layouts: the old flat copy (repo files by basename directly in `Ontology/`, where
 * `instances/zorg.ttl` is missing because `Ontology/zorg.ttl` is the classes file) and the repo layout with subfolders.
 * Fixtures: vault-ontology main 5ff555a, `ontology/`, `instances/` and `shapes/` .ttl files.
 */
class OntologyLayoutsTest {
    private val root = "vault-ontology-5ff555a/"
    private val repoPaths: List<String> by lazy {
        java.io.File(javaClass.classLoader!!.getResource(root)!!.toURI()).walkTopDown()
            .filter { it.isFile && it.name.endsWith(".ttl") }
            .map { it.relativeTo(java.io.File(javaClass.classLoader!!.getResource(root)!!.toURI())).invariantSeparatorsPath }
            .sorted().toList()
    }
    private fun repo(p: String) = javaClass.classLoader!!.getResourceAsStream(root + p)!!.use { it.readBytes().toString(Charsets.UTF_8) }

    /** Old flat copy: every repo file under its basename; the classes file wins the `Ontology/zorg.ttl` name. */
    private fun flat(): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for (p in repoPaths.filter { !it.startsWith("instances/") }) m["Ontology/" + p.substringAfterLast('/')] = repo(p)
        for (p in repoPaths.filter { it.startsWith("instances/") }) m.putIfAbsent("Ontology/" + p.substringAfterLast('/'), repo(p))
        return m
    }

    /** Repo layout: `Ontology/<repo path>`. */
    private fun subfolders(): Map<String, String> = repoPaths.associate { "Ontology/$it" to repo(it) }

    private fun source(files: Map<String, String>) = OntologyFileSource {
        files.map { (p, t) -> OntologyFile(p, t.hashCode().toLong()) { t } }
    }

    private fun rdfsLabelSubjects(texts: List<String>): Set<String> =
        texts.flatMap { Turtle.parse(it).triples }
            .filter { it.predicate.resolvedIri == "http://www.w3.org/2000/01/rdf-schema#label" }
            .mapNotNull { it.subject.resolvedIri }.toSet()

    private fun bundledCapsTexts(): List<String> =
        listOf("core.ttl", "doorbell.ttl", "zorg.ttl", "software.ttl", "cameras.ttl", "sync-status.shacl.ttl", "software-inventory.shacl.ttl")
            .map { CapsOntologyLoader.resourceText("caps/$it")!! }

    @Test fun fixturesHaveBothLayouts() {
        assertEquals(29, repoPaths.size)
        assertFalse("Ontology/instances/zorg.ttl" in flat())
        assertEquals(repo("ontology/zorg.ttl"), flat()["Ontology/zorg.ttl"])
        assertTrue("Ontology/instances/zorg.ttl" in subfolders())
    }

    @Test fun termFilesInBothLayouts() {
        for (p in listOf("Ontology/core.ttl", "Ontology/devices.ttl", "Ontology/ontology/core.ttl",
            "Ontology/instances/devices.ttl", "Ontology/instances/zorg.ttl", "Ontology/shapes/inventory.shacl.ttl",
            "Ontology/instances/shared/devices.ttl", "Ontology/instances/shared/security.ttl",
            "Ontology/instances/zones/pawel/zorg-controlpaths.ttl", "Ontology/instances/zones/simon-infra/box.ttl"))
            assertTrue(p, CapsOntologyLoader.isTermFile(p))
        for (p in listOf("Ontology/findings/zorg-drift.ttl", "Ontology/instances/deep/x.ttl", "Ontology/instances/zones/pawel/.hidden.ttl", "Ontology/instances/zones/x.ttl", "Notes/core.ttl", "Ontology/readme.md"))
            assertFalse(p, CapsOntologyLoader.isTermFile(p))
    }

    @Test fun capsLabelsInBothLayouts() {
        val bundled = bundledCapsTexts()
        val counts = HashMap<String, Set<String>>()
        for ((name, layout) in listOf("flat" to flat(), "subfolders" to subfolders())) {
            CapsOntologyLoader.resetForTests()
            val wanted = layout.filterKeys { CapsOntologyLoader.isTermFile(it) }
            assertEquals(name, layout.size, wanted.size)
            val loaded = CapsOntologyLoader.load(source(wanted))
            assertEquals(name, wanted.size, loaded.vaultFiles)
            counts[name] = rdfsLabelSubjects(bundled + wanted.values)
            // instance labels reach the caps view in both layouts
            assertEquals(name, "TowerX", loaded.terms.label("https://pawelkat.github.io/vault-ontology/id/towerx"))
            assertEquals(name, "Nitro 5 Grok Build doorbell", loaded.terms.label("https://pawelkat.github.io/vault-ontology/id/worker-nitro5-grok"))
        }
        // Today's flat copy: 673 labelled subjects (bundled caps terms + vault copy).
        assertEquals(673, counts.getValue("flat").size)
        // Subfolders add the member list instances/zorg.ttl, which the flat copy lacks: 2 more labelled subjects, none lost.
        val gained = counts.getValue("subfolders") - counts.getValue("flat")
        assertEquals(emptySet<String>(), counts.getValue("flat") - counts.getValue("subfolders"))
        assertEquals(
            setOf("https://pawelkat.github.io/vault-ontology/id/note4c-bridge", "https://pawelkat.github.io/vault-ontology/id/s24-zmonitor"),
            gained,
        )
        assertEquals(675, counts.getValue("subfolders").size)
        CapsOntologyLoader.resetForTests()
    }

    private fun zorgOverlay(layout: Map<String, String>) =
        ZorgOntologyAssets.overlay(ZorgOntologyAssets.bundled { p ->
            java.io.File("src/main/assets/$p").takeIf { it.isFile }?.readText() ?: java.io.File("app/src/main/assets/$p").readText()
        }, layout)

    @Test fun zorgMemberListIsNeverTheClassesFile() {
        assertEquals(listOf("Ontology/instances/shared/zorg.ttl", "Ontology/instances/zorg.ttl"), ZorgOntologyAssets.vaultNames("instances/zorg.ttl"))
        assertEquals(listOf("Ontology/ontology/zorg.ttl"), ZorgOntologyAssets.vaultNames("ontology/zorg.ttl"))

        // Flat copy: Ontology/zorg.ttl is the classes file; the member list stays the bundled instances/zorg.ttl.
        val flatOverlay = zorgOverlay(flat())
        val members = flatOverlay.files.single { it.name == "instances/zorg.ttl" }
        assertNotEquals(repo("ontology/zorg.ttl"), members.text)
        assertFalse("Ontology/zorg.ttl" in flatOverlay.replaced)
        // flat instance files still overlay by their flat names
        assertTrue("Ontology/devices.ttl" in flatOverlay.replaced)

        // Subfolders: the vault's Ontology/instances/zorg.ttl is the member list, Ontology/ontology/zorg.ttl the classes.
        val sub = zorgOverlay(subfolders())
        assertTrue("Ontology/instances/zorg.ttl" in sub.replaced)
        assertTrue("Ontology/ontology/zorg.ttl" in sub.replaced)
        assertEquals(repo("instances/zorg.ttl"), sub.files.single { it.name == "instances/zorg.ttl" }.text)
        assertEquals(repo("ontology/zorg.ttl"), sub.files.single { it.name == "ontology/zorg.ttl" }.text)
    }

    @Test fun subfolderInstancesOverlayEvenWithAStaleFlatCopyBeside() {
        val mixed = flat() + subfolders()
        val o = zorgOverlay(mixed)
        assertTrue("Ontology/instances/zorg.ttl" in o.replaced)
        assertEquals(repo("instances/zorg.ttl"), o.files.single { it.name == "instances/zorg.ttl" }.text)
    }
}
