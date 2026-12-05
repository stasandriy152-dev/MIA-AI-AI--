package com.mia.ai

import com.mia.ai.voice.live.GeminiLiveProtocol
import com.mia.ai.voice.live.LiveEvent
import com.mia.ai.voice.live.OpenAiRealtimeProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LiveProtocolTest {
    private val gemini = GeminiLiveProtocol("gemini-3.8-live", "Sulafat", "Ти Софія", resumeHandle = "h1")

    @Test
    fun geminiSetupHasModelVoicePromptAndResumption() {
        val setup = Json.parseToJsonElement(gemini.openingMessages().single()).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-3.8-live", setup["model"]!!.jsonPrimitive.content)
        val voice = setup["generationConfig"]!!.jsonObject["speechConfig"]!!.jsonObject["voiceConfig"]!!
            .jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        assertEquals("Sulafat", voice)
        assertTrue(setup.toString().contains("Ти Софія"))
        assertEquals("h1", setup["sessionResumption"]!!.jsonObject["handle"]!!.jsonPrimitive.content)
        assertTrue(setup["inputAudioTranscription"].toString().contains("uk-UA"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
    }

    @Test
    fun geminiAudioMessageIsBase64Pcm16k() {
        val msg = Json.parseToJsonElement(gemini.audio(byteArrayOf(1, 2, 3, 4))).jsonObject
        val audio = msg["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
        assertEquals(listOf<Byte>(1, 2, 3, 4), Base64.getDecoder().decode(audio["data"]!!.jsonPrimitive.content).toList())
    }

    @Test
    fun geminiParsesServerContent() {
        val pcm = Base64.getEncoder().encodeToString(byteArrayOf(9, 8))
        val events = gemini.parse(
            """{"serverContent":{"inputTranscription":{"text":"Привіт"},"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$pcm"}}]},"outputTranscription":{"text":"Привіт, сонце"},"turnComplete":true}}"""
        )
        assertEquals(LiveEvent.UserText("Привіт", full = false), events[0])
        assertEquals(listOf<Byte>(9, 8), (events[1] as LiveEvent.Audio).pcm.toList())
        assertEquals(LiveEvent.SofiaText("Привіт, сонце"), events[2])
        assertEquals(LiveEvent.TurnComplete, events[3])
        assertEquals(listOf(LiveEvent.Ready), gemini.parse("""{"setupComplete":{}}"""))
        assertEquals(listOf(LiveEvent.Interrupted), gemini.parse("""{"serverContent":{"interrupted":true}}"""))
        assertEquals(listOf(LiveEvent.ResumeHandle("h2")), gemini.parse("""{"sessionResumptionUpdate":{"newHandle":"h2","resumable":true}}"""))
        assertEquals(listOf(LiveEvent.GoAway), gemini.parse("""{"goAway":{"timeLeft":"10s"}}"""))
    }

    @Test
    fun openAiParsesRealtimeEvents() {
        val p = OpenAiRealtimeProtocol()
        assertEquals(listOf(LiveEvent.Ready), p.parse("""{"type":"session.created"}"""))
        assertEquals(listOf(LiveEvent.UserSpeechStarted, LiveEvent.Interrupted), p.parse("""{"type":"input_audio_buffer.speech_started"}"""))
        assertEquals(listOf(LiveEvent.UserText("Як справи?", full = true)), p.parse("""{"type":"conversation.item.input_audio_transcription.completed","transcript":" Як справи? "}"""))
        assertEquals(listOf(LiveEvent.SofiaText("Чудово")), p.parse("""{"type":"response.output_audio_transcript.delta","delta":"Чудово"}"""))
        assertEquals(listOf(LiveEvent.TurnComplete), p.parse("""{"type":"response.done"}"""))
        assertTrue(p.audio(byteArrayOf(1)).contains("input_audio_buffer.append"))
        assertTrue(p.interrupt().single().contains("response.cancel"))
    }

    @Test
    fun toolCallsRoundTrip() {
        val calls = gemini.parse("""{"toolCall":{"functionCalls":[{"id":"c1","name":"open_app","args":{"name":"YouTube"}}]}}""")
        assertEquals(listOf(LiveEvent.ToolCall("c1", "open_app", mapOf("name" to "YouTube"))), calls)
        assertTrue(gemini.toolResult("c1", "open_app", "Opened YouTube.").single().contains("functionResponses"))
        assertTrue(gemini.openingMessages().single().contains("functionDeclarations"))
        val p = OpenAiRealtimeProtocol()
        val oc = p.parse("""{"type":"response.function_call_arguments.done","call_id":"x","name":"go_home","arguments":"{}"}""")
        assertEquals(listOf(LiveEvent.ToolCall("x", "go_home", emptyMap())), oc)
        assertEquals(2, p.toolResult("x", "go_home", "ok").size)
    }
}
