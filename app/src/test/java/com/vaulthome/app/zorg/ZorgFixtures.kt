package com.vaulthome.app.zorg

import java.io.File

/** The bundled ontology assets, read from the module directory (Gradle runs unit tests in app/). */
object ZorgFixtures {
    private val dir: File = listOf(File("src/main/assets/ontology"), File("app/src/main/assets/ontology")).first { it.isDirectory }

    fun open(path: String): String = File(dir.parentFile, path).readText()

    fun files(): List<OntologySourceFile> = ZorgOntologyAssets.bundled(::open)

    val engine: KotlinZorgEngine by lazy { KotlinZorgEngine(files()) }
    val model: ZorgModel by lazy { ZorgModel.build(engine, ZorgOntologyAssets.pinned(::open)) }

    /** Copy of the vault's Ontology/findings/zorg-drift.ttl as of 2026-12-14 (written before vault-ontology PR #24). */
    val driftText: String by lazy {
        ZorgFixtures::class.java.classLoader!!.getResourceAsStream("zorg/zorg-drift.ttl")!!.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** The bundled graph plus the findings file, loaded the way ZorgGraphStore does. */
    fun filesWithDrift(): List<OntologySourceFile> = files() + listOfNotNull(ZorgDrift.source(driftText).file)

    val driftEngine: KotlinZorgEngine by lazy { KotlinZorgEngine(filesWithDrift()) }
    val driftModel: ZorgModel by lazy { ZorgModel.build(driftEngine, ZorgOntologyAssets.pinned(::open), driftSource = ZorgDrift.VAULT_NAME) }

    const val V = Z.VID
}
