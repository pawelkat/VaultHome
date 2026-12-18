package com.vaulthome.app.graph

/** Release builds ship no Oxigraph library, so the graph page reports that instead of loading anything. */
object GraphBackendFactory {
    fun provider(context: android.content.Context) = TtlGraphBackendProvider {
        error("The Oxigraph library is only included in debug builds.")
    }

    fun vaultProvider(context: android.content.Context) = VaultGraphBackendProvider {
        error("The Oxigraph library is only included in debug builds.")
    }
}

internal object OxigraphBackend {
    fun labelOrNull(): String? = null
}
