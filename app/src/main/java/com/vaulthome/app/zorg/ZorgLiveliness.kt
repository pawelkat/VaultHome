package com.vaulthome.app.zorg

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Every liveliness token the event sync reports (exact keys; presence, worker and devices wildcards resolve to
 * real token keys). A key never reported is unknown (`null`). The service reports `false` for every watched key,
 * wildcards included, when its session closes; a wildcard `false` or [onSessionClosed] forgets everything.
 */
object ZorgLiveliness {
    private val mutable = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val state: StateFlow<Map<String, Boolean>> = mutable

    fun onToken(key: String, alive: Boolean) {
        if ('*' in key) {
            if (!alive) mutable.value = emptyMap()
            return
        }
        mutable.update { it + (key to alive) }
    }

    fun onSessionClosed() { mutable.value = emptyMap() }

    fun alive(key: String): Boolean? = mutable.value[key]

    /**
     * What the event sync watches: [base] (presence, workers, TowerX agent), every board token under `devices/` (the device
     * bridge layout) and each member's zorg:livelinessKey from the graph.
     */
    fun watchKeys(base: List<String>, model: ZorgModel): List<String> = (base + DEVICES_WILDCARD + model.livelinessKeys).distinct()

    const val DEVICES_WILDCARD = "devices/*"
}
