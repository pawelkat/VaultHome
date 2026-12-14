package com.vaulthome.app.zorg

import android.content.Context

/**
 * Release builds do not ship Oxigraph (the vault-graph .so and JNA are debug-only), so the Devices view's queries run
 * on the pure-Kotlin evaluator. Same queries, same rows: `ZorgOxigraphParityTest` checks both on the bundled graph.
 */
object ZorgEngines {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, files: List<OntologySourceFile>): ZorgQueryEngine =
        KotlinZorgEngine(files, "Kotlin evaluator (release build, no Oxigraph)")
}
