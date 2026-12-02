package com.threedphotos.app

import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.core.security.SecretStoreApi
import com.threedphotos.app.core.storage.*
import com.threedphotos.app.feature.agent.*
import com.threedphotos.app.feature.renderer.*
import com.threedphotos.app.feature.settings.SettingsViewModel
import com.threedphotos.app.provider.ember.MetaUsageTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsAndRefineTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Before
    fun setUpMain() {
        kotlinx.coroutines.Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDownMain() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    // ---------- Settings ----------

    class FakeSecretStore : SecretStoreApi {
        private val values = mutableMapOf<String, String>()
        val saveCalls = mutableListOf<Pair<String, String>>()
        val clearCalls = mutableListOf<String>()

        override fun hasSecretFlow(slot: String): Flow<Boolean> =
            MutableStateFlow(values.containsKey(slot))

        override suspend fun hasSecret(slot: String): Boolean = values.containsKey(slot)

        override suspend fun saveSecret(slot: String, plaintext: String) {
            saveCalls.add(slot to plaintext)
            values[slot] = plaintext
        }

        override suspend fun readSecret(slot: String): String? = values[slot]

        override suspend fun clearSlot(slot: String) {
            clearCalls.add(slot)
            values.remove(slot)
        }
    }

    private fun makeSettingsVm(store: FakeSecretStore): SettingsViewModel {
        return SettingsViewModel(
            secretStore = store,
            registry = ProviderRegistry(emptyMap()),
            usageTracker = MetaUsageTracker(null)
        )
    }

    @Test fun sanitizeKeyRejectsBlank() {
        assertNull(SettingsViewModel.sanitizeKey(""))
        assertNull(SettingsViewModel.sanitizeKey("   "))
        assertEquals("abc", SettingsViewModel.sanitizeKey("  abc  "))
    }

    @Test fun saveKeyBlankDoesNotOverwriteExistingSecret() = runTest {
        val store = FakeSecretStore()
        store.saveSecret("ember_api_key", "existing-key")
        store.saveCalls.clear()
        val vm = makeSettingsVm(store)
        vm.saveKey("")
        vm.saveKey("   ")
        runCurrent()
        assertTrue(vm.isConfigured.value || store.hasSecret("ember_api_key"))
        assertEquals(0, store.saveCalls.size)
        assertEquals("existing-key", store.readSecret("ember_api_key"))
    }

    @Test fun saveKeyTrimsAndPersists() = runTest {
        val store = FakeSecretStore()
        val vm = makeSettingsVm(store)
        vm.saveKey("  new-key-123  ")
        runCurrent()
        assertEquals(listOf("ember_api_key" to "new-key-123"), store.saveCalls)
    }

    @Test fun clearKeyRemovesSecret() = runTest {
        val store = FakeSecretStore()
        store.saveSecret("ember_api_key", "k")
        val vm = makeSettingsVm(store)
        vm.clearKey()
        runCurrent()
        assertEquals(listOf("ember_api_key"), store.clearCalls)
        assertFalse(store.hasSecret("ember_api_key"))
    }

    // ---------- Agent refine / photo persist / trace monotonicity ----------

    class FakeAiProvider : AiProvider {
        override val providerId = "muse-ember"
        override val capabilities = ProviderCapabilities(
            supportsImageInput = true, supportsVideoInput = false, supportsTextOnlyInput = true,
            supportsUsageReporting = true, maxImageCount = 12, maxInlineVideoBytes = 64L * 1024 * 1024
        )
        val script = ArrayDeque<AgentChatResponse>()
        val seenMessages = mutableListOf<List<AgentChatTurn>>()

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
            seenMessages.add(messages.toList())
            val next = script.removeFirstOrNull()
                ?: return ProviderResult(error = ProviderError.InvalidResponseFormat("no scripted response"))
            return ProviderResult(value = next, usage = next.usage)
        }
    }

    class FakeSandboxBridge : SandboxBridge {
        var loadCallCount = 0
        override suspend fun loadAndInspect(code: String, timeoutMs: Long): SandboxInspectResult {
            loadCallCount++
            return SandboxInspectResult.Success(
                stats = BridgeStats(meshCount = 3, triangleCount = 42, boundingSize = listOf(1f)),
                snapshots = emptyList()
            )
        }
        override suspend fun verifyGlbExport(timeoutMs: Long): Result<ByteArray> =
            Result.success(ByteArray(12) { 1 })
    }

    inner class Harness {
        val filesDir: File = temp.newFolder("files_" + System.nanoTime())
        val store = MediaFileStore(filesDir)
        val index = FileBackedProjectIndex(filesDir)
        val repo = ProjectRepository(index, store)
        val provider = FakeAiProvider()
        val bridge = FakeSandboxBridge()
        fun controller(scope: CoroutineScope) = AgentSessionController(
            provider = provider, bridge = bridge, projectRepository = repo,
            mediaFileStore = store, usageTracker = null, maxSteps = 6, scope = scope
        )
    }

    private fun renderArgs(code: String, title: String = "T", summary: String = "S") =
        buildJsonObject {
            put("code_js", code); put("title", title); put("summary", summary)
            putJsonArray("approximations") { add("approx") }
        }.toString()

    private fun finalizeArgs(title: String = "Final", summary: String = "sum") =
        buildJsonObject {
            put("title", title); put("summary", summary)
            putJsonArray("approximations") { add("approx") }
        }.toString()

    private fun toolResp(vararg calls: AgentToolCall, usage: TokenUsage = TokenUsage(100, 50)) =
        AgentChatResponse(assistantText = null, toolCalls = calls.toList(), finishReason = "tool_calls", usage = usage)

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
        const val FAKE_IMAGE_B64 = "ZmFrZQ=="
    }

    @Test fun refineInjectsInitialCodeAndLoadsImmediately() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("c1", "render_and_inspect_3d", renderArgs(VALID_CODE_V2))))
        h.provider.script.add(toolResp(AgentToolCall("c2", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start(
            "refine1", listOf(FAKE_IMAGE_B64), "Low Poly", "make it red",
            initialCode = VALID_CODE, initialTitle = "Mug", initialSummary = "Blue mug",
            initialApproximations = listOf("approx")
        )
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        // Seeded code must appear in the first provider call's user message.
        assertTrue("expected initialCode in first provider call", h.provider.seenMessages.isNotEmpty())
        val first = h.provider.seenMessages.first()
        val userTexts = first.filter { it.role == "user" }.map { it.text ?: "" }
        assertTrue(userTexts.any { it.contains(VALID_CODE) })
        assertTrue(userTexts.any { it.contains("Mug") })
        // Immediate seeded load + one render call.
        assertTrue("expected >=2 bridge loads (seed + render), got " + h.bridge.loadCallCount, h.bridge.loadCallCount >= 2)
    }

    @Test fun finalizePersistsReferencePhoto() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("c1", "render_and_inspect_3d", renderArgs(VALID_CODE))))
        h.provider.script.add(toolResp(AgentToolCall("c2", "finalize_asset", finalizeArgs())))
        val c = h.controller(this)
        c.start("s_photo", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        val assets = h.index.listAssets()
        assertEquals(1, assets.size)
        val rec = assets.first()
        val photo = File(h.filesDir, "projects/" + rec.projectId + "/media/photo_upload.jpg")
        assertTrue(photo.exists())
        assertEquals("fake", String(photo.readBytes(), Charsets.UTF_8))
    }

    @Test fun inSessionFollowUpUpdatesInsteadOfDuplicatingAndStepsStayMonotonic() = runTest {
        val h = Harness()
        h.provider.script.add(toolResp(AgentToolCall("c1", "render_and_inspect_3d", renderArgs(VALID_CODE, "First", "s1"))))
        h.provider.script.add(toolResp(AgentToolCall("c2", "finalize_asset", finalizeArgs("First", "s1"))))
        val c = h.controller(this)
        c.start("s_dup", listOf(FAKE_IMAGE_B64), "", "goal")
        waitUntil { c.state.value.phase is AgentPhase.Completed }
        assertEquals(1, h.index.listAssets().size)

        // Follow-up refinement turn ending in another finalize must update, not duplicate.
        h.provider.script.add(toolResp(AgentToolCall("c3", "render_and_inspect_3d", renderArgs(VALID_CODE_V2, "Second", "s2"))))
        h.provider.script.add(toolResp(AgentToolCall("c4", "finalize_asset", finalizeArgs("Second", "s2"))))
        c.sendUserMessage("tweak it")
        waitUntil { c.state.value.trace.size >= 4 }
        val assets = h.index.listAssets()
        assertEquals(1, assets.size)
        assertEquals("Second", assets.first().title)

        val steps = c.state.value.trace.map { it.step }
        for (i in 1 until steps.size) {
            assertTrue("steps must be strictly increasing: " + steps, steps[i] > steps[i - 1])
        }
    }

    // ---------- Nav helper ----------

    @Test fun homeTabDoesNotRestoreState() {
        assertFalse(com.threedphotos.app.ui.navigation.shouldRestoreStateFor("home"))
        assertTrue(com.threedphotos.app.ui.navigation.shouldRestoreStateFor("snap"))
        assertTrue(com.threedphotos.app.ui.navigation.shouldRestoreStateFor("presets"))
    }
}
