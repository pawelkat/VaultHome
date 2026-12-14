package com.vaulthome.app.zorg

import java.io.File

/** The bundled ontology assets, read from the module directory (Gradle runs unit tests in app/). */
object ZorgFixtures {
    private val dir: File = listOf(File("src/main/assets/ontology"), File("app/src/main/assets/ontology")).first { it.isDirectory }

    fun open(path: String): String = File(dir.parentFile, path).readText()

    fun files(): List<OntologySourceFile> = ZorgOntologyAssets.bundled(::open)

    val engine: KotlinZorgEngine by lazy { KotlinZorgEngine(files()) }
    val model: ZorgModel by lazy { ZorgModel.build(engine, ZorgOntologyAssets.pinned(::open)) }

    const val V = Z.VID
}
