package com.mia.ai

import com.mia.ai.ai.ApiConnection
import com.mia.ai.ai.ChatMessageDto
import com.mia.ai.ai.ErrorKind
import com.mia.ai.ai.LlmClient
import com.mia.ai.ai.LlmException
import com.mia.ai.ai.MoodParser
import com.mia.ai.ai.Mood
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class LlmClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: LlmClient
    private val msgs = listOf(ChatMessageDto("user", "Привіт"))

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        client = LlmClient(OkHttpClient()) { ApiConnection(server.url("/v1").toString().trimEnd('/'), "secret-token", null) }
    }

    @After fun tearDown() = server.shutdown()

    @Test fun streamsDeltasAndMoodTagSplitAcrossChunks() = runBlocking {
        val sse = listOf("[mood:", "flirty] При", "віт, ", "сонечко!").joinToString("") {
            "data: {\"choices\":[{\"delta\":{\"content\":\"$it\"}}]}\n\n"
        } + "data: [DONE]\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse))
        val deltas = client.streamChat(msgs).toList()
        val parsed = MoodParser.parse(deltas.joinToString(""))
        assertEquals(Mood.FLIRTY, parsed.mood)
        assertEquals("Привіт, сонечко!", parsed.text)
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer secret-token", req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().contains("\"stream\":true"))
    }

    @Test fun completeParsesMessage() = runBlocking {
        server.enqueue(MockResponse().setBody("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\" Привіт! \"}}]}"))
        assertEquals("Привіт!", client.complete(msgs))
    }

    @Test fun jsonModeFallsBackWhenUnsupported() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("{\"error\":{\"message\":\"response_format not supported\"}}"))
        server.enqueue(MockResponse().setBody("{\"choices\":[{\"message\":{\"content\":\"{}\"}}]}"))
        assertEquals("{}", client.complete(msgs, jsonMode = true))
        assertTrue(server.takeRequest().body.readUtf8().contains("json_object"))
        assertTrue(!server.takeRequest().body.readUtf8().contains("json_object"))
    }

    @Test fun unauthorizedMapsToAuthError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":{\"message\":\"Invalid or missing access token\"}}"))
        try {
            client.listModels(); fail("expected exception")
        } catch (e: LlmException) {
            assertEquals(ErrorKind.AUTH, e.kind)
            assertEquals("Invalid or missing access token", e.message)
        }
    }

    @Test fun streamErrorPropagates() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("{\"error\":{\"message\":\"slow down\"}}"))
        try {
            client.streamChat(msgs).toList(); fail("expected exception")
        } catch (e: LlmException) {
            assertEquals(ErrorKind.RATE_LIMIT, e.kind)
        }
    }

    @Test fun insufficientQuotaMapsToNoCredit() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("{\"error\":{\"message\":\"You exceeded your current quota, please check your plan and billing details.\",\"type\":\"insufficient_quota\",\"code\":\"insufficient_quota\"}}"))
        try {
            client.streamChat(msgs).toList(); fail("expected exception")
        } catch (e: LlmException) {
            assertEquals(ErrorKind.NO_CREDIT, e.kind)
        }
    }

    @Test fun listsModels() = runBlocking {
        server.enqueue(MockResponse().setBody("{\"object\":\"list\",\"data\":[{\"id\":\"gpt-4o-mini\"},{\"id\":\"gpt-4o\"}]}"))
        assertEquals(listOf("gpt-4o-mini", "gpt-4o"), client.listModels())
    }
}
