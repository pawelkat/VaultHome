package com.vaulthome.app.graph

/** Release builds ship no Oxigraph library, so the graph page reports that instead of loading anything. */
object GraphBackendFactory {
    fun provider(context: android.content.Context) = TtlGraphBackendProvider {
        error("The Oxigraph library is only included in debug builds.")
    }
}
