package com.vaulthome.app.zorg

import android.content.Context
import com.vaulthome.app.caps.VaultOntologySource
import com.vaulthome.app.vault.VaultStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The Zorg member model behind the Devices page: the bundled ontology (plus Zorg-aware vault `Ontology/` overlays)
 * loaded into the build's query engine, queried once per [reload]. Loads in the background at start.
 */
class ZorgGraphStore(context: Context, private val vaultStore: VaultStore) {
    private val app = context.applicationContext
    private val flow = MutableStateFlow(ZorgModel.EMPTY)
    val state: StateFlow<ZorgModel> = flow
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init { reload() }

    fun reload() {
        scope.launch { flow.value = load() }
    }

    private fun load(): ZorgModel {
        val open: (String) -> String = { p -> app.assets.open(p).use { it.readBytes().toString(Charsets.UTF_8) } }
        return try {
            val bundled = ZorgOntologyAssets.bundled(open)
            val vault = runCatching {
                VaultOntologySource(app, vaultStore).files()
                    .filter { f -> ZorgOntologyAssets.FILES.any { f.path in ZorgOntologyAssets.vaultNames(it) } }
                    .associate { it.path to it.read() }
            }.getOrDefault(emptyMap())
            val overlay = ZorgOntologyAssets.overlay(bundled, vault)
            val engine = ZorgEngines.create(app, overlay.files)
            ZorgModel.build(engine, ZorgOntologyAssets.pinned(open), overlay.replaced)
        } catch (e: Exception) {
            ZorgModel.EMPTY.copy(problem = "Zorg graph did not load: ${e.message}")
        }
    }
}
