package com.threedphotos.app.feature.agent

import androidx.lifecycle.ViewModel
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.core.prompts.ThreeJsStaticValidator
import com.threedphotos.app.core.storage.MediaFileStore
import com.threedphotos.app.core.storage.ProjectRepository
import com.threedphotos.app.feature.renderer.BridgeStats
import com.threedphotos.app.feature.renderer.RenderSnapshot
import com.threedphotos.app.feature.renderer.SandboxBridge
import com.threedphotos.app.feature.renderer.SandboxInspectResult
import com.threedphotos.app.provider.ember.MetaUsageCalculator
import com.threedphotos.app.provider.ember.MetaUsageTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

data class AgentTraceEntry(
    val step: Int,
    val toolName: String,
    val summary: String,
    val thumbnailBase64: List<String> = emptyList(),
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val costUsd: Double = 0.0,
    val error: String? = null,
    val meshCount: Int? = null,
    val triangleCount: Int? = null
)

data class AgentChatMessage(
    val role: String,
    val text: String,
    val imagesBase64: List<String> = emptyList(),
    val id: String = UUID.randomUUID().toString(),
    val isQueued: Boolean = false
)

data class QueuedSteering(val messageId: String, val text: String, val imagesBase64: List<String> = emptyList())

sealed interface AgentPhase {
    data object Idle : AgentPhase
    data class Running(val step: Int, val maxSteps: Int, val statusLabel: String) : AgentPhase
    data class WaitingForUser(val prompt: String) : AgentPhase
    data object Completed : AgentPhase
    data object Canceled : AgentPhase
    data class Failed(val message: String) : AgentPhase
}

data class AgentSessionState(
    val phase: AgentPhase = AgentPhase.Idle,
    val currentCodeJs: String? = null,
    val currentTitle: String = "",
    val currentSummary: String = "",
    val currentApproximations: List<String> = emptyList(),
    val currentStats: BridgeStats? = null,
    val latestSnapshots: List<RenderSnapshot> = emptyList(),
    val trace: List<AgentTraceEntry> = emptyList(),
    val messages: List<AgentChatMessage> = emptyList(),
    val totalPromptTokens: Int = 0,
    val totalCompletionTokens: Int = 0,
    val estimatedCostUsd: Double = 0.0,
    val glbVerified: Boolean = false,
    val glbByteLength: Int? = null
)

object AgentToolSchemas {
    val renderAndInspect = AgentToolDefinition(
        name = "render_and_inspect_3d",
        description = "Render Three.js code in the sandbox and return inspection snapshots plus geometry stats. Use this to visually self-critique the current draft against the reference images before refining.",
        parametersSchemaJson = """{"type":"object","properties":{"code_js":{"type":"string","description":"Three.js code with createAsset(THREE) entry function"},"title":{"type":"string"},"summary":{"type":"string"},"approximations":{"type":"array","items":{"type":"string"}},"critique_notes":{"type":"string","description":"Optional notes on what you compared against the reference"}},"required":["code_js","title","summary","approximations"]}"""
    )
    val askUser = AgentToolDefinition(
        name = "ask_user",
        description = "Ask the user a clarifying question. Use when the reference or goal is ambiguous before continuing.",
        parametersSchemaJson = """{"type":"object","properties":{"question":{"type":"string"},"requested_media":{"type":"string","enum":["none","photo","video"]},"target_angle":{"type":"string"}},"required":["question","requested_media"]}"""
    )
    val verifyGlbExport = AgentToolDefinition(
        name = "verify_glb_export",
        description = "Verify that the currently rendered asset exports to a valid GLB. Call after inspection looks good.",
        parametersSchemaJson = """{"type":"object","properties":{},"required":[]}"""
    )
    val finalizeAsset = AgentToolDefinition(
        name = "finalize_asset",
        description = "Persist the current rendered draft as a saved asset. Requires a prior successful render_and_inspect_3d.",
        parametersSchemaJson = """{"type":"object","properties":{"title":{"type":"string"},"summary":{"type":"string"},"approximations":{"type":"array","items":{"type":"string"}}},"required":["title","summary","approximations"]}"""
    )
    val tools: List<AgentToolDefinition> = listOf(renderAndInspect, askUser, verifyGlbExport, finalizeAsset)

