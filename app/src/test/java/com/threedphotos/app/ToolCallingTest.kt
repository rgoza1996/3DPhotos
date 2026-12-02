package com.threedphotos.app
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.core.security.JvmAesGcmAead
import com.threedphotos.app.provider.ember.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ToolCallingTest {
    private fun fakeSecretStore(): com.threedphotos.app.core.security.EncryptedSecretStore {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val ctx = unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(theUnsafe, android.content.ContextWrapper::class.java) as android.content.Context
        return object : com.threedphotos.app.core.security.EncryptedSecretStore(ctx, com.threedphotos.app.core.security.JvmAesGcmAead()) {
            override suspend fun readSecret(slot: String): String? = "fake-test-key"
        }
    }

    @Test fun postChatAcceptsContentNullWithToolCalls() = runTest {
        var recorded: TokenUsage? = null
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\":\\\"Paris\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":8}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString(), onDecodedResponse = { recorded = it })
        val res = client.postChat("k", buildJsonObject { put("model","muse-ember-1.0") })
        assertTrue(res.isSuccess)
        assertNotNull(recorded)
        assertEquals(20, recorded!!.promptTokens)
        assertEquals(8, recorded!!.completionTokens)
        val decoded = res.getOrThrow()
        val finish = (decoded["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
        assertEquals("tool_calls", finish)
        srv.shutdown()
    }

    @Test fun postChatFailsWhenBothContentAndToolCallsAbsent() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":null},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val res = client.postChat("k", buildJsonObject { put("model","muse-ember-1.0") })
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull() is ProviderError.InvalidResponseFormat)
        srv.shutdown()
    }

    @Test fun chatWithToolsSendsReasoningToolsAndDecodesMixed() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Checking weather\",\"tool_calls\":[{\"id\":\"call_2\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\":\\\"London\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":30,\"completion_tokens\":12}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val provider = MetaEmberProvider(fakeSecretStore(), client = client)
        val tools = listOf(AgentToolDefinition("get_weather","Get weather","{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}}}"))
        val msgs = listOf(AgentChatTurn("user","What is weather in London?"))
        val res = provider.chatWithTools(msgs, tools, reasoningEffort = "high", maxTokens = 1024)
        assertNull(res.error)
        val body = srv.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"reasoning_effort\":\"high\""))
        assertTrue(body.contains("\"max_tokens\":1024"))
        assertTrue(body.contains("\"tool_choice\":\"auto\""))
        assertTrue(body.contains("\"stream\":false"))
        assertTrue(body.contains("get_weather"))
        assertTrue(body.contains("\"type\":\"function\""))
        val value = res.value!!
        assertEquals("Checking weather", value.assistantText)
        assertEquals(1, value.toolCalls.size)
        assertEquals("call_2", value.toolCalls[0].id)
        assertEquals("get_weather", value.toolCalls[0].name)
        assertTrue(value.toolCalls[0].argumentsJson.contains("London"))
        assertEquals("tool_calls", value.finishReason)
        srv.shutdown()
    }

    @Test fun chatWithToolsAssemblesMultimodalAndToolTurns() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"Done\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":15,\"completion_tokens\":3}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val provider = MetaEmberProvider(fakeSecretStore(), client = client)
        val tools = listOf(AgentToolDefinition("inspect","Inspect image","{\"type\":\"object\"}"))
        val msgs = listOf(
            AgentChatTurn("system","You are helpful"),
            AgentChatTurn("user","Describe this", imagesBase64 = listOf("aGVsbG8=")),
            AgentChatTurn("assistant", null, toolCalls = listOf(AgentToolCall("call_9","inspect","{\"x\":1}"))),
            AgentChatTurn("tool", null, toolCallId = "call_9", toolName = "inspect", toolResult = "result-json")
        )
        val res = provider.chatWithTools(msgs, tools)
        assertNull(res.error)
        val body = srv.takeRequest().body.readUtf8()
        assertTrue("body should contain image_url: " + body, body.contains("image_url"))
        assertTrue("body should contain tool_call_id: " + body, body.contains("tool_call_id"))
        assertTrue("body should contain tool_choice: " + body, body.contains("\"tool_choice\":\"auto\""))
        assertTrue(body.contains("data:image/jpeg;base64,aGVsbG8="))
        srv.shutdown()
    }


    @Test fun assistantToolCallArgumentsSerializedAsString() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"Done\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":2}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val provider = MetaEmberProvider(fakeSecretStore(), client = client)
        val tools = listOf(AgentToolDefinition("f","desc","{\"type\":\"object\"}"))
        val msgs = listOf(
            AgentChatTurn("assistant", null, toolCalls = listOf(AgentToolCall("call_x","inspect","{\"x\":1}")))
        )
        val res = provider.chatWithTools(msgs, tools)
        assertNull(res.error)
        val body = srv.takeRequest().body.readUtf8()
        val parsed = Json.parseToJsonElement(body).jsonObject
        val messages = parsed["messages"]!!.jsonArray
        val assistantMsg = messages[0].jsonObject
        val toolCalls = assistantMsg["tool_calls"]!!.jsonArray
        val argsEl = toolCalls[0].jsonObject["function"]!!.jsonObject["arguments"]!!
        assertTrue("arguments must be JsonPrimitive string, was " + argsEl::class.simpleName, argsEl is JsonPrimitive)
        assertFalse("arguments must NOT be JsonObject", argsEl is JsonObject)
        assertEquals("{\"x\":1}", (argsEl as JsonPrimitive).content)
        srv.shutdown()
    }

    @Test fun chatWithToolsRecordsUsageOnToolCallResponse() = runTest {
        var recorded: TokenUsage? = null
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":[{\"id\":\"call_3\",\"function\":{\"name\":\"f\",\"arguments\":\"{}\"}}]},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":42,\"completion_tokens\":7}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString(), onDecodedResponse = { recorded = it })
        val provider = MetaEmberProvider(fakeSecretStore(), client = client)
        val res = provider.chatWithTools(listOf(AgentChatTurn("user","hi")), listOf(AgentToolDefinition("f","desc","{}")))
        assertNull(res.error)
        assertNotNull(recorded)
        assertEquals(42, recorded!!.promptTokens)
        assertEquals(7, recorded!!.completionTokens)
        assertEquals(42, res.usage!!.promptTokens)
        srv.shutdown()
    }
}
