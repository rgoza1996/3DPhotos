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

class MetaEmberProviderTest {
    @Test fun maps401Unauthorized() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString(), json = Json { ignoreUnknownKeys = true })
        val payload = buildJsonObject { put("model","muse-ember-1.0"); put("messages", JsonArray(listOf(buildJsonObject{put("role","user");put("content","hi")}))) }
        val res = client.postChat("fake-key", payload)
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull() is ProviderError.Unauthorized)
        srv.shutdown()
    }
    @Test fun maps429RateLimited() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(429).setBody("slow").addHeader("Retry-After","5"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val payload = buildJsonObject { put("model","muse-ember-1.0") }
        val res = client.postChat("k", payload)
        assertTrue(res.isFailure)
        val err = res.exceptionOrNull()
        assertTrue(err is ProviderError.RateLimited)
        srv.shutdown()
    }
    @Test fun maps503ServerErrorRetryable() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(503).setBody("oops"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val res = client.postChat("k", buildJsonObject { put("model","muse-ember-1.0") })
        assertTrue(res.isFailure)
        val err = res.exceptionOrNull()
        assertTrue(err is ProviderError.ServerError)
        assertTrue((err as ProviderError.ServerError).httpCode == 503)
        assertTrue(err.isRetryable)
        srv.shutdown()
    }
    @Test fun finishReasonLengthRecordsUsageEvenWithNullContent() = runTest {
        var recorded: TokenUsage? = null
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":null},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString(), onDecodedResponse = { recorded = it })
        val res = client.postChat("k", buildJsonObject { put("model","muse-ember-1.0") })
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull() is ProviderError.InvalidResponseFormat)
        assertNotNull(recorded)
        assertEquals(10, recorded!!.promptTokens)
        assertEquals(5, recorded!!.completionTokens)
        srv.shutdown()
    }
    @Test fun scrubSecrets() {
        val client = MetaModelApiClient()
        val scrubbed = client.scrubSecrets("key is my-secret-123 Bearer token", "my-secret-123")
        assertFalse(scrubbed.contains("my-secret-123"))
        assertTrue(scrubbed.contains("[REDACTED]"))
        assertTrue(scrubbed.length <= 300)
    }
    @Test fun usageCostCalculation() {
        val cost = MetaUsageCalculator.costUsd(2000, 1000)
        assertEquals(0.0007, cost, 1e-9)
    }
}
