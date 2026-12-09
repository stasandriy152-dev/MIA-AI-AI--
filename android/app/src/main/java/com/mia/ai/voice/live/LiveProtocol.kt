package com.mia.ai.voice.live

import com.mia.ai.ai.LiveTicket
import com.mia.ai.phone.PhoneActions
import com.mia.ai.phone.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Request
import java.net.URLEncoder

/** What the voice service told us, in provider-neutral form. */
sealed interface LiveEvent {
    data object Ready : LiveEvent
    class Audio(val pcm: ByteArray) : LiveEvent
    data object UserSpeechStarted : LiveEvent
    /** Text of the user's speech: a piece to append ([full] = false) or the whole final transcript. */
    data class UserText(val text: String, val full: Boolean) : LiveEvent
    /** A piece of the transcript of what Sofia is saying. */
    data class SofiaText(val text: String) : LiveEvent
    data object TurnComplete : LiveEvent
    data object Interrupted : LiveEvent
    data class ResumeHandle(val handle: String) : LiveEvent
    data object GoAway : LiveEvent
    data class Error(val message: String) : LiveEvent
    /** The model wants to run a phone action (open an app, go home...). */
    data class ToolCall(val id: String, val name: String, val args: Map<String, String>) : LiveEvent
}

/** Everything that differs between Gemini Live and OpenAI Realtime: URLs and JSON message shapes. */
interface LiveProtocol {
    /** Sample rate the service wants for the microphone. */
    val micRate: Int
    fun request(ticket: LiveTicket): Request
    /** Messages to send right after the socket opens. */
    fun openingMessages(): List<String>
    fun audio(pcm: ByteArray): String
    /** Asks Sofia to say hello when the call starts. */
    fun greeting(text: String): List<String>
    /** Messages that stop the reply in progress (the local audio is flushed separately). */
    fun interrupt(): List<String>
    fun parse(text: String): List<LiveEvent>
    /** Answer to a [LiveEvent.ToolCall]. */
    fun toolResult(id: String, name: String, result: String): List<String>
    /** A camera picture (JPEG) Sofia should look at. */
    fun image(jpeg: ByteArray): List<String>
    /** How often camera pictures are sent while the camera is on. */
    val frameIntervalMs: Long
}

/** JSON schema of a tool's arguments (Gemini uses upper-case OpenAPI type names). */
private fun schema(tool: ToolSpec, upper: Boolean): JsonObject = buildJsonObject {
    fun t(type: String) = if (upper) type.uppercase() else type
    put("type", t("object"))
    putJsonObject("properties") {
        tool.params.forEach { p -> putJsonObject(p.name) { put("type", t(p.type)); put("description", p.description) } }
    }
    val required = tool.params.filter { it.required }
    if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(JsonPrimitive(it.name)) } }
}

/** Argument values of a tool call as plain strings. */
private fun argsOf(obj: JsonObject?): Map<String, String> =
    obj?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }.orEmpty()

private val json = Json { ignoreUnknownKeys = true }
private fun b64(pcm: ByteArray): String = java.util.Base64.getEncoder().encodeToString(pcm)
private fun unb64(s: String): ByteArray = java.util.Base64.getMimeDecoder().decode(s)
private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.obj(key: String) = this[key] as? JsonObject

/**
 * Gemini Live API (free tier in Google AI Studio) over its WebSocket "BidiGenerateContent" protocol.
 * The app sends the full session setup: model, Sofia's voice, her personality prompt, transcriptions,
 * context compression (long calls) and session resumption (seamless reconnects).
 */
