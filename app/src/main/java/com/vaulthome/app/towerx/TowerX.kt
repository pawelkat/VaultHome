package com.vaulthome.app.towerx

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * TowerX Ask availability (vault note `Grok Bot - TowerX power`). Power is no longer TowerX-specific: the Devices page
 * reads the chain TowerX -> towerx-power-controller -> towerx-power -> note4c-bridge from the Zorg graph and calls
 * [com.vaulthome.app.devices.PowerControl] on the board's key.
 */
object TowerXKeys {
    /** vault-events agent on TowerX. */
    const val AGENT_TOKEN = "vault/presence/towerx"
    val WATCH = listOf(AGENT_TOKEN)
}

/**
 * Live view. `null` = unknown (no Zenoh session, i.e. event sync is off).
 * [healthOk] is the last TowerX chat proxy `/health` (200 only when llama-server and vault-searchd are both up).
 */
data class TowerXState(
    val agentAlive: Boolean? = null,
    val healthOk: Boolean? = null,
    val healthDetail: String = "",
) {
    /** Ask may use TowerX: its agent is not known offline and /health was OK. */
    val askAvailable: Boolean get() = TowerXRules.askAvailable(agentAlive, healthOk)
}

object TowerXRules {
    /**
     * TowerX is used for Ask when its Zenoh agent token is alive and its /health is OK. Without a Zenoh session
     * ([agentAlive] `null`) the health check alone decides, so Ask still works with event sync off.
     */
    fun askAvailable(agentAlive: Boolean?, healthOk: Boolean?): Boolean = healthOk == true && agentAlive != false
}

object TowerXMonitor {
    private val mutable = MutableStateFlow(TowerXState())
    val state: StateFlow<TowerXState> = mutable

    fun onToken(key: String, alive: Boolean) = mutable.update {
        if (key == TowerXKeys.AGENT_TOKEN) it.copy(agentAlive = alive) else it
    }

    /** Session closed: tokens are unknown again. */
    fun onSessionClosed() = mutable.update { it.copy(agentAlive = null) }

    fun onHealth(ok: Boolean, detail: String) = mutable.update { it.copy(healthOk = ok, healthDetail = detail) }
}