    const val SYSTEM_PROMPT = "You are a collaborative 3D studio partner (Meta Muse Ember). During builds and edits: call render_and_inspect_3d to build and inspect the 4 rendered angles (front, three_quarter, side, top) against the reference photo(s); self-critique proportions, silhouette, colors and details; refine at least once with improved code when improvements are visible; incorporate any queued user steering notes (prefixed 'User steering note while building:') immediately on the next step; call verify_glb_export after inspection looks good, then finalize_asset. You MAY include concise 1-2 sentence conversational notes for the user alongside tool calls. After finalize_asset succeeds, emit a concise helpful summary (e.g. Saved '<title>' (<meshes> meshes, <tris> tris, GLB verified). Ask me anything about this model or tell me what you'd like to tweak!). When the user asks a question or discusses the result in follow-up chat without needing geometry edits, answer directly in concise conversational text with no forced tool calls. When the user requests visual or geometry changes, call render_and_inspect_3d to apply and visually verify the change, then verify_glb_export and finalize_asset. Call ask_user only when the goal or reference is genuinely ambiguous. All code must be a single createAsset(THREE) function with clean Three.js geometry (no fetch, no eval, no external URLs)."
}

class AgentSessionController(
    private val provider: AiProvider,
    private val bridge: SandboxBridge,
    private val projectRepository: ProjectRepository,
    private val mediaFileStore: MediaFileStore,
    private val usageTracker: MetaUsageTracker? = null,
    private val maxSteps: Int = 6,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(AgentSessionState())
    val state: StateFlow<AgentSessionState> = _state

    private var runJob: Job? = null
    private var projectId: String = UUID.randomUUID().toString()
    private val chatMessages = mutableListOf<AgentChatTurn>()
    private var finalized = false
    private var pendingQuestion: CompletableDeferred<AskReply>? = null
    private var chosenStyle: ArtStyleId = ArtStyleId.LOW_POLY
    private var chosenCaptureMode: CaptureMode = CaptureMode.SNAP_PHOTO
    private var savedAssetId: String? = null
    private var traceStepCounter: Int = 0
    private var pendingReferenceImages: List<String> = emptyList()
    private val steeringLock = Any()
    private val pendingSteeringQueue = mutableListOf<QueuedSteering>()

    private data class AskReply(val text: String, val imagesBase64: List<String>, val skipped: Boolean)

    fun start(sessionId: String, referenceImagesBase64: List<String>, styleLabel: String, userGoal: String?, styleId: ArtStyleId = ArtStyleId.LOW_POLY, captureMode: CaptureMode = CaptureMode.SNAP_PHOTO, initialCode: String? = null, initialTitle: String = "", initialSummary: String = "", initialApproximations: List<String> = emptyList()) {
        if (runJob?.isActive == true) return
        chosenStyle = styleId
        chosenCaptureMode = captureMode
        projectId = UUID.randomUUID().toString()
        finalized = false
        savedAssetId = null
        traceStepCounter = 0
        pendingReferenceImages = referenceImagesBase64
        synchronized(steeringLock) { pendingSteeringQueue.clear() }
        chatMessages.clear()
        chatMessages.add(AgentChatTurn(role = "system", text = AgentToolSchemas.SYSTEM_PROMPT))
        val goalText = userGoal?.takeIf { it.isNotBlank() } ?: "Create a 3D model from the reference images."
        val seeded = initialCode?.takeIf { it.isNotBlank() }
        // Refine sessions: include the existing asset context + Three.js code so
        // Ember actually sees what it is refining.
        val initialUserText = if (seeded != null) {
            buildString {
                append("Refine this existing 3D asset")
                if (initialTitle.isNotBlank()) append(" ('$initialTitle')")
                append(".")
                if (initialSummary.isNotBlank()) append(" Summary: $initialSummary")
                append("\nCurrent Three.js code:\n```js\n")
                append(seeded)
                append("\n```\nInspect or improve it based on the reference image(s) and user goal: ")
                append(goalText)
            }
        } else {
            goalText + if (styleLabel.isNotBlank()) " Style: $styleLabel." else ""
        }
        chatMessages.add(AgentChatTurn(role = "user", text = initialUserText, imagesBase64 = referenceImagesBase64))
        _state.value = AgentSessionState(
            phase = AgentPhase.Running(0, maxSteps, "Starting"),
            currentCodeJs = seeded,
            currentTitle = if (seeded != null) initialTitle else "",
            currentSummary = if (seeded != null) initialSummary else "",
            currentApproximations = if (seeded != null) initialApproximations else emptyList(),
            messages = listOf(AgentChatMessage(role = "user", text = goalText, imagesBase64 = referenceImagesBase64))
        )
        runJob = scope.launch {
            // Load the seeded asset into the sandbox immediately so the existing
            // model is visible upon entering Refine (viewport + bridge state).
            if (seeded != null) {
                try { bridge.loadAndInspect(seeded) } catch (_: Exception) {}
            }
            runLoop(maxSteps)
        }
    }

    fun cancel() {
        runJob?.cancel()
        _state.value = _state.value.copy(phase = AgentPhase.Canceled)
    }

    fun submitUserReply(text: String, additionalImagesBase64: List<String> = emptyList()) {
        val deferred = pendingQuestion ?: return
        pendingQuestion = null
        deferred.complete(AskReply(text, additionalImagesBase64, skipped = false))
    }

    fun skipUserQuestion() {
        val deferred = pendingQuestion ?: return
        pendingQuestion = null
        deferred.complete(AskReply("", emptyList(), skipped = true))
    }

    fun sendUserMessage(text: String, additionalImagesBase64: List<String> = emptyList()) {
        val phase = _state.value.phase
        if (phase is AgentPhase.WaitingForUser) {
            submitUserReply(text, additionalImagesBase64)
            return
        }
        if (runJob?.isActive == true) {
            val id = UUID.randomUUID().toString()
            synchronized(steeringLock) { pendingSteeringQueue.add(QueuedSteering(id, text, additionalImagesBase64)) }
            _state.update { it.copy(messages = it.messages + AgentChatMessage(role = "user", text = text, imagesBase64 = additionalImagesBase64, id = id, isQueued = true)) }
            return
        }
        if (chatMessages.isEmpty()) {
            chatMessages.add(AgentChatTurn(role = "system", text = AgentToolSchemas.SYSTEM_PROMPT))
        }
        chatMessages.add(AgentChatTurn(role = "user", text = text, imagesBase64 = additionalImagesBase64))
        _state.update { it.copy(phase = AgentPhase.Running(0, 4, "Refining"), messages = it.messages + AgentChatMessage(role = "user", text = text, imagesBase64 = additionalImagesBase64), glbVerified = if (finalized) false else it.glbVerified) }
        runJob = scope.launch { runLoop(4) }
    }

    fun sendFollowUpInstruction(text: String, additionalImagesBase64: List<String> = emptyList()) {
        sendUserMessage(text, additionalImagesBase64)
    }

    private fun drainSteeringQueue(): Boolean {
        val drained: List<QueuedSteering>
        synchronized(steeringLock) {
            if (pendingSteeringQueue.isEmpty()) return false
            drained = pendingSteeringQueue.toList()
            pendingSteeringQueue.clear()
        }
        val ids = drained.map { it.messageId }.toSet()
        _state.update { cur ->
            val msgs = cur.messages.map { m -> if (m.id in ids) m.copy(isQueued = false) else m }
            cur.copy(messages = msgs)
        }
        for (q in drained) {
            val prefixed = "User steering note while building: " + q.text
            chatMessages.add(AgentChatTurn(role = "user", text = prefixed, imagesBase64 = q.imagesBase64))
        }
        return true
    }

    private suspend fun runLoop(stepBudget: Int) {
        try {
            runSteps(stepBudget)
        } catch (e: CancellationException) {
            _state.value = _state.value.copy(phase = AgentPhase.Canceled)
            throw e
        }
    }

    private suspend fun runSteps(stepBudget: Int) {
        for (step in 1..stepBudget) {
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(phase = AgentPhase.Running(step, stepBudget, "Step $step of $stepBudget")) }
            val res = provider.chatWithTools(chatMessages.toList(), AgentToolSchemas.tools)
            if (res.error != null || res.value == null) {
                val message = res.error?.message ?: "provider error"
                _state.update {
                    it.copy(
                        phase = AgentPhase.Failed(message),
                        trace = it.trace + AgentTraceEntry(step = ++traceStepCounter, toolName = "chat", summary = message.take(120), error = message)
                    )
                }
                return
            }
            val answer = res.value!!
            val usage = res.usage ?: answer.usage
            val promptDelta = usage.promptTokens
            val completionDelta = usage.completionTokens
            _state.update {
                val totalPrompt = it.totalPromptTokens + promptDelta
                val totalCompletion = it.totalCompletionTokens + completionDelta
                it.copy(
                    totalPromptTokens = totalPrompt,
                    totalCompletionTokens = totalCompletion,
                    estimatedCostUsd = MetaUsageCalculator.costUsd(totalPrompt, totalCompletion)
                )
            }
            chatMessages.add(AgentChatTurn(role = "assistant", text = answer.assistantText, toolCalls = answer.toolCalls))
            answer.assistantText?.takeIf { it.isNotBlank() }?.let { bubble ->
                _state.update { it.copy(messages = it.messages + AgentChatMessage(role = "assistant", text = bubble)) }
            }
            if (answer.toolCalls.isEmpty()) {
                _state.update { it.copy(phase = AgentPhase.Completed) }
                return
            }
            for (toolCall in answer.toolCalls) {
                currentCoroutineContext().ensureActive()
                val outcome = executeTool(toolCall, step, promptDelta, completionDelta)
                if (outcome == ToolOutcome.STOP) return
            }
            // Safe boundary draining: after all tool results + snapshot turns are appended
            drainSteeringQueue()
        }
        if (!finalized && _state.value.currentCodeJs != null) {
            finalizeFromArgs(projectId, null, null, emptyList())
        }
        _state.update { it.copy(phase = AgentPhase.Completed) }
    }

    private enum class ToolOutcome { CONTINUE, STOP }

    private suspend fun executeTool(toolCall: AgentToolCall, step: Int, promptDelta: Int, completionDelta: Int): ToolOutcome {
        val cost = MetaUsageCalculator.costUsd(promptDelta, completionDelta)
        fun trace(toolName: String, summary: String, thumbnails: List<String> = emptyList(), error: String? = null, meshCount: Int? = null, triangleCount: Int? = null) {
            _state.update {
                it.copy(trace = it.trace + AgentTraceEntry(step = ++traceStepCounter, toolName = toolName, summary = summary.take(120), thumbnailBase64 = thumbnails, promptTokens = promptDelta, completionTokens = completionDelta, costUsd = cost, error = error, meshCount = meshCount, triangleCount = triangleCount))
            }
        }
        fun toolResult(name: String, resultJson: String) {
            chatMessages.add(AgentChatTurn(role = "tool", toolCallId = toolCall.id, toolName = name, toolResult = resultJson))
        }
        return when (toolCall.name) {
            "render_and_inspect_3d" -> {
                val codeJs = argString(toolCall.argumentsJson, "code_js")
                val title = argString(toolCall.argumentsJson, "title") ?: ""
                val summary = argString(toolCall.argumentsJson, "summary") ?: ""
                val approximations = argStringList(toolCall.argumentsJson, "approximations")
                if (codeJs.isNullOrBlank()) {
                    val result = buildJsonObject { put("ok", false); put("stage", "static_validator"); putJsonArray("violations") { add("missing code_js") } }.toString()
                    toolResult("render_and_inspect_3d", result)
                    trace("render_and_inspect_3d", "static validation failed: missing code_js", error = "missing code_js")
                    ToolOutcome.CONTINUE
                } else {
                    val validation = ThreeJsStaticValidator.validate(codeJs)
                    if (!validation.isValid) {
                        val result = buildJsonObject { put("ok", false); put("stage", "static_validator"); putJsonArray("violations") { validation.violations.forEach { add(it) } } }.toString()
                        toolResult("render_and_inspect_3d", result)
                        trace("render_and_inspect_3d", "static validation failed: ${validation.violations.joinToString(", ")}", error = validation.violations.joinToString(", "))
                        ToolOutcome.CONTINUE
                    } else {
                        when (val inspected = bridge.loadAndInspect(codeJs)) {
                            is SandboxInspectResult.Failure -> {
                                val result = buildJsonObject { put("ok", false); put("stage", "runtime"); put("errorCode", inspected.code); put("message", inspected.message) }.toString()
                                toolResult("render_and_inspect_3d", result)
                                trace("render_and_inspect_3d", "runtime failure ${inspected.code}: ${inspected.message}", error = inspected.message)
                                ToolOutcome.CONTINUE
                            }
                            is SandboxInspectResult.Success -> {
                                val snapshotImages = inspected.snapshots.map { it.base64Jpeg }
                                _state.update {
                                    it.copy(currentCodeJs = codeJs, currentTitle = title, currentSummary = summary, currentApproximations = approximations, currentStats = inspected.stats, latestSnapshots = inspected.snapshots)
                                }
                                val result = buildJsonObject {
                                    put("ok", true)
                                    put("stats", buildJsonObject { put("meshCount", inspected.stats.meshCount); put("triangleCount", inspected.stats.triangleCount); putJsonArray("boundingSize") { inspected.stats.boundingSize.forEach { add(JsonPrimitive(it)) } } })
                                    putJsonArray("snapshotAngles") { inspected.snapshots.forEach { add(it.angle) } }
                                }.toString()
                                toolResult("render_and_inspect_3d", result)
                                trace("render_and_inspect_3d", "render ok meshes=${inspected.stats.meshCount} tris=${inspected.stats.triangleCount}", thumbnails = snapshotImages, meshCount = inspected.stats.meshCount, triangleCount = inspected.stats.triangleCount)
                                if (snapshotImages.isNotEmpty()) {
                                    chatMessages.add(AgentChatTurn(role = "user", text = "Inspection snapshots attached (front, three_quarter, side, top). Compare against the reference images and critique. If the draft looks good, call verify_glb_export then finalize_asset; otherwise call render_and_inspect_3d with refined code.", imagesBase64 = snapshotImages))
                                }
                                ToolOutcome.CONTINUE
                            }
                        }
                    }
                }
            }
            "ask_user" -> {
                val question = argString(toolCall.argumentsJson, "question") ?: "Could you clarify?"
                _state.update { it.copy(phase = AgentPhase.WaitingForUser(question), messages = it.messages + AgentChatMessage(role = "assistant", text = question)) }
                val deferred = CompletableDeferred<AskReply>()
                pendingQuestion = deferred
                val reply = deferred.await()
                _state.update { it.copy(phase = AgentPhase.Running(step, maxSteps, "Step $step")) }
                val result = if (reply.skipped) {
                    buildJsonObject { put("skipped", true) }.toString()
                } else {
                    _state.update { it.copy(messages = it.messages + AgentChatMessage(role = "user", text = reply.text, imagesBase64 = reply.imagesBase64)) }
                    buildJsonObject { put("ok", true); put("answer", reply.text) }.toString()
                }
                toolResult("ask_user", result)
                if (!reply.skipped && reply.imagesBase64.isNotEmpty()) {
                    chatMessages.add(AgentChatTurn(role = "user", text = reply.text, imagesBase64 = reply.imagesBase64))
                }
                trace("ask_user", if (reply.skipped) "question skipped" else "user answered: ${reply.text}")
                ToolOutcome.CONTINUE
            }
            "verify_glb_export" -> {
                val verified = bridge.verifyGlbExport()
                val verifyFailure = verified.exceptionOrNull()
                if (verifyFailure != null) {
                    val message = verifyFailure.message ?: "GLB verification failed"
                    toolResult("verify_glb_export", buildJsonObject { put("ok", false); put("error", message) }.toString())
                    trace("verify_glb_export", "GLB verification failed: $message", error = message)
                } else {
                    val bytes = verified.getOrThrow()
                    _state.update { it.copy(glbVerified = true, glbByteLength = bytes.size) }
                    toolResult("verify_glb_export", buildJsonObject { put("ok", true); put("byteLength", bytes.size) }.toString())
                    trace("verify_glb_export", "GLB verified ${bytes.size} bytes")
                }
                ToolOutcome.CONTINUE
            }
            "finalize_asset" -> {
                // Drain steering right before finalize stops the loop; if queued, keep running
                val hasQueued = synchronized(steeringLock) { pendingSteeringQueue.isNotEmpty() }
                if (hasQueued) {
                    drainSteeringQueue()
                    toolResult("finalize_asset", buildJsonObject { put("ok", false); put("error", "Steering queued; continuing to apply user steering before finalize") }.toString())
                    trace("finalize_asset", "deferred: steering queued, continuing loop")
                    ToolOutcome.CONTINUE
                } else if (_state.value.currentCodeJs == null) {
                    toolResult("finalize_asset", buildJsonObject { put("ok", false); put("error", "Must render_and_inspect_3d first") }.toString())
                    trace("finalize_asset", "rejected: no rendered draft", error = "Must render_and_inspect_3d first")
                    ToolOutcome.CONTINUE
                } else {
                    val title = argString(toolCall.argumentsJson, "title")
                    val summary = argString(toolCall.argumentsJson, "summary")
                    val approximations = argStringList(toolCall.argumentsJson, "approximations")
                    val result = finalizeFromArgs(projectId, title, summary, approximations)
                    toolResult("finalize_asset", result)
                    val ok = result.contains("\"ok\":true")
                    val stats = _state.value.currentStats
                    trace("finalize_asset", if (ok) "finalized" else "finalize failed", error = if (ok) null else result, meshCount = stats?.meshCount, triangleCount = stats?.triangleCount)
                    if (ok) {
                        val finalTitle = title?.takeIf { it.isNotBlank() } ?: _state.value.currentTitle.ifBlank { "Untitled" }
                        val meshes = stats?.meshCount ?: 0
                        val tris = stats?.triangleCount ?: 0
                        val verified = _state.value.glbVerified
                        val msg = "Saved '$finalTitle' ($meshes meshes, $tris tris" + (if (verified) ", GLB verified" else "") + "). Ask me anything about this model or tell me what you'd like to tweak!"
                        _state.update { it.copy(phase = AgentPhase.Completed, messages = it.messages + AgentChatMessage(role = "assistant", text = msg)) }
                        ToolOutcome.STOP
                    } else {
                        ToolOutcome.CONTINUE
                    }
                }
            }
            else -> {
                toolResult(toolCall.name, buildJsonObject { put("ok", false); put("error", "unknown tool ${toolCall.name}") }.toString())
                trace(toolCall.name, "unknown tool", error = "unknown tool ${toolCall.name}")
                ToolOutcome.CONTINUE
            }
        }
    }

    private fun finalizeFromArgs(pid: String, titleArg: String?, summaryArg: String?, approximationsArg: List<String>): String {
        val snapshot = _state.value
        val code = snapshot.currentCodeJs ?: return buildJsonObject { put("ok", false); put("error", "Must render_and_inspect_3d first") }.toString()
        val title = titleArg?.takeIf { it.isNotBlank() } ?: snapshot.currentTitle.ifBlank { "Untitled" }
        val summary = summaryArg?.takeIf { it.isNotBlank() } ?: snapshot.currentSummary
        val approximations = approximationsArg.ifEmpty { snapshot.currentApproximations }
        // Update-in-place on subsequent finalize calls within the same session so
        // follow-up tweaks don't clutter Saved Assets with duplicate titles.
        val assetId = savedAssetId ?: UUID.randomUUID().toString()
        return try {
            val now = System.currentTimeMillis()
            mediaFileStore.atomicWrite(File(mediaFileStore.outputDir(pid, assetId), "asset.js"), code.toByteArray(Charsets.UTF_8))
            // Persist the first reference photo so later Refine runs find it at
            // File(mediaDir(pid), "photo_upload.jpg") (NavHost reads this path).
            val refB64 = pendingReferenceImages.firstOrNull { it.isNotBlank() }
            if (refB64 != null) {
                try {
                    val bin = java.util.Base64.getDecoder().decode(refB64)
                    mediaFileStore.atomicWrite(File(mediaFileStore.mediaDir(pid), "photo_upload.jpg"), bin)
                } catch (_: Exception) {}
            }
            val projFile = File(mediaFileStore.projectDir(pid), "project.json")
            if (!projFile.exists()) projFile.writeText("{}")
            projectRepository.upsertProject(CaptureProject(projectId = pid, captureMode = chosenCaptureMode, projectJsonPath = "project.json", createdAtEpochMs = now, updatedAtEpochMs = now))
            val record = SavedAssetRecord(
                assetId = assetId,
                projectId = pid,
                title = title,
                summary = summary,
                styleId = chosenStyle,
                captureMode = chosenCaptureMode,
                settings = GenerationSettings(),
                approximations = approximations,
                providerId = "muse-ember",
                modelId = "muse-ember-1.0",
                generatedAtEpochMs = now,
                promptTokens = snapshot.totalPromptTokens,
                completionTokens = snapshot.totalCompletionTokens,
                totalTokens = snapshot.totalPromptTokens + snapshot.totalCompletionTokens,
                meshCount = snapshot.currentStats?.meshCount ?: 0,
                triangleCount = snapshot.currentStats?.triangleCount ?: 0,
                boundingSize = snapshot.currentStats?.boundingSize,
                assetCodePath = assetId + "/asset.js",
                createdAtEpochMs = now,
                updatedAtEpochMs = now
            )
            if (savedAssetId != null) {
                projectRepository.updateAsset(record)
            } else {
                projectRepository.insertAsset(record)
            }
            savedAssetId = assetId
            finalized = true
            buildJsonObject { put("ok", true); put("assetId", assetId); put("projectId", pid) }.toString()
        } catch (e: Exception) {
            val message = (e.message ?: "finalize failed").take(300)
            buildJsonObject { put("ok", false); put("error", message) }.toString()
        }
    }

    private fun argString(argsJson: String, key: String): String? = try {
        (Json.parseToJsonElement(argsJson) as? JsonObject)?.get(key)?.jsonPrimitive?.contentOrNull
    } catch (_: Exception) {
        null
    }

    private fun argStringList(argsJson: String, key: String): List<String> = try {
        ((Json.parseToJsonElement(argsJson) as? JsonObject)?.get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }
}

class AgentViewModel(val controller: AgentSessionController, val bridge: com.threedphotos.app.feature.renderer.WebViewSandboxBridge? = null) : ViewModel() {
    val state: StateFlow<AgentSessionState> = controller.state
}