class GeminiLiveProtocol(
    private val model: String,
    private val voice: String,
    private val instructions: String,
    private val resumeHandle: String?,
    /** BCP-47 language the user speaks (from the app language): keeps Ukrainian from being heard as Russian/Polish. */
    private val languageTag: String = "uk-UA",
) : LiveProtocol {
    override val micRate = 16_000

    override fun request(ticket: LiveTicket): Request =
        Request.Builder()
            .url(ticket.wsUrl + "?access_token=" + URLEncoder.encode(ticket.token, "UTF-8"))
            .build()

    override fun openingMessages(): List<String> = listOf(
        buildJsonObject {
            putJsonObject("setup") {
                put("model", if (model.startsWith("models/")) model else "models/$model")
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                    putJsonObject("speechConfig") {
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) }
                        }
                    }
                }
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") { add(buildJsonObject { put("text", instructions) }) }
                }
                putJsonObject("realtimeInputConfig") {
                    putJsonObject("automaticActivityDetection") {
                        // Low start sensitivity: traffic, a radio or people nearby don't count as the user talking
                        // (Sofia used to "answer" background noise while he was silent).
                        put("startOfSpeechSensitivity", "START_SENSITIVITY_LOW")
                        put("prefixPaddingMs", 200)
                        put("silenceDurationMs", 700)
                    }
                }
                putJsonArray("tools") {
                    add(buildJsonObject {
                        putJsonArray("functionDeclarations") {
                            PhoneActions.TOOLS.forEach { tool ->
                                add(buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    if (tool.params.isNotEmpty()) put("parameters", schema(tool, upper = true))
                                })
                            }
                        }
                    })
                }
                putJsonObject("inputAudioTranscription") {
                    putJsonArray("languageCodes") { add(JsonPrimitive(languageTag)) }
                }
                putJsonObject("outputAudioTranscription") {}
                putJsonObject("contextWindowCompression") { putJsonObject("slidingWindow") {} }
                putJsonObject("sessionResumption") { if (resumeHandle != null) put("handle", resumeHandle) }
            }
        }.toString()
    )

    override fun audio(pcm: ByteArray): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject("audio") {
                put("data", b64(pcm))
                put("mimeType", "audio/pcm;rate=$micRate")
            }
        }
    }.toString()

    override fun greeting(text: String): List<String> = listOf(
        buildJsonObject { putJsonObject("realtimeInput") { put("text", text) } }.toString()
    )

    // Gemini Live takes a video stream as separate JPEG frames (about one per second).
    override fun image(jpeg: ByteArray): List<String> = listOf(
        buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("video") {
                    put("mimeType", "image/jpeg")
                    put("data", b64(jpeg))
                }
            }
        }.toString()
    )

    override val frameIntervalMs = 1000L

    // Gemini has no "cancel" message: the controller flushes the speaker and drops the rest of this reply.
    override fun interrupt(): List<String> = emptyList()

    override fun parse(text: String): List<LiveEvent> {
        val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        val out = mutableListOf<LiveEvent>()
        if (msg.containsKey("setupComplete")) out += LiveEvent.Ready
        msg.obj("serverContent")?.let { sc ->
            sc.obj("inputTranscription")?.str("text")?.takeIf { it.isNotEmpty() }?.let { out += LiveEvent.UserText(it, full = false) }
            sc.obj("modelTurn")?.let { turn ->
                (turn["parts"] as? JsonArray)?.forEach { part ->
                    part.jsonObject.obj("inlineData")?.str("data")?.let { out += LiveEvent.Audio(unb64(it)) }
                }
            }
            sc.obj("outputTranscription")?.str("text")?.takeIf { it.isNotEmpty() }?.let { out += LiveEvent.SofiaText(it) }
            if ((sc["interrupted"] as? JsonPrimitive)?.booleanOrNull == true) out += LiveEvent.Interrupted
            if ((sc["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) out += LiveEvent.TurnComplete
        }
        msg.obj("sessionResumptionUpdate")?.let { u ->
            val resumable = (u["resumable"] as? JsonPrimitive)?.booleanOrNull ?: true
            val handle = u.str("newHandle")
            if (resumable && !handle.isNullOrEmpty()) out += LiveEvent.ResumeHandle(handle)
        }
        msg.obj("toolCall")?.let { tc ->
            (tc["functionCalls"] as? JsonArray)?.forEach { fc ->
                val f = fc as? JsonObject ?: return@forEach
                val name = f.str("name") ?: return@forEach
                out += LiveEvent.ToolCall(f.str("id") ?: name, name, argsOf(f.obj("args")))
            }
        }
        if (msg.containsKey("goAway")) out += LiveEvent.GoAway
        msg.obj("error")?.let { out += LiveEvent.Error(it.str("message") ?: "Gemini error") }
        return out
    }

    override fun toolResult(id: String, name: String, result: String): List<String> = listOf(
        buildJsonObject {
            putJsonObject("toolResponse") {
                putJsonArray("functionResponses") {
                    add(buildJsonObject {
                        put("id", id)
                        put("name", name)
                        putJsonObject("response") { put("result", result) }
                    })
                }
            }
        }.toString()
    )
}

/**
 * OpenAI Realtime API over WebSocket (paid option). The session (voice, prompt, turn detection,
 * transcription) is already configured by the backend when it minted the client secret.
 */
class OpenAiRealtimeProtocol : LiveProtocol {
    override fun toolResult(id: String, name: String, result: String): List<String> = listOf(
        buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "function_call_output")
                put("call_id", id)
                put("output", result)
            }
        }.toString(),
        buildJsonObject { put("type", "response.create") }.toString(),
    )

    override val micRate = 24_000

    // Realtime keeps every picture in the conversation, so far fewer are sent.
    override fun image(jpeg: ByteArray): List<String> = listOf(
        buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "message")
                put("role", "user")
                putJsonArray("content") {
                    add(buildJsonObject {
                        put("type", "input_image")
                        put("image_url", "data:image/jpeg;base64," + b64(jpeg))
                    })
                }
            }
        }.toString()
    )

    override val frameIntervalMs = 4000L

    override fun request(ticket: LiveTicket): Request =
        Request.Builder().url(ticket.wsUrl).header("Authorization", "Bearer ${ticket.token}").build()

    override fun openingMessages(): List<String> = listOf(
        buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                put("type", "realtime")
                putJsonArray("tools") {
                    PhoneActions.TOOLS.forEach { tool ->
                        add(buildJsonObject {
                            put("type", "function")
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", schema(tool, upper = false))
                        })
                    }
                }
                put("tool_choice", "auto")
            }
        }.toString()
    )

    override fun audio(pcm: ByteArray): String = buildJsonObject {
        put("type", "input_audio_buffer.append")
        put("audio", b64(pcm))
    }.toString()

    override fun greeting(text: String): List<String> = listOf(
        buildJsonObject {
            put("type", "response.create")
            putJsonObject("response") { put("instructions", text) }
        }.toString()
    )

    override fun interrupt(): List<String> = listOf(buildJsonObject { put("type", "response.cancel") }.toString())

    override fun parse(text: String): List<LiveEvent> {
        val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        return when (msg.str("type")) {
            "session.created" -> listOf(LiveEvent.Ready)
            "response.output_audio.delta" -> msg.str("delta")?.let { listOf(LiveEvent.Audio(unb64(it))) }.orEmpty()
            // Server VAD heard the user: it cancels the reply itself, we silence what is still queued.
            "input_audio_buffer.speech_started" -> listOf(LiveEvent.UserSpeechStarted, LiveEvent.Interrupted)
            "conversation.item.input_audio_transcription.completed" ->
                msg.str("transcript")?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf(LiveEvent.UserText(it, full = true)) }.orEmpty()
            "response.output_audio_transcript.delta" -> msg.str("delta")?.let { listOf(LiveEvent.SofiaText(it)) }.orEmpty()
            "response.done" -> listOf(LiveEvent.TurnComplete)
            "error" -> listOf(LiveEvent.Error(msg.obj("error")?.str("message") ?: "OpenAI error"))
            "response.function_call_arguments.done" -> {
                val args = msg.str("arguments")?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                listOf(LiveEvent.ToolCall(msg.str("call_id") ?: "", msg.str("name") ?: "", argsOf(args)))
            }
            else -> emptyList()
        }
    }
}
