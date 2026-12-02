package com.threedphotos.app.provider.ember
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import android.content.Context
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.core.prompts.ThreeJsCodeExtractor
import com.threedphotos.app.core.prompts.ThreeJsStaticValidator
import com.threedphotos.app.core.security.EncryptedSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object MetaEmberConstants {
    const val PROVIDER_ID = "muse-ember"
    const val DISPLAY_NAME = "Meta Muse Ember"
    const val MODEL_ID = "muse-ember-1.0"
    const val BASE_URL = "https://api.meta.ai/v1"
    const val SLOT = "ember_api_key"
}

object MetaUsageCalculator {
    fun costUsd(promptTokens: Int, completionTokens: Int): Double = (promptTokens * 0.10 + completionTokens * 0.50) / 1_000_000.0
}

private val Context.usageStore by preferencesDataStore(name = "threedphotos_usage")

interface UsageStore {
    suspend fun load(): Triple<Int,Int,Int>
    suspend fun record(promptTokens: Int, completionTokens: Int)
    suspend fun reset()
}

class DataStoreUsageStore(private val context: Context) : UsageStore {
    private val KEY_REQ = intPreferencesKey("requestCount")
    private val KEY_PROMPT = intPreferencesKey("promptTokens")
    private val KEY_COMPLETION = intPreferencesKey("completionTokens")
    override suspend fun load(): Triple<Int,Int,Int> {
        val d = context.usageStore.data.first()
        return Triple(d[KEY_REQ] ?: 0, d[KEY_PROMPT] ?: 0, d[KEY_COMPLETION] ?: 0)
    }
    override suspend fun record(promptTokens: Int, completionTokens: Int) {
        val cur = load()
        context.usageStore.edit {
            it[KEY_REQ] = cur.first + 1
            it[KEY_PROMPT] = cur.second + promptTokens
            it[KEY_COMPLETION] = cur.third + completionTokens
        }
    }
    override suspend fun reset() {
        context.usageStore.edit {
            it[KEY_REQ] = 0
            it[KEY_PROMPT] = 0
            it[KEY_COMPLETION] = 0
        }
    }
}

class MetaUsageTracker(private val usageStore: UsageStore? = null) {
    data class Snapshot(val requests: Int, val promptTokens: Int, val completionTokens: Int, val totalTokens: Int, val costUsd: Double)
    private val _snapshot = MutableStateFlow(Snapshot(0,0,0,0,0.0))
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()
    suspend fun refresh() {
        val s = usageStore?.load() ?: Triple(0,0,0)
        val cost = MetaUsageCalculator.costUsd(s.second, s.third)
        _snapshot.value = Snapshot(s.first, s.second, s.third, s.second + s.third, cost)
    }
    suspend fun record(promptTokens: Int, completionTokens: Int) {
        usageStore?.record(promptTokens, completionTokens)
        refresh()
    }
    suspend fun reset() {
        usageStore?.reset()
        refresh()
    }
}

