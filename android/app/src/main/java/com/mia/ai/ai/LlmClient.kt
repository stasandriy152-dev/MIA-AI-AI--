package com.mia.ai.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class ChatMessageDto(val role: String, val content: String)

@Serializable
data class SpeechRequest(val input: String, val voice: String, val speed: Float, val instructions: String? = null)

@Serializable
data class ResponseFormat(val type: String)

/** Asks the Sofia AI backend for a short-lived live voice token (Gemini Live or OpenAI Realtime). */
@Serializable
data class LiveSessionRequest(
    val provider: String? = null,
    val voice: String,
    val language: String,
    val instructions: String,
    val fast: Boolean = false,
    val speed: Float = 1f,
)

/** Backend answer: a single-use [token] valid only for opening one voice session at [wsUrl]. */
@Serializable
data class LiveTicket(
    val provider: String = "gemini",
    val token: String,
    val model: String,
    @SerialName("ws_url") val wsUrl: String,
    val voice: String? = null,
)

@Serializable
data class ChatRequest(
    val model: String? = null,
    val messages: List<ChatMessageDto>,
    val temperature: Float? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    val stream: Boolean = false,
    @SerialName("response_format") val responseFormat: ResponseFormat? = null,
)

@Serializable
private data class ChatResponse(val choices: List<Choice> = emptyList()) {
    @Serializable data class Choice(val message: Msg? = null, val delta: Msg? = null)
    @Serializable data class Msg(val role: String? = null, val content: String? = null)
}

@Serializable
private data class ModelsResponse(val data: List<ModelInfo> = emptyList()) {
    @Serializable data class ModelInfo(val id: String)
}

enum class ErrorKind { NOT_CONFIGURED, NO_MODEL, AUTH, NO_CREDIT, RATE_LIMIT, NETWORK, SERVER, BAD_REQUEST, OTHER }

class LlmException(val kind: ErrorKind, message: String, val code: Int = 0) : Exception(message)

/**
 * Minimal OpenAI-compatible chat client. Works with the bundled Sofia AI backend (recommended: the
 * provider key never touches the phone) or directly with any OpenAI-compatible server
 * (e.g. LM Studio / Ollama on your local network).
 */
/** Where and how to reach the OpenAI-compatible API. */
data class ApiConnection(val base: String, val token: String, val model: String?)

class LlmClient(private val http: OkHttpClient, private val connection: suspend () -> ApiConnection) {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private suspend fun conn(): ApiConnection = connection()

    private fun Request.Builder.auth(token: String) = apply {
        if (token.isNotEmpty()) header("Authorization", "Bearer $token")
    }

    private fun buildChatRequest(c: ApiConnection, body: ChatRequest): Request =
        Request.Builder()
            .url("${c.base}/chat/completions")
            .auth(c.token)
            .header("Accept", if (body.stream) "text/event-stream" else "application/json")
            .post(json.encodeToString(ChatRequest.serializer(), body).toRequestBody(jsonType))
            .build()

