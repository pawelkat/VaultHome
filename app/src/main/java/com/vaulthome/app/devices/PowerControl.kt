package com.vaulthome.app.devices

import com.vaulthome.app.zorg.ZorgLiveliness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class PowerAction(val tool: String, val label: String) {
    Status("status", "Status"), On("power_on", "Turn on"), Off("power_off", "Force off")
}

/** Bridge layout (vault note `Zenoh MCP Device Bridge`): a board's tool is a get on `<key>/call/<tool>`. */
object PowerKeys {
    const val OFF_PAYLOAD = """{"confirm":true}"""
    fun call(tool: String, key: String) = "$key/call/$tool"
}

object PowerRules {
    /** Bridge reply `{"ok":true,"result":{"text":".."}}` or `{"ok":false,"error":".."}`. */
    fun parseReply(text: String?): Result<String> {
        if (text == null) return Result.failure(IllegalStateException("no reply from the device bridge"))
        val o = runCatching { JSONObject(text) }.getOrElse { return Result.failure(IllegalStateException("bad reply: ${text.take(120)}")) }
        return if (o.optBoolean("ok")) {
            val r = o.opt("result")
            Result.success((r as? JSONObject)?.optString("text")?.takeIf { it.isNotEmpty() } ?: r?.toString() ?: "ok")
        } else Result.failure(IllegalStateException(o.optString("error").ifBlank { "bridge said ok=false" }))
    }

    /** `null` = may send; else why not. [boardAlive] is the board's liveliness token ([key]). */
    fun refuse(action: PowerAction, key: String, boardAlive: Boolean?, connected: Boolean, confirmed: Boolean): String? = when {
        !connected -> "Event sync is off: no Zenoh session"
        boardAlive != true -> "Power board offline (no $key liveliness token): nothing sent"
        action == PowerAction.Off && !confirmed -> "Force off needs confirmation"
        else -> null
    }
}

/** Per board key: a call in flight, and the last reply line. */
data class PowerState(val busy: Set<String> = emptySet(), val lastReply: Map<String, String> = emptyMap())

/**
 * Power actions on any board the Zorg graph names (zorg:poweredVia / zorg:controls -> controller hostedOn board).
 * Liveliness comes from [ZorgLiveliness]; nothing here knows TowerX.
 */
object PowerControl {
    private val mutable = MutableStateFlow(PowerState())
    val state: StateFlow<PowerState> = mutable

    /** Set by the event sync service while its Zenoh session runs: `(selector, payload, timeoutMs) -> reply`. */
    @Volatile var caller: ((String, String?, Long) -> String?)? = null

    /** Liveliness of a key (tests replace it). */
    @Volatile var liveliness: (String) -> Boolean? = { ZorgLiveliness.alive(it) }

    suspend fun power(action: PowerAction, key: String, confirmed: Boolean = false): Result<String> {
        val c = caller
        PowerRules.refuse(action, key, liveliness(key), c != null, confirmed)?.let { why ->
            mutable.update { s -> s.copy(lastReply = s.lastReply + (key to why)) }
            return Result.failure(IllegalStateException(why))
        }
        mutable.update { it.copy(busy = it.busy + key) }
        val r = withContext(Dispatchers.IO) {
            PowerRules.parseReply(
                runCatching { c!!(PowerKeys.call(action.tool, key), if (action == PowerAction.Off) PowerKeys.OFF_PAYLOAD else null, 15_000) }.getOrNull(),
            )
        }
        val line = r.fold({ v -> "${action.label}: $v" }, { e -> "${action.label} failed: ${e.message}" })
        mutable.update { it.copy(busy = it.busy - key, lastReply = it.lastReply + (key to line)) }
        return r
    }

    fun resetForTests() {
        mutable.value = PowerState()
        caller = null
        liveliness = { ZorgLiveliness.alive(it) }
    }
}