class MetaModelApiClient(
    private val baseUrl: String = MetaEmberConstants.BASE_URL,
    private val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val onDecodedResponse: (suspend (TokenUsage) -> Unit)? = null
) {
    companion object {
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        const val MAX_ERROR_BODY_BYTES = 64 * 1024
    }
    fun scrubSecrets(msg: String, apiKey: String): String {
        var s = msg
        if (apiKey.isNotBlank()) s = s.replace(apiKey, "[REDACTED]")
        s = s.replace(Regex("Bearer\\s+\\S+"), "Bearer [REDACTED]")
        s = s.replace(Regex("(?i)(api_key|authorization|x-api-key)[:=]\\s*\\S+"), "$1:[REDACTED]")
        return s.take(300)
    }
    private fun mapHttpError(code: Int, body: ByteArray, apiKey: String): ProviderError {
        val raw = body.copyOf(minOf(body.size, MAX_ERROR_BODY_BYTES)).toString(Charsets.UTF_8)
        val scrubbed = scrubSecrets(raw, apiKey)
        return when (code) {
            401, 403 -> ProviderError.Unauthorized()
            429 -> {
                val retry = Regex("Retry-After[: ]+(\\d+)").find(scrubbed)?.groupValues?.getOrNull(1)?.toLongOrNull()
                ProviderError.RateLimited(retry)
            }
            in 500..599 -> ProviderError.ServerError(code)
            else -> ProviderError.ServerError(code)
        }
    }
    private fun parseUsage(obj: JsonObject): TokenUsage {
        val u = obj["usage"]?.jsonObject ?: return TokenUsage(0,0)
        val pt = u["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: 0
        val ct = u["completion_tokens"]?.jsonPrimitive?.intOrNull ?: 0
        return TokenUsage(pt, ct)
    }
    private fun extractContent(obj: JsonObject): String? {
        val choices = obj["choices"]?.jsonArray ?: return null
        val first = choices.firstOrNull()?.jsonObject ?: return null
        val message = first["message"]?.jsonObject ?: first // fallback
        val contentEl = message["content"] ?: return null
        if (contentEl is JsonNull) return null
        if (contentEl is JsonPrimitive) return contentEl.contentOrNull
        if (contentEl is JsonArray) {
            return contentEl.joinToString("") { el ->
                if (el is JsonPrimitive) {
                    el.contentOrNull ?: ""
                } else if (el is JsonObject) {
                    (el["text"] as? JsonPrimitive)?.contentOrNull ?: ""
                } else ""
            }
        }
        if (contentEl is JsonObject) {
            return (contentEl["text"] as? JsonPrimitive)?.contentOrNull
        }
        return null
    }
    private fun extractToolCalls(obj: JsonObject): List<AgentToolCall> {
        val choices = obj["choices"]?.jsonArray ?: return emptyList()
        val first = choices.firstOrNull()?.jsonObject ?: return emptyList()
        val message = first["message"]?.jsonObject ?: return emptyList()
        val tcArray = message["tool_calls"]?.jsonArray ?: return emptyList()
        val result = mutableListOf<AgentToolCall>()
        for (el in tcArray) {
            val tcObj = el as? JsonObject ?: continue
            val id = (tcObj["id"] as? JsonPrimitive)?.contentOrNull ?: continue
            val fnObj = tcObj["function"] as? JsonObject
            val name = if (fnObj != null) {
                (fnObj["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            } else {
                (tcObj["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            }
            val argsEl = if (fnObj != null) fnObj["arguments"] else tcObj["arguments"]
            val argumentsJson = when (argsEl) {
                is JsonPrimitive -> argsEl.contentOrNull ?: "{}"
                null, is JsonNull -> "{}"
                else -> argsEl.toString()
            }
            result.add(AgentToolCall(id, name, argumentsJson))
        }
        return result
    }
    suspend fun postChat(apiKey: String, payload: JsonObject): Result<JsonObject> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.failure(ProviderError.MissingCredentials())
        val isLoopback = baseUrl.contains("localhost") || baseUrl.contains("127.0.0.1") || baseUrl.contains("::1")
        if (!baseUrl.startsWith("https://") && !isLoopback) {
            return@withContext Result.failure(ProviderError.InvalidResponseFormat("baseUrl not https"))
        }
        val url = if (baseUrl.endsWith("/")) baseUrl + "chat/completions" else baseUrl + "/chat/completions"
        val body = payload.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("Authorization", "Bearer " + apiKey)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()
        val call = okHttp.newCall(req)
        try {
            val resp = call.execute()
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) {
                val err = mapHttpError(resp.code, bytes, apiKey)
                return@withContext Result.failure(err)
            }
            if (bytes.size > MAX_RESPONSE_BYTES) return@withContext Result.failure(ProviderError.InvalidResponseFormat("response too large"))
            val txt = bytes.toString(Charsets.UTF_8)
            val decoded = try { json.parseToJsonElement(txt).jsonObject } catch (e: Exception) { return@withContext Result.failure(ProviderError.InvalidResponseFormat("malformed json")) }
            // Pre-validation usage capture even when content null
            val usage = parseUsage(decoded)
            try { onDecodedResponse?.invoke(usage) } catch (_: Exception) {}
            val content = extractContent(decoded)
            val toolCalls = extractToolCalls(decoded)
            if (content == null && toolCalls.isEmpty()) {
                val finish = (decoded["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
                return@withContext Result.failure(ProviderError.InvalidResponseFormat(finish))
            }
            try { call.cancel() } catch (_: Exception) {}
            Result.success(decoded)
        } catch (e: Exception) {
            when (e) {
                is java.util.concurrent.CancellationException -> Result.failure(ProviderError.Canceled())
                is java.io.IOException -> Result.failure(ProviderError.NetworkTimeout())
                else -> Result.failure(e)
            }
        } finally {
            try { call.cancel() } catch (_: Exception) {}
        }
    }
}

class MetaEmberProvider(
    private val secretStore: EncryptedSecretStore,
    private val client: MetaModelApiClient? = null,
    private val usageTracker: MetaUsageTracker? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : AiProvider {
    private val effectiveClient: MetaModelApiClient by lazy {
        client ?: MetaModelApiClient(onDecodedResponse = { usage -> usageTracker?.record(usage.promptTokens, usage.completionTokens) })
    }
    override val providerId = MetaEmberConstants.PROVIDER_ID
    override val capabilities = ProviderCapabilities(true, false, false, true, 12, 0)

    private suspend fun key(): String = secretStore.readSecret(MetaEmberConstants.SLOT) ?: throw ProviderError.MissingCredentials()

    override suspend fun validateConnection(): ProviderResult<Unit> {
        val k = try { key() } catch (e: ProviderError) { return ProviderResult(error = e) }
        if (k.isBlank()) return ProviderResult(error = ProviderError.MissingCredentials())
        val payload = buildJsonObject {
            put("model", MetaEmberConstants.MODEL_ID)
            put("temperature", 0.0)
            put("reasoning_effort", "minimal")
            put("max_tokens", 512)
            put("stream", false)
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "user"); put("content", "Connection check. Reply with OK.") })
            }
        }
        val res = effectiveClient.postChat(k, payload)
        if (res.isFailure) {
            val err = res.exceptionOrNull() as? ProviderError ?: ProviderError.NetworkTimeout()
            if (err is ProviderError) return ProviderResult(error = err)
            return ProviderResult(error = ProviderError.NetworkTimeout())
        }
        val obj = res.getOrThrow()
        val usage = parseUsage(obj)
        return ProviderResult(value = Unit, usage = usage, provider = ProviderProvenance(PROVIDER_ID, MODEL_ID, DISPLAY_NAME))
    }

    override suspend fun analyzeReference(requestData: AnalysisRequest): ProviderResult<AnalysisResult> {
        val k = try { key() } catch (e: ProviderError) { return ProviderResult(error = e) }
        if (k.isBlank()) return ProviderResult(error = ProviderError.MissingCredentials())
        val valErr = ProviderRequestValidator.validateAnalysis(requestData, capabilities)
        if (valErr != null) return ProviderResult(error = ProviderError.UnsupportedCapability())
        // multimodal content array
        val contentArray = buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", "Analyze this reference image and return ONLY this raw JSON object (no markdown fences, no prose): {\"objectLabel\":\"string\",\"summary\":\"string\",\"visibleSides\":[\"front\"],\"missingViews\":[{\"id\":\"rear\",\"targetAngle\":\"Rear view\",\"plainLanguagePrompt\":\"Capture the back side of the object\",\"priority\":\"RECOMMENDED\",\"rationale\":\"Back is occluded\"}]}. The priority field must be exactly one of REQUIRED, RECOMMENDED, or OPTIONAL.") })
            for (b64 in requestData.imageBase64List) {
                add(buildJsonObject {
                    put("type", "image_url")
                    put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64," + b64) })
                })
            }
        }
        val payload = buildJsonObject {
            put("model", MetaEmberConstants.MODEL_ID)
            put("temperature", 0.2)
            put("reasoning_effort", "low")
            put("max_tokens", 4096)
            put("stream", false)
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("content", "You are a reference analyst. Return valid JSON AnalysisResult. Be concise; output only the JSON object. Return raw JSON without markdown fences.") })
                add(buildJsonObject { put("role", "user"); put("content", contentArray) })
            }
        }
        val res = effectiveClient.postChat(k, payload)
        if (res.isFailure) {
            val err = res.exceptionOrNull() as? ProviderError ?: ProviderError.InvalidResponseFormat("postChat: ${res.exceptionOrNull()?.message?.take(120)}")
            return ProviderResult(error = err)
        }
        val obj = res.getOrThrow()
        val usage = parseUsage(obj)
        val content = extractContent(obj)
        if (content == null) {
            val finish = (obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
            return ProviderResult(error = ProviderError.InvalidResponseFormat(finish))
        }
        return try {
            val parsed = parseAnalysisResult(content)
            ProviderResult(value = parsed, usage = usage, provider = ProviderProvenance(PROVIDER_ID, MODEL_ID, DISPLAY_NAME))
        } catch (e: Exception) {
            ProviderResult(error = ProviderError.InvalidResponseFormat("parse: ${e.message?.take(120)}"))
        }
    }

    override suspend fun generateAsset(requestData: AssetGenerationRequest): ProviderResult<AssetGenerationResult> {
        val k = try { key() } catch (e: ProviderError) { return ProviderResult(error = e) }
        if (k.isBlank()) return ProviderResult(error = ProviderError.MissingCredentials())
        val valErr = ProviderRequestValidator.validateGeneration(requestData, capabilities)
        if (valErr != null) return ProviderResult(error = ProviderError.UnsupportedCapability())
        val basePrompt = com.threedphotos.app.core.prompts.PromptAssembler.assembleCreateAssetPrompt(requestData.target)
        val analysisCtx = if (requestData.analysis != null) {
            " Reference analysis: objectLabel=" + requestData.analysis!!.objectLabel + ", summary=" + requestData.analysis!!.summary + ", visibleSides=" + requestData.analysis!!.visibleSides.joinToString(",")
        } else { "" }
        val prompt = basePrompt + analysisCtx + " Return ONLY a single JSON object {\"title\":\"...\",\"summary\":\"...\",\"approximations\":[\"...\"],\"code\":\"function createAsset(THREE) { ... }\"} with clean Three.js geometry (no fetch, no eval, no external URLs)."
        val contentArray = buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", prompt) })
            for (b64 in requestData.imageBase64List) {
                add(buildJsonObject {
                    put("type", "image_url")
                    put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64," + b64) })
                })
            }
        }
        val payload = buildJsonObject {
            put("model", MetaEmberConstants.MODEL_ID)
            put("temperature", 0.4)
            put("reasoning_effort", "medium")
            put("max_tokens", 32768)
            put("stream", false)
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("content", "You generate Three.js createAsset(THREE) code as JSON envelope.") })
                add(buildJsonObject { put("role", "user"); put("content", contentArray) })
            }
        }
        val res = effectiveClient.postChat(k, payload)
        if (res.isFailure) {
            val err = res.exceptionOrNull() as? ProviderError ?: ProviderError.InvalidResponseFormat("postChat: ${res.exceptionOrNull()?.message?.take(120)}")
            return ProviderResult(error = err)
        }
        val obj = res.getOrThrow()
        val usage = parseUsage(obj)
        val content = extractContent(obj)
        if (content == null) {
            val finish = (obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
            return ProviderResult(error = ProviderError.InvalidResponseFormat(finish))
        }
        val extracted = ThreeJsCodeExtractor.extract(content) ?: return ProviderResult(error = ProviderError.InvalidResponseFormat("extractor: no createAsset(THREE) found"))
        val validation = ThreeJsStaticValidator.validate(extracted.code)
        if (!validation.isValid) return ProviderResult(error = ProviderError.InvalidResponseFormat("validator: ${validation.violations.joinToString(", ").take(150)}"))
        return ProviderResult(
            value = AssetGenerationResult(extracted, usage, ProviderProvenance(PROVIDER_ID, MODEL_ID, DISPLAY_NAME)),
            usage = usage,
            provider = ProviderProvenance(PROVIDER_ID, MODEL_ID, DISPLAY_NAME)
        )
    }

    override suspend fun chatWithTools(messages: List<AgentChatTurn>, tools: List<AgentToolDefinition>, reasoningEffort: String, maxTokens: Int): ProviderResult<AgentChatResponse> {
        val k = try { key() } catch (e: ProviderError) { return ProviderResult(error = e) }
        if (k.isBlank()) return ProviderResult(error = ProviderError.MissingCredentials())
        val payload = buildJsonObject {
            put("model", MetaEmberConstants.MODEL_ID)
            put("stream", false)
            put("reasoning_effort", reasoningEffort)
            put("max_tokens", maxTokens)
            put("tool_choice", "auto")
            putJsonArray("tools") {
                for (tool in tools) {
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            val paramsEl = try { json.parseToJsonElement(tool.parametersSchemaJson) } catch (_: Exception) { buildJsonObject { put("type", "object") } }
                            put("parameters", paramsEl)
                        })
                    })
                }
            }
            putJsonArray("messages") {
                for (turn in messages) {
                    add(toOpenAiMessage(turn))
                }
            }
        }
        val res = effectiveClient.postChat(k, payload)
        if (res.isFailure) {
            val err = res.exceptionOrNull() as? ProviderError ?: ProviderError.InvalidResponseFormat("postChat: ${res.exceptionOrNull()?.message?.take(120)}")
            return ProviderResult(error = err)
        }
        val obj = res.getOrThrow()
        val usage = parseUsage(obj)
        val assistantText = extractContent(obj)
        val toolCalls = extractToolCalls(obj)
        val finishReason = (obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason") as? JsonPrimitive)?.contentOrNull
        val provenance = ProviderProvenance(PROVIDER_ID, MODEL_ID, DISPLAY_NAME)
        val response = AgentChatResponse(
            assistantText = assistantText,
            toolCalls = toolCalls,
            finishReason = finishReason,
            usage = usage,
            provenance = provenance
        )
        return ProviderResult(value = response, usage = usage, provider = provenance)
    }

    private fun toOpenAiMessage(turn: AgentChatTurn): JsonObject {
        return when (turn.role) {
            "system" -> buildJsonObject {
                put("role", "system")
                put("content", turn.text ?: "")
            }
            "assistant" -> buildJsonObject {
                put("role", "assistant")
                if (turn.text != null || turn.toolCalls.isEmpty()) {
                    put("content", turn.text ?: "")
                }
                if (turn.toolCalls.isNotEmpty()) {
                    putJsonArray("tool_calls") {
                        for (tc in turn.toolCalls) {
                            add(buildJsonObject {
                                put("id", tc.id)
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", tc.name)
                                    val argsEl = try { json.parseToJsonElement(tc.argumentsJson) } catch (_: Exception) { buildJsonObject {} }
                                    put("arguments", argsEl)
                                })
                            })
                        }
                    }
                }
            }
            "tool" -> buildJsonObject {
                put("role", "tool")
                put("tool_call_id", turn.toolCallId ?: "")
                put("content", turn.toolResult ?: "")
            }
            else -> buildJsonObject {
                put("role", turn.role)
                if (turn.imagesBase64.isNotEmpty()) {
                    putJsonArray("content") {
                        if (turn.text != null) {
                            add(buildJsonObject { put("type", "text"); put("text", turn.text) })
                        }
                        for (b64 in turn.imagesBase64) {
                            add(buildJsonObject {
                                put("type", "image_url")
                                put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64," + b64) })
                            })
                        }
                    }
                } else {
                    put("content", turn.text ?: "")
                }
            }
        }
    }

    private fun extractToolCalls(obj: JsonObject): List<AgentToolCall> {
        val choices = obj["choices"]?.jsonArray ?: return emptyList()
        val first = choices.firstOrNull()?.jsonObject ?: return emptyList()
        val message = first["message"]?.jsonObject ?: return emptyList()
        val tcArray = message["tool_calls"]?.jsonArray ?: return emptyList()
        val result = mutableListOf<AgentToolCall>()
        for (el in tcArray) {
            val tcObj = el as? JsonObject ?: continue
            val id = (tcObj["id"] as? JsonPrimitive)?.contentOrNull ?: continue
            val fnObj = tcObj["function"] as? JsonObject
            val name = if (fnObj != null) {
                (fnObj["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            } else {
                (tcObj["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            }
            val argsEl = if (fnObj != null) fnObj["arguments"] else tcObj["arguments"]
            val argumentsJson = when (argsEl) {
                is JsonPrimitive -> argsEl.contentOrNull ?: "{}"
                null, is JsonNull -> "{}"
                else -> argsEl.toString()
            }
            result.add(AgentToolCall(id, name, argumentsJson))
        }
        return result
    }

    private fun extractContent(obj: JsonObject): String? {
        val choices = obj["choices"]?.jsonArray ?: return null
        val first = choices.firstOrNull()?.jsonObject ?: return null
        val msg = first["message"]?.jsonObject ?: return null
        val c = msg["content"] ?: return null
        if (c is JsonNull) return null
        if (c is JsonPrimitive) return c.contentOrNull
        if (c is JsonArray) {
            return c.joinToString("") { el ->
                if (el is JsonPrimitive) el.contentOrNull ?: ""
                else if (el is JsonObject) (el["text"] as? JsonPrimitive)?.contentOrNull ?: ""
                else ""
            }
        }
        if (c is JsonObject) return (c["text"] as? JsonPrimitive)?.contentOrNull
        return null
    }
    private fun parseUsage(obj: JsonObject): TokenUsage {
        val u = obj["usage"]?.jsonObject ?: return TokenUsage(0,0)
        val pt = u["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: 0
        val ct = u["completion_tokens"]?.jsonPrimitive?.intOrNull ?: 0
        return TokenUsage(pt, ct)
    }
    fun parseAnalysisResult(content: String): AnalysisResult {
        var text = content.trim()
        if (text.startsWith("```")) {
            val firstNewline = text.indexOf('\n')
            if (firstNewline >= 0) text = text.substring(firstNewline + 1) else text = text.removePrefix("```")
        }
        if (text.endsWith("```")) text = text.substring(0, text.length - 3).trimEnd()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        val jsonText = if (start >= 0 && end > start) text.substring(start, end + 1) else text
        val root = json.parseToJsonElement(jsonText).jsonObject
        val targetObj = (root["AnalysisResult"] as? JsonObject) ?: (root["analysis"] as? JsonObject) ?: root
        try {
            return json.decodeFromJsonElement<AnalysisResult>(targetObj)
        } catch (strictFailure: Exception) {
            var failure = strictFailure
            try {
                val objectLabel = (targetObj["objectLabel"] as? JsonPrimitive)?.contentOrNull ?: "Object"
                val summary = (targetObj["summary"] as? JsonPrimitive)?.contentOrNull ?: ""
                val visibleSides = (targetObj["visibleSides"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
                val missingArray = targetObj["missingViews"] as? JsonArray ?: JsonArray(emptyList())
                val missingViews = missingArray.mapIndexed { idx, el ->
                    when (el) {
                        is JsonPrimitive -> {
                            val str = el.contentOrNull ?: ""
                            MissingViewRequest(id = "view_$idx", targetAngle = str, plainLanguagePrompt = "Capture the $str view", priority = ViewPriority.RECOMMENDED, rationale = "")
                        }
                        is JsonObject -> {
                            val id = (el["id"] as? JsonPrimitive)?.contentOrNull ?: "view_$idx"
                            val targetAngle = (el["targetAngle"] as? JsonPrimitive)?.contentOrNull ?: ""
                            val plain = (el["plainLanguagePrompt"] as? JsonPrimitive)?.contentOrNull ?: ""
                            val rationale = (el["rationale"] as? JsonPrimitive)?.contentOrNull ?: ""
                            val rawPriority = (el["priority"] as? JsonPrimitive)?.content?.trim()?.uppercase() ?: ""
                            val priority = when (rawPriority) {
                                "REQUIRED", "HIGH", "CRITICAL" -> ViewPriority.REQUIRED
                                "OPTIONAL", "LOW" -> ViewPriority.OPTIONAL
                                else -> ViewPriority.RECOMMENDED
                            }
                            MissingViewRequest(id = id, targetAngle = targetAngle, plainLanguagePrompt = plain, priority = priority, rationale = rationale)
                        }
                        else -> MissingViewRequest(id = "view_$idx", targetAngle = "", plainLanguagePrompt = "", priority = ViewPriority.RECOMMENDED, rationale = "")
                    }
                }
                return AnalysisResult(objectLabel = objectLabel, summary = summary, visibleSides = visibleSides, missingViews = missingViews)
            } catch (tolerantFailure: Exception) {
                failure = tolerantFailure
                throw failure
            }
        }
    }
    companion object { const val PROVIDER_ID = "muse-ember"; const val DISPLAY_NAME = "Meta Muse Ember"; const val MODEL_ID = "muse-ember-1.0" }
}
