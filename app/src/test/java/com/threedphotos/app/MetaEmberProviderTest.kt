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
    private fun fakeSecretStore(): com.threedphotos.app.core.security.EncryptedSecretStore {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val ctx = unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(theUnsafe, android.content.ContextWrapper::class.java) as android.content.Context
        return object : com.threedphotos.app.core.security.EncryptedSecretStore(ctx, com.threedphotos.app.core.security.JvmAesGcmAead()) {
            override suspend fun readSecret(slot: String): String? = "fake-test-key"
        }
    }
    @Test fun providerRecordsUsageOnFinishReasonLength() = runTest {
        var recorded: TokenUsage? = null
        val tracker = com.threedphotos.app.provider.ember.MetaUsageTracker(null)
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":null},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString(), onDecodedResponse = { recorded = it; tracker.record(it.promptTokens, it.completionTokens) })
        val provider = MetaEmberProvider(fakeSecretStore(), client = client, usageTracker = tracker)
        val res = provider.analyzeReference(AnalysisRequest("p1", CaptureMode.SNAP_PHOTO, listOf("aGVsbG8=")))
        assertTrue(res.error is ProviderError.InvalidResponseFormat)
        assertNotNull(recorded)
        assertEquals(10, recorded!!.promptTokens)
        assertEquals(5, recorded!!.completionTokens)
        val body = srv.takeRequest().body.readUtf8()
        assertTrue("analyzeReference should send max_tokens 4096, was: " + body, body.contains("\"max_tokens\":4096"))
        assertTrue("analyzeReference should send reasoning_effort low, was: " + body, body.contains("\"reasoning_effort\":\"low\""))
        srv.shutdown()
    }
    @Test fun validateConnectionUses512MaxTokens() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"OK\"}}],\"usage\":{\"prompt_tokens\":15,\"completion_tokens\":37}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val provider = MetaEmberProvider(fakeSecretStore(), client = client)
        val res = provider.validateConnection()
        assertNull(res.error)
        val body = srv.takeRequest().body.readUtf8()
        assertTrue("validateConnection should send max_tokens 512, was: " + body, body.contains("\"max_tokens\":512"))
        assertTrue("validateConnection should send reasoning_effort minimal, was: " + body, body.contains("\"reasoning_effort\":\"minimal\""))
        srv.shutdown()
    }
    @Test fun generateAssetUsesReasoningEffortMediumAnd32768() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"{\\\"title\\\":\\\"Mug\\\",\\\"summary\\\":\\\"mug\\\",\\\"approximations\\\":[\\\"a\\\"],\\\"code\\\":\\\"function createAsset(THREE){ return new THREE.Group(); }\\\"}\"}}],\"usage\":{\"prompt_tokens\":89,\"completion_tokens\":1970}}").addHeader("Content-Type","application/json"))
        srv.start()
        val client = MetaModelApiClient(baseUrl = srv.url("/").toString())
        val provider = MetaEmberProvider(fakeSecretStore(), client = client)
        val res = provider.generateAsset(AssetGenerationRequest("p1", OutputTargetSpec(ArtStyleId.LOW_POLY, GenerationSettings()), null, listOf("aGVsbG8=")))
        assertNull(res.error)
        val body = srv.takeRequest().body.readUtf8()
        assertTrue("generateAsset should send max_tokens 32768, was: " + body, body.contains("\"max_tokens\":32768"))
        assertTrue("generateAsset should send reasoning_effort medium, was: " + body, body.contains("\"reasoning_effort\":\"medium\""))
        srv.shutdown()
    }
    @Test fun analyzeReferenceSucceedsWithFencedJson() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"```json\\n{\\\"objectLabel\\\":\\\"Mug\\\",\\\"summary\\\":\\\"a mug\\\",\\\"visibleSides\\\":[\\\"front\\\"],\\\"missingViews\\\":[{\\\"id\\\":\\\"rear\\\",\\\"targetAngle\\\":\\\"Rear view\\\",\\\"plainLanguagePrompt\\\":\\\"Capture the back side of the object\\\",\\\"priority\\\":\\\"RECOMMENDED\\\",\\\"rationale\\\":\\\"Back is occluded\\\"}]}\\n```\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}").addHeader("Content-Type","application/json"))
        srv.start()
        val provider = MetaEmberProvider(fakeSecretStore(), client = MetaModelApiClient(baseUrl = srv.url("/").toString()))
        val res = provider.analyzeReference(AnalysisRequest("p1", CaptureMode.SNAP_PHOTO, listOf("aGVsbG8=")))
        assertNull(res.error)
        assertEquals("Mug", res.value!!.objectLabel)
        assertEquals(ViewPriority.RECOMMENDED, res.value!!.missingViews.first().priority)
        srv.shutdown()
    }
    @Test fun analyzeReferenceSucceedsWithStringMissingViews() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"{\\\"objectLabel\\\":\\\"Mug\\\",\\\"summary\\\":\\\"a mug\\\",\\\"visibleSides\\\":[\\\"front\\\"],\\\"missingViews\\\":[\\\"back\\\",\\\"bottom\\\"]}\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}").addHeader("Content-Type","application/json"))
        srv.start()
        val provider = MetaEmberProvider(fakeSecretStore(), client = MetaModelApiClient(baseUrl = srv.url("/").toString()))
        val res = provider.analyzeReference(AnalysisRequest("p1", CaptureMode.SNAP_PHOTO, listOf("aGVsbG8=")))
        assertNull(res.error)
        assertEquals(listOf("back", "bottom"), res.value!!.missingViews.map { it.targetAngle })
        assertTrue(res.value!!.missingViews.all { it.priority == ViewPriority.RECOMMENDED })
        srv.shutdown()
    }
    @Test fun analyzeReferenceSucceedsWithLowercasePrioritiesAndOmittedId() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"{\\\"objectLabel\\\":\\\"Mug\\\",\\\"summary\\\":\\\"a mug\\\",\\\"visibleSides\\\":[\\\"front\\\"],\\\"missingViews\\\":[{\\\"targetAngle\\\":\\\"Rear view\\\",\\\"plainLanguagePrompt\\\":\\\"Capture the back\\\",\\\"priority\\\":\\\"high\\\",\\\"rationale\\\":\\\"r1\\\"},{\\\"targetAngle\\\":\\\"Top view\\\",\\\"plainLanguagePrompt\\\":\\\"Capture the top\\\",\\\"priority\\\":\\\"required\\\",\\\"rationale\\\":\\\"r2\\\"}]}\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}").addHeader("Content-Type","application/json"))
        srv.start()
        val provider = MetaEmberProvider(fakeSecretStore(), client = MetaModelApiClient(baseUrl = srv.url("/").toString()))
        val res = provider.analyzeReference(AnalysisRequest("p1", CaptureMode.SNAP_PHOTO, listOf("aGVsbG8=")))
        assertNull(res.error)
        assertTrue(res.value!!.missingViews.all { it.priority == ViewPriority.REQUIRED })
        assertTrue(res.value!!.missingViews.all { it.id.isNotBlank() })
        srv.shutdown()
    }
    @Test fun generateAssetSurfacesValidatorViolations() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"{\\\"title\\\":\\\"Evil\\\",\\\"summary\\\":\\\"evil\\\",\\\"approximations\\\":[\\\"a\\\"],\\\"code\\\":\\\"function createAsset(THREE){ fetch('http://evil'); return new THREE.Group(); }\\\"}\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}").addHeader("Content-Type","application/json"))
        srv.start()
        val provider = MetaEmberProvider(fakeSecretStore(), client = MetaModelApiClient(baseUrl = srv.url("/").toString()))
        val res = provider.generateAsset(AssetGenerationRequest("p1", OutputTargetSpec(ArtStyleId.LOW_POLY, GenerationSettings()), null, listOf("aGVsbG8=")))
        assertTrue(res.error is ProviderError.InvalidResponseFormat)
        val reason = (res.error as ProviderError.InvalidResponseFormat).finishReason
        assertNotNull(reason)
        assertFalse(reason == "null")
        assertTrue("expected validator reason, was: " + reason, reason!!.startsWith("validator:"))
        srv.shutdown()
    }
    @Test fun generateAssetIncludesAnalysisSummaryWhenProvided() = runTest {
        val srv = MockWebServer()
        srv.enqueue(MockResponse().setResponseCode(200).setBody("{\"choices\":[{\"message\":{\"content\":\"{\\\"title\\\":\\\"Mug\\\",\\\"summary\\\":\\\"mug\\\",\\\"approximations\\\":[\\\"a\\\"],\\\"code\\\":\\\"function createAsset(THREE){ return new THREE.Group(); }\\\"}\"}}],\"usage\":{\"prompt_tokens\":89,\"completion_tokens\":1970}}").addHeader("Content-Type","application/json"))
        srv.start()
        val provider = MetaEmberProvider(fakeSecretStore(), client = MetaModelApiClient(baseUrl = srv.url("/").toString()))
        val analysis = AnalysisResult("Mug", "a ceramic mug", listOf("front"), emptyList())
        val res = provider.generateAsset(AssetGenerationRequest("p1", OutputTargetSpec(ArtStyleId.LOW_POLY, GenerationSettings()), analysis, listOf("aGVsbG8=")))
        assertNull(res.error)
        val body = srv.takeRequest().body.readUtf8()
        assertTrue("generateAsset should include analysis summary, was: " + body, body.contains("a ceramic mug"))
        srv.shutdown()
    }
    @Test fun usageCostCalculation() {
        val cost = MetaUsageCalculator.costUsd(2000, 1000)
        assertEquals(0.0007, cost, 1e-9)
    }
}
