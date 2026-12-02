package com.threedphotos.app.core.provider
import com.threedphotos.app.core.model.*
import kotlinx.serialization.Serializable

@Serializable
data class ProviderCapabilities(
    val supportsImageInput: Boolean,
    val supportsVideoInput: Boolean,
    val supportsTextOnlyInput: Boolean,
    val supportsUsageReporting: Boolean,
    val maxImageCount: Int,
    val maxInlineVideoBytes: Long,
    val maxImageFileBytes: Long = 8L * 1024 * 1024
)

@Serializable
data class OutputTargetSpec(
    val styleId: ArtStyleId,
    val settings: GenerationSettings,
    val variationIndex: Int = 1,
    val variationTotal: Int = 1,
    val customCue: String = ""
)

@Serializable
data class AnalysisRequest(
    val projectId: String,
    val captureMode: CaptureMode,
    val imageBase64List: List<String> = emptyList()
)

@Serializable
data class AssetGenerationRequest(
    val projectId: String,
    val target: OutputTargetSpec,
    val analysis: AnalysisResult? = null,
    val imageBase64List: List<String> = emptyList()
)

enum class ViewPriority { REQUIRED, RECOMMENDED, OPTIONAL }

@Serializable
data class MissingViewRequest(
    val id: String,
    val targetAngle: String,
    val plainLanguagePrompt: String,
    val priority: ViewPriority,
    val rationale: String = ""
)

@Serializable
data class AnalysisResult(
    val objectLabel: String,
    val summary: String,
    val visibleSides: List<String> = emptyList(),
    val missingViews: List<MissingViewRequest> = emptyList()
)

@Serializable
data class GeneratedAssetCode(
    val title: String,
    val summary: String,
    val approximations: List<String>,
    val code: String
)

@Serializable
data class AssetGenerationResult(
    val asset: GeneratedAssetCode,
    val usage: TokenUsage = TokenUsage(0, 0),
    val provenance: ProviderProvenance? = null
)

sealed class ProviderError(override val message: String, val isRetryable: Boolean = false) : Exception(message) {
    class MissingCredentials : ProviderError("Missing credentials", false)
    class Unauthorized : ProviderError("Unauthorized", false)
    class RateLimited(val retryAfterSeconds: Long? = null) : ProviderError("RateLimited", false)
    class ServerError(val httpCode: Int) : ProviderError("ServerError " + httpCode, httpCode in 500..599)
    class NetworkTimeout : ProviderError("NetworkTimeout", true)
    class UnsupportedCapability : ProviderError("UnsupportedCapability", false)
    class InvalidResponseFormat(val finishReason: String? = null) : ProviderError("InvalidResponseFormat " + finishReason, false)
    class Canceled : ProviderError("Canceled", false)
}

@Serializable
data class AgentToolDefinition(val name: String, val description: String, val parametersSchemaJson: String)

@Serializable
data class AgentToolCall(val id: String, val name: String, val argumentsJson: String)

@Serializable
data class AgentChatTurn(
    val role: String,
    val text: String? = null,
    val imagesBase64: List<String> = emptyList(),
    val toolCalls: List<AgentToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolResult: String? = null
)

@Serializable
data class AgentChatResponse(
    val assistantText: String? = null,
    val toolCalls: List<AgentToolCall> = emptyList(),
    val finishReason: String? = null,
    val usage: TokenUsage = TokenUsage(0, 0),
    val provenance: ProviderProvenance? = null
)

data class ProviderResult<T>(
    val value: T? = null,
    val error: ProviderError? = null,
    val usage: TokenUsage? = null,
    val provider: ProviderProvenance? = null
)

interface AiProvider {
    val providerId: String
    val capabilities: ProviderCapabilities
    suspend fun validateConnection(): ProviderResult<Unit>
    suspend fun analyzeReference(request: AnalysisRequest): ProviderResult<AnalysisResult>
    suspend fun generateAsset(request: AssetGenerationRequest): ProviderResult<AssetGenerationResult>
    suspend fun chatWithTools(messages: List<AgentChatTurn>, tools: List<AgentToolDefinition>, reasoningEffort: String = "medium", maxTokens: Int = 32768): ProviderResult<AgentChatResponse> = ProviderResult(error = ProviderError.UnsupportedCapability())
}

object ProviderRequestValidator {
    fun validateAnalysis(req: AnalysisRequest, caps: ProviderCapabilities): String? {
        if (req.projectId.isBlank()) return "projectId blank"
        if (req.imageBase64List.size > caps.maxImageCount) return "too many images"
        return null
    }
    fun validateGeneration(req: AssetGenerationRequest, caps: ProviderCapabilities): String? {
        if (req.projectId.isBlank()) return "projectId blank"
        if (req.imageBase64List.size > caps.maxImageCount) return "too many images"
        if (req.target.variationIndex < 1) return "variationIndex < 1"
        if (req.target.variationTotal !in 1..3) return "variationTotal not in 1..3"
        return null
    }
}

class ProviderRegistry(private val providers: Map<String, AiProvider>) {
    fun providerFor(id: String): AiProvider? = providers[id]
    fun all(): Collection<AiProvider> = providers.values
    fun requireOnlyMeta() {
        for (id in providers.keys) {
            require(id == "muse-ember") { "Only muse-ember allowed, found " + id }
        }
    }
}
