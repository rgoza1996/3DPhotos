package com.threedphotos.app

import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.core.storage.*
import com.threedphotos.app.feature.agent.*
import com.threedphotos.app.feature.renderer.*
import com.threedphotos.app.provider.ember.MetaUsageTracker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentSessionControllerTest {
    @Rule @JvmField val temp = TemporaryFolder()

    class FakeAiProvider : AiProvider {
        override val providerId = "muse-ember"
        override val capabilities = ProviderCapabilities(
            supportsImageInput = true, supportsVideoInput = false, supportsTextOnlyInput = true,
            supportsUsageReporting = true, maxImageCount = 12, maxInlineVideoBytes = 64L * 1024 * 1024
        )
        val script = ArrayDeque<AgentChatResponse>()
        val seenMessages = mutableListOf<List<AgentChatTurn>>()
        var hangOnCall: Int? = null
        var callCount = 0
        val hangGate = CompletableDeferred<Unit>()

        override suspend fun validateConnection(): ProviderResult<Unit> = ProviderResult(value = Unit)
        override suspend fun analyzeReference(request: AnalysisRequest): ProviderResult<AnalysisResult> =
            ProviderResult(error = ProviderError.UnsupportedCapability())
        override suspend fun generateAsset(request: AssetGenerationRequest): ProviderResult<AssetGenerationResult> =
            ProviderResult(error = ProviderError.UnsupportedCapability())
        override suspend fun chatWithTools(
            messages: List<AgentChatTurn>,
            tools: List<AgentToolDefinition>,
            reasoningEffort: String,
            maxTokens: Int
        ): ProviderResult<AgentChatResponse> {
            callCount++
            seenMessages.add(messages.toList())
            if (callCount == hangOnCall) hangGate.await()
            val next = script.removeFirstOrNull()
                ?: return ProviderResult(error = ProviderError.InvalidResponseFormat("no scripted response"))
            return ProviderResult(value = next, usage = next.usage)
        }
    }

    class FakeSandboxBridge : SandboxBridge {
        val loadResults = ArrayDeque<SandboxInspectResult>()
        var loadCallCount = 0
        var glbBytes = ByteArray(123) { 1 }
        var failGlb = false

        fun cannedSuccess(): SandboxInspectResult = SandboxInspectResult.Success(
            stats = BridgeStats(meshCount = 3, triangleCount = 42, boundingSize = listOf(1f, 2f, 3f)),
            snapshots = listOf("front", "three_quarter", "side", "top").map { RenderSnapshot(it, "ZmFrZQ==") }
        )

        override suspend fun loadAndInspect(code: String, timeoutMs: Long): SandboxInspectResult {
            loadCallCount++
            return loadResults.removeFirstOrNull() ?: cannedSuccess()
        }

        override suspend fun verifyGlbExport(timeoutMs: Long): Result<ByteArray> =
            if (failGlb) Result.failure(IllegalStateException("glb boom")) else Result.success(glbBytes)
    }

    inner class Harness {
        val filesDir: File = temp.newFolder("files")
        val store = MediaFileStore(filesDir)
        val index = FileBackedProjectIndex(filesDir)
        val repo = ProjectRepository(index, store)
        val provider = FakeAiProvider()
        val bridge = FakeSandboxBridge()
        fun controller(scope: CoroutineScope, maxSteps: Int = 6) = AgentSessionController(
            provider = provider, bridge = bridge, projectRepository = repo,
            mediaFileStore = store, usageTracker = null, maxSteps = maxSteps, scope = scope
        )
    }

    private fun renderArgs(code: String, title: String = "T", summary: String = "S", approximations: List<String> = listOf("approx")) =
        buildJsonObject {
            put("code_js", code); put("title", title); put("summary", summary)
            putJsonArray("approximations") { approximations.forEach { add(it) } }
        }.toString()

    private fun finalizeArgs(title: String = "Final", summary: String = "sum") =
        buildJsonObject {
            put("title", title); put("summary", summary)
            putJsonArray("approximations") { add("approx") }
        }.toString()

    private fun toolResp(vararg calls: AgentToolCall, usage: TokenUsage = TokenUsage(100, 50)) =
        AgentChatResponse(
            assistantText = null,
            toolCalls = calls.toList(),
            finishReason = "tool_calls",
            usage = usage
        )

    private fun noToolResp(usage: TokenUsage = TokenUsage(10, 5)) =
        AgentChatResponse(assistantText = "done", toolCalls = emptyList(), finishReason = "stop", usage = usage)

    private fun askArgs(question: String) =
        buildJsonObject { put("question", question); put("requested_media", "none") }.toString()

    private fun TestScope.waitUntil(cond: () -> Boolean) {
        var guard = 0
        while (!cond()) {
            if (++guard > 5000) error("timeout waiting for condition")
            runCurrent()
        }
    }

    companion object {
        const val VALID_CODE = "function createAsset(THREE) { var g = new THREE.Group(); var m = new THREE.Mesh(new THREE.BoxGeometry(1, 1, 1)); g.add(m); return g; }"
        const val VALID_CODE_V2 = "function createAsset(THREE) { var g = new THREE.Group(); var m = new THREE.Mesh(new THREE.BoxGeometry(1, 1, 1)); var n = new THREE.Mesh(new THREE.BoxGeometry(1, 1, 1)); g.add(m); g.add(n); return g; }"
        const val INVALID_CODE = "function createAsset(THREE) { fetch('https://example.com'); return new THREE.Group(); }"
        const val FAKE_IMAGE_B64 = "ZmFrZQ=="
    }

    @Test fun multiTurnLoop() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "render_and_inspect_3d", renderArgs(VALID_CODE_V2))))
        h.provider.script.add(toolResp(AgentToolCall("call_3", "verify_glb_export", "{}")))
        h.provider.script.add(toolResp(AgentToolCall("call_4", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start("s1", listOf(FAKE_IMAGE_B64), "Low Poly", "make a thing")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        val s = c.state.value
        assertTrue(s.trace.size >= 4)
        assertEquals(listOf("render_and_inspect_3d", "render_and_inspect_3d", "verify_glb_export", "finalize_asset"), s.trace.map { it.toolName })
        assertTrue(s.totalPromptTokens > 0)
        assertTrue(s.totalCompletionTokens > 0)
        assertTrue(s.estimatedCostUsd > 0)
        val assets = h.index.listAssets()
        assertEquals(1, assets.size)
        val rec = assets.first()
        assertEquals("muse-ember", rec.providerId)
        assertEquals("muse-ember-1.0", rec.modelId)
        val assetFile = File(h.filesDir, "projects/" + rec.projectId + "/outputs/" + rec.assetId + "/asset.js")
        assertTrue(assetFile.exists())
        assertEquals(VALID_CODE_V2, assetFile.readText())
        assertTrue(s.currentCodeJs == VALID_CODE_V2)
    }

    @Test fun staticValidatorFeedback() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(INVALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_3", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start("s2", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        assertEquals(1, h.bridge.loadCallCount)
        val first = c.state.value.trace.first()
        assertEquals("render_and_inspect_3d", first.toolName)
        assertNotNull(first.error)
        assertEquals(1, h.index.listAssets().size)
    }

    @Test fun runtimeFeedback() = runTest {
        val h = Harness()
        h.bridge.loadResults.add(SandboxInspectResult.Failure("RUNTIME_ERROR", "boom"))
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_3", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start("s3", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        assertEquals(2, h.bridge.loadCallCount)
        val first = c.state.value.trace.first()
        assertNotNull(first.error)
        assertTrue(first.error!!.contains("boom"))
        val errorFedBack = h.provider.seenMessages.any { msgs ->
            msgs.any { it.role == "tool" && it.toolResult?.contains("boom") == true }
        }
        assertTrue(errorFedBack)
        assertEquals(1, h.index.listAssets().size)
    }

    @Test fun askUserPauseResume() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("call_1", "ask_user", askArgs("Which color?"))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_3", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start("s4", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.WaitingForUser }
        assertEquals("Which color?", (c.state.value.phase as AgentPhase.WaitingForUser).prompt)
        c.submitUserReply("red box", listOf(FAKE_IMAGE_B64))
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        assertEquals(1, h.index.listAssets().size)
        val answerInToolResult = h.provider.seenMessages.any { msgs ->
            msgs.any { it.role == "tool" && it.toolName == "ask_user" && it.toolResult?.contains("red box") == true }
        }
        assertTrue(answerInToolResult)
        val imageTurnSeen = h.provider.seenMessages.any { msgs ->
            msgs.any { it.role == "user" && it.text == "red box" && it.imagesBase64.isNotEmpty() }
        }
        assertTrue(imageTurnSeen)
    }

    @Test fun cancelPreservesDraft() = runTest {
        val h = Harness()
        h.provider.hangOnCall = 2
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        val c = h.controller(this)
        c.start("s5", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.currentCodeJs != null }
        c.cancel()
        assertTrue(c.state.value.phase is AgentPhase.Canceled)
        assertEquals(VALID_CODE, c.state.value.currentCodeJs)
        assertTrue(h.index.listAssets().isEmpty())
    }

    class HangingBridge(
        private val delegate: FakeSandboxBridge = FakeSandboxBridge(),
        val gate: CompletableDeferred<Unit> = CompletableDeferred()
    ) : SandboxBridge {
        var calls = 0
        override suspend fun loadAndInspect(code: String, timeoutMs: Long): SandboxInspectResult {
            calls++
            if (calls == 1) gate.await()
            return delegate.loadAndInspect(code, timeoutMs)
        }
        override suspend fun verifyGlbExport(timeoutMs: Long): Result<ByteArray> = delegate.verifyGlbExport(timeoutMs)
    }

    class CountingStore : com.threedphotos.app.provider.ember.UsageStore {
        var rec = 0
        override suspend fun load(): Triple<Int,Int,Int> = Triple(rec, 0, 0)
        override suspend fun record(promptTokens: Int, completionTokens: Int) { rec++ }
        override suspend fun reset() { rec = 0 }
    }

    private fun ToolResp2(vararg calls: AgentToolCall, usage: TokenUsage = TokenUsage(100, 50)) = toolResp(*calls, usage = usage)

    @Test fun steeringQueuedWhileBridgeSuspendedDrainsAfterTool() = runTest {
        val h = Harness()
        val hang = HangingBridge()
        val ctrl = AgentSessionController(provider = h.provider, bridge = hang, projectRepository = h.repo, mediaFileStore = h.store, usageTracker = null, maxSteps = 6, scope = this)
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(noToolResp())
        ctrl.start("s_steer", listOf(FAKE_IMAGE_B64), "", "goal")
        // At this point first provider call returned, bridge is suspended in loadAndInspect
        ctrl.sendUserMessage("make it red")
        // Should be queued, not yet in chatMessages for next call, bubble shows isQueued
        val queued = ctrl.state.value.messages.filter { it.isQueued }
        assertTrue("expected 1 queued bubble, got " + queued.size, queued.size == 1)
        assertEquals("make it red", queued.first().text)
        hang.gate.complete(Unit)
        waitUntil { ctrl.state.value.phase is AgentPhase.Completed }
        // isQueued cleared after drain
        assertTrue(ctrl.state.value.messages.all { !it.isQueued })
        // Second provider call must contain tool result BEFORE steering note
        assertTrue(h.provider.seenMessages.size >= 2)
        val second = h.provider.seenMessages[1]
        val toolIdx = second.indexOfFirst { it.role == "tool" }
        val steerIdx = second.indexOfFirst { it.role == "user" && it.text?.contains("User steering note while building:") == true }
        assertTrue("toolIdx=$toolIdx steerIdx=$steerIdx", toolIdx >= 0 && steerIdx >= 0 && toolIdx < steerIdx)
    }

    @Test fun steeringDuringFinalizeKeepsRunning() = runTest {
        val h = Harness()
        h.provider.hangOnCall = 2
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "finalize_asset", finalizeArgs())))
        h.provider.script.add(toolResp(AgentToolCall("call_3", "render_and_inspect_3d", renderArgs(VALID_CODE_V2))))
        h.provider.script.add(toolResp(AgentToolCall("call_4", "finalize_asset", finalizeArgs("Final2"))))
        val c = h.controller(this)
        c.start("s_fin", listOf(FAKE_IMAGE_B64), "", "goal")
        // wait for first render done and second call hanging
        waitUntil { c.state.value.currentCodeJs != null }
        // second call is hanging in chatWithTools; queue steering — it will be seen by finalize branch after hang releases
        c.sendUserMessage("add gold cuff")
        h.provider.hangGate.complete(Unit)
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        // Because steering deferred the first finalize, a second render must have happened
        assertTrue("expected 2 renders, got " + h.bridge.loadCallCount, h.bridge.loadCallCount == 2)
        assertEquals(VALID_CODE_V2, c.state.value.currentCodeJs)
    }

    @Test fun postCompletionTextOnlyReplyAppendsWithoutOverwrite() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start("s_conv", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        val beforeCount = h.index.listAssets().size
        val beforeCode = c.state.value.currentCodeJs
        // conversational follow-up, text-only
        h.provider.script.add(AgentChatResponse(assistantText = "It looks like matte plastic.", toolCalls = emptyList(), finishReason = "stop", usage = TokenUsage(5,5)))
        c.sendUserMessage("what material is it?")
        waitUntil { c.state.value.phase is AgentPhase.Completed && c.state.value.messages.any { it.text == "It looks like matte plastic." } }
        // asset unchanged, code unchanged
        assertEquals(beforeCount, h.index.listAssets().size)
        assertEquals(beforeCode, c.state.value.currentCodeJs)
    }

    @Test fun doesNotDoubleRecordAndPersistsStyleAndCapture() = runTest {
        val h = Harness()
        val store = CountingStore()
        val tracker = MetaUsageTracker(store)
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "finalize_asset", finalizeArgs())))
        val c = AgentSessionController(provider = h.provider, bridge = h.bridge, projectRepository = h.repo, mediaFileStore = h.store, usageTracker = tracker, maxSteps = 6, scope = this)
        c.start("s_style", listOf(FAKE_IMAGE_B64), "Pixelated", "goal", styleId = ArtStyleId.PIXELATED, captureMode = CaptureMode.PRO_VIDEO)
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        // controller must NOT double-record; onDecodedResponse is the only recorder, and no client was used here
        assertEquals("controller must not call usageTracker.record", 0, store.rec)
        assertTrue(c.state.value.totalPromptTokens > 0)
        val rec = h.index.listAssets().first()
        assertEquals(ArtStyleId.PIXELATED, rec.styleId)
        assertEquals(CaptureMode.PRO_VIDEO, rec.captureMode)
    }

    @Test fun perStepStatsRecorded() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("call_1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("call_2", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start("s_stats", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        val renderEntry = c.state.value.trace.first { it.toolName == "render_and_inspect_3d" }
        assertEquals(3, renderEntry.meshCount)
        assertEquals(42, renderEntry.triangleCount)
    }

    @Test fun finalizeBeforeRenderRejected() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("call_1", "finalize_asset", finalizeArgs())))
        h.provider.script.add(noToolResp())
        val c = h.controller(this)
        c.start("s6", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        assertTrue(h.index.listAssets().isEmpty())
        val rejected = h.provider.seenMessages.any { msgs ->
            msgs.any { it.role == "tool" && it.toolName == "finalize_asset" && it.toolResult?.contains("Must render_and_inspect_3d first") == true }
        }
        assertTrue(rejected)
    }
}
