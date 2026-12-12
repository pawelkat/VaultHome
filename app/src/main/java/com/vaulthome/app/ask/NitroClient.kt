package com.vaulthome.app.ask

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/** Result of `GET {base}/health` (the chat proxy forwards it to llama-server). */
sealed interface Health {
    data object Ok : Health
    /** llama-server answers 503 while it loads the model. */
    data class Loading(val detail: String) : Health
    data class Down(val reason: String) : Health
}

/** What the Ask path needs from Nitro; an interface so the orchestrator can be tested without sockets. */
interface NitroGateway {
    suspend fun health(baseUrl: String): Health
    suspend fun chat(baseUrl: String, messages: List<ChatMessage>, options: ChatOptions = ChatOptions()): ChatReply
}

data class ChatMessage(val role: String, val content: String)

/**
 * Per-request sizing from the provider manifest. [maxTokens] `null` omits `max_tokens` (the server decides).
 * [skills] is the proposed `skills` request field; `null` omits it (vault only, today's behaviour).
 */
data class ChatOptions(
    val maxTokens: Int? = null,
    val skills: List<String>? = null,
    /** When set, sent as the OpenAI `model` field; otherwise `nitro` (Ask's current default). */
    val model: String? = null,
)
data class ChatReply(val content: String, val model: String?)

class NitroException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Plain `HttpURLConnection` client for Nitro's chat proxy (OpenAI-compatible; the proxy runs vault_search
 * server-side and returns a finished message, so no tool handling here). No API key header: the Nitro
 * server has none today, and a key must never be baked into the APK.
 */
class NitroClient(
    private val healthTimeoutMs: Int = 10_000,
    private val chatConnectTimeoutMs: Int = 15_000,
    private val chatReadTimeoutMs: Int = 300_000,
) : NitroGateway {

    override suspend fun health(baseUrl: String): Health = withContext(Dispatchers.IO) {
        val connection = try {
            open("$baseUrl/health", healthTimeoutMs, healthTimeoutMs)
        } catch (e: Exception) {
            return@withContext Health.Down(describe(e, "health check"))
        }
        try {
            val code = connection.responseCode
            when (code) {
                200 -> Health.Ok
                503 -> Health.Loading(readError(connection).ifBlank { "the chat proxy is loading the model" })
                else -> Health.Down("chat proxy /health returned HTTP $code")
            }
        } catch (e: Exception) {
            Health.Down(describe(e, "health check"))
        } finally {
            connection.disconnect()
        }
    }

    override suspend fun chat(baseUrl: String, messages: List<ChatMessage>, options: ChatOptions): ChatReply = withContext(Dispatchers.IO) {
        val body = ChatJson.request(messages, options).toByteArray(Charsets.UTF_8)
        val connection = try {
            open("$baseUrl/v1/chat/completions", chatConnectTimeoutMs, chatReadTimeoutMs)
        } catch (e: Exception) {
            throw NitroException(describe(e, "answer"), e)
        }
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = readError(connection)
                throw NitroException("chat proxy returned HTTP $code" + if (detail.isNotBlank()) ": $detail" else "")
            }
            val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            ChatJson.parseReply(text)
        } catch (e: NitroException) {
            throw e
        } catch (e: Exception) {
            throw NitroException(describe(e, "answer"), e)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, connectMs: Int, readMs: Int): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectMs
            readTimeout = readMs
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent", "VaultHome/0.1")
            setRequestProperty("Accept", "application/json")
        }

    private fun readError(connection: HttpURLConnection): String = runCatching {
        val raw = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: raw.take(200)
    }.getOrDefault("")

    private fun describe(e: Exception, stage: String): String = when (e) {
        is SocketTimeoutException -> "chat proxy $stage timed out"
        is java.net.ConnectException -> "chat proxy refused the connection"
        is java.net.UnknownHostException -> "chat proxy host not found"
        else -> {
            val msg = e.message.orEmpty()
            if (msg.contains("CLEARTEXT", ignoreCase = true)) {
                "Plain http is only allowed to 192.168.1.18 / localhost (network security config)"
            } else {
                e.javaClass.simpleName + if (msg.isNotBlank()) ": $msg" else ""
            }
        }
    }
}

/** OpenAI chat JSON for llama-server. */
object ChatJson {
    fun request(messages: List<ChatMessage>, options: ChatOptions = ChatOptions()): String {
        val array = JSONArray()
        messages.forEach { array.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject()
            .put("model", options.model ?: "nitro")
            .put("messages", array)
            .put("stream", false)
            .put("temperature", 0.3)
            // Qwen3.x on llama-server: skip the thinking pass so the phone gets an answer sooner.
            .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
        options.maxTokens?.let { body.put("max_tokens", it) }
        options.skills?.let { body.put("skills", JSONArray(it)) }
        return body.toString()
    }

    fun parseReply(json: String): ChatReply {
        val root = try { JSONObject(json) } catch (e: Exception) { throw NitroException("chat proxy sent invalid JSON", e) }
        val choice = root.optJSONArray("choices")?.optJSONObject(0)
            ?: throw NitroException("chat proxy reply has no choices")
        val message = choice.optJSONObject("message") ?: throw NitroException("chat proxy reply has no message")
        val content = stripThinking(if (message.isNull("content")) "" else message.optString("content"))
        if (content.isBlank()) throw NitroException("chat proxy returned an empty answer")
        val model = root.optString("model").takeIf { it.isNotBlank() }
        return ChatReply(content, model)
    }

    /** Drops `<think>…</think>` blocks some Qwen templates leave in `content`. */
    fun stripThinking(text: String): String =
        text.replace(Regex("(?s)<think>.*?</think>"), "").replace(Regex("(?s)^.*?</think>"), "").trim()
}