    /** Streams the assistant reply token by token. Cancelling the collector cancels the HTTP call. */
    fun streamChat(messages: List<ChatMessageDto>, temperature: Float? = null, maxTokens: Int? = null): Flow<String> = callbackFlow {
        val c = conn()
        val call = http.newCall(
            buildChatRequest(c, ChatRequest(model = c.model, messages = messages, temperature = temperature, maxTokens = maxTokens, stream = true))
        )
        launch(Dispatchers.IO) {
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw httpError(resp)
                    val contentType = resp.header("Content-Type").orEmpty()
                    val source = resp.body?.source() ?: throw LlmException(ErrorKind.SERVER, "Empty response")
                    if (!contentType.contains("event-stream")) {
                        // Server ignored stream=true: treat as a normal completion.
                        val text = parseCompletion(source.readUtf8())
                        send(text)
                    } else {
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data == "[DONE]") break
                            if (data.isEmpty()) continue
                            val chunk = runCatching { json.decodeFromString(ChatResponse.serializer(), data) }.getOrNull()
                            val delta = chunk?.choices?.firstOrNull()?.delta?.content
                            if (!delta.isNullOrEmpty()) send(delta)
                        }
                    }
                }
                close()
            } catch (e: LlmException) {
                close(e)
            } catch (e: IOException) {
                close(if (call.isCanceled()) e else LlmException(ErrorKind.NETWORK, e.message ?: "Network error"))
            } catch (e: Exception) {
                close(e)
            }
        }
        awaitClose { call.cancel() }
    }.flowOn(Dispatchers.IO)

    /** Non-streaming completion. With [jsonMode] asks for a JSON object (falls back if unsupported). */
    suspend fun complete(
        messages: List<ChatMessageDto>,
        temperature: Float? = null,
        maxTokens: Int? = null,
        jsonMode: Boolean = false,
    ): String {
        val c = conn()
        val body = ChatRequest(
            model = c.model, messages = messages, temperature = temperature, maxTokens = maxTokens,
            responseFormat = if (jsonMode) ResponseFormat("json_object") else null,
        )
        return try {
            parseCompletion(execute(buildChatRequest(c, body)))
        } catch (e: LlmException) {
            if (jsonMode && e.kind == ErrorKind.BAD_REQUEST) {
                parseCompletion(execute(buildChatRequest(c, body.copy(responseFormat = null))))
            } else throw e
        }
    }

    /** Lists models; doubles as a connection / credentials test. */
    suspend fun listModels(): List<String> {
        val c = conn()
        val req = Request.Builder().url("${c.base}/models").auth(c.token).get().build()
        val text = execute(req)
        return runCatching { json.decodeFromString(ModelsResponse.serializer(), text).data.map { it.id } }
            .getOrDefault(emptyList())
    }

    /** Downloads cloud TTS audio (mp3) from the Sofia AI backend. */
    suspend fun speech(input: String, voice: String, speed: Float, instructions: String?): ByteArray {
        val c = conn()
        val payload = json.encodeToString(SpeechRequest.serializer(), SpeechRequest(input, voice, speed, instructions))
        val req = Request.Builder().url("${c.base}/audio/speech").auth(c.token)
            .post(payload.toRequestBody(jsonType)).build()
        return executeBytes(req)
    }

    /** Mints a single-use token for a live voice session (the real API keys stay on the backend). */
    suspend fun liveSession(request: LiveSessionRequest): LiveTicket {
        val c = conn()
        val payload = json.encodeToString(LiveSessionRequest.serializer(), request)
        val req = Request.Builder().url("${c.base}/live/session").auth(c.token)
            .post(payload.toRequestBody(jsonType)).build()
        val text = execute(req)
        return runCatching { json.decodeFromString(LiveTicket.serializer(), text) }
            .getOrElse { throw LlmException(ErrorKind.SERVER, "Unexpected response from the voice server") }
    }

    private fun parseCompletion(raw: String): String {
        val resp = runCatching { json.decodeFromString(ChatResponse.serializer(), raw) }
            .getOrElse { throw LlmException(ErrorKind.SERVER, "Unexpected response from AI server") }
        return resp.choices.firstOrNull()?.message?.content?.trim()
            ?: throw LlmException(ErrorKind.SERVER, "AI returned an empty reply")
    }

    private suspend fun execute(req: Request): String = executeRaw(req) { it.body?.string().orEmpty() }
    private suspend fun executeBytes(req: Request): ByteArray = executeRaw(req) { it.body?.bytes() ?: ByteArray(0) }

    private suspend fun <T> executeRaw(req: Request, read: (Response) -> T): T = suspendCancellableCoroutine { cont ->
        val call = http.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(LlmException(ErrorKind.NETWORK, e.message ?: "Network error"))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    try {
                        if (!resp.isSuccessful) throw httpError(resp)
                        val result = read(resp)
                        if (cont.isActive) cont.resume(result)
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            }
        })
    }

    private fun httpError(resp: Response): LlmException {
        val body = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
        val msg = runCatching {
            json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
        }.getOrNull() ?: body.take(200).ifBlank { "HTTP ${resp.code}" }
        val kind = when (resp.code) {
            401, 403 -> ErrorKind.AUTH
            // OpenAI answers 429 with code "insufficient_quota" when the account has no paid credit.
            429 -> if (body.contains("insufficient_quota")) ErrorKind.NO_CREDIT else ErrorKind.RATE_LIMIT
            400, 404, 422 -> ErrorKind.BAD_REQUEST
            in 500..599 -> ErrorKind.SERVER
            else -> ErrorKind.OTHER
        }
        return LlmException(kind, msg, resp.code)
    }
}
