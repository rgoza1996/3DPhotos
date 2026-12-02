package com.threedphotos.app.feature.jobs
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.core.prompts.BuiltInArtStyles
import com.threedphotos.app.core.prompts.ThreeJsStaticValidator
import com.threedphotos.app.core.storage.MediaFileStore
import com.threedphotos.app.core.storage.ProjectRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID
import java.util.concurrent.Semaphore
import java.security.MessageDigest

sealed class OutputPlan {
    data class SameStyleVariations(val styleId: ArtStyleId, val count: Int): OutputPlan()
    data class MultiStyle(val styles: List<ArtStyleId>): OutputPlan()
}
data class PlannedOutputSpec(val styleId: ArtStyleId, val variationIndex: Int, val variationTotal: Int, val label: String)
fun OutputPlan.expand(): List<PlannedOutputSpec> = when (this) {
    is OutputPlan.SameStyleVariations -> (1..count).map { i -> PlannedOutputSpec(styleId, i, count, BuiltInArtStyles.displayName(styleId) + if (count==1) "" else " \u00B7 Variation " + i + " of " + count) }
    is OutputPlan.MultiStyle -> styles.distinct().map { s -> PlannedOutputSpec(s, 1, 1, BuiltInArtStyles.displayName(s)) }
}
fun OutputPlan.totalRequestedOutputs(): Int = when (this) {
    is OutputPlan.SameStyleVariations -> count
    is OutputPlan.MultiStyle -> styles.distinct().size
}
object RetryPolicy {
    const val MAX_AUTO_RETRIES = 1
    const val MAX_TOTAL_ATTEMPTS_PER_OUTPUT = 4
    const val DEFAULT_MAX_CONCURRENCY = 2
}

@Composable
fun BatchCostConfirmationDialog(plan: OutputPlan, isMultiClip: Boolean, onConfirm: ()->Unit, onDismiss: ()->Unit) {
    val total = plan.totalRequestedOutputs()
    val show = total > 1 || (isMultiClip && total >= 1)
    if (show) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Confirm batch") },
            text = { Text("Outputs: " + total + " \u00B7 Provider: Meta Muse Ember (muse-ember-1.0)\nEach output triggers a separate credit-consuming request and saves immediately upon completion even if siblings fail or cancel.") },
            confirmButton = { TextButton(onClick = onConfirm) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
        )
    }
}
@Composable
fun JobProgressBanner(status: OutputStatus, modifier: Modifier = Modifier) { Text("Status: " + status, modifier = modifier) }

/** Legacy one-shot batch flow. Prefer Agent Studio (Build with Ember Agent) for new creation. Kept for Preview retry and JobsAndRenameTest compatibility. */
class GenerationJobCoordinator(
    private val provider: AiProvider,
    private val mediaStore: MediaFileStore,
    private val projectRepo: ProjectRepository,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    private val semaphore: Semaphore = Semaphore(RetryPolicy.DEFAULT_MAX_CONCURRENCY)
) {
    private data class JobMeta(val projectId: String, val settings: GenerationSettings, val imageBase64: List<String>, val captureMode: CaptureMode)
    private val canceled = mutableSetOf<String>()
    private val activeJobs = mutableMapOf<String, Job>()
    private val outputsState = mutableMapOf<String, GenerationOutput>()
    private val allJobs = LinkedHashMap<String, GenerationJob>()
    private val jobMeta = mutableMapOf<String, JobMeta>()
    private val _jobsFlow = MutableStateFlow<List<GenerationJob>>(emptyList())
    val jobsFlow: StateFlow<List<GenerationJob>> = _jobsFlow
    fun getJob(jobId: String): GenerationJob? = allJobs[jobId]
    private fun publishJobs() { _jobsFlow.value = allJobs.values.toList() }

    suspend fun startBatch(projectId: String, plan: OutputPlan, settings: GenerationSettings, imageBase64: List<String>, isMultiClip: Boolean): GenerationJob {
        val jobId = UUID.randomUUID().toString()
        val captureMode = if (isMultiClip) CaptureMode.PRO_VIDEO else CaptureMode.SNAP_PHOTO
        jobMeta[jobId] = JobMeta(projectId, settings, imageBase64, captureMode)
        val specs = plan.expand()
        val outputs = specs.map { spec -> GenerationOutput(id = UUID.randomUUID().toString(), jobId = jobId, variationIndex = spec.variationIndex, variationTotal = spec.variationTotal, styleId = spec.styleId, status = OutputStatus.QUEUED) }
        val job = GenerationJob(jobId, projectId, outputs)
        allJobs[jobId] = job
        publishJobs()
        outputs.forEach { outputsState[it.id] = it }
        val deferred = mutableListOf<Deferred<GenerationOutput>>()
        for ((idx, spec) in specs.withIndex()) {
            val outId = outputs[idx].id
            val d = scope.async { runSingle(outId, jobId, projectId, spec, settings, imageBase64) }
            deferred.add(d)
            activeJobs[outId] = d
        }
        val results = deferred.awaitAll()
        val finalJob = job.copy(outputs = results, status = if (results.any{it.status==OutputStatus.FAILED}) OutputStatus.FAILED else OutputStatus.COMPLETED)
        allJobs[jobId] = finalJob
        publishJobs()
        return finalJob
    }

    private suspend fun runSingle(outputId: String, jobId: String, projectId: String, spec: PlannedOutputSpec, settings: GenerationSettings, base64: List<String>): GenerationOutput {
        semaphore.acquire()
        try {
            var attempts = 0
            var current = outputsState[outputId] ?: GenerationOutput(outputId, jobId, spec.variationIndex, spec.variationTotal, spec.styleId)
            current = current.copy(status = OutputStatus.IN_PROGRESS, attempts = attempts)
            outputsState[outputId] = current
            while (attempts < RetryPolicy.MAX_TOTAL_ATTEMPTS_PER_OUTPUT) {
                if (canceled.contains(outputId)) {
                    current = current.copy(status = OutputStatus.CANCELED)
                    outputsState[outputId] = current
                    return current
                }
                attempts++
                current = current.copy(attempts = attempts)
                try {
                    val req = AssetGenerationRequest(projectId, OutputTargetSpec(spec.styleId, settings, spec.variationIndex, spec.variationTotal), null, base64)
                    val res = provider.generateAsset(req)
                    if (res.error == null && res.value != null) {
                        val code = res.value!!.asset.code
                        val v = ThreeJsStaticValidator.validate(code)
                        if (!v.isValid) {
                            current = current.copy(status = OutputStatus.FAILED, error = "validator failed: " + v.violations.joinToString())
                            outputsState[outputId] = current
                            return current
                        }
                        val asset = GeneratedAsset(UUID.randomUUID().toString(), projectId, spec.styleId, res.value!!.asset.title, res.value!!.asset.summary, res.value!!.asset.approximations, code)
                        try {
                            val outDir = mediaStore.outputDir(projectId, asset.id)
                            mediaStore.atomicWrite(java.io.File(outDir, "asset.js"), code.toByteArray())
                            val usage = res.usage ?: res.value!!.usage
                            val captureMode = jobMeta[jobId]?.captureMode ?: CaptureMode.SNAP_PHOTO
                            val now = System.currentTimeMillis()
                            val proj = CaptureProject(projectId = projectId, captureMode = captureMode, projectJsonPath = "project.json", createdAtEpochMs = now, updatedAtEpochMs = now)
                            val projDir = mediaStore.projectDir(projectId)
                            val projFile = java.io.File(projDir, "project.json")
                            if (!projFile.exists()) projFile.writeText("{}")
                            projectRepo.upsertProject(proj)
                            val rec = SavedAssetRecord(assetId = asset.id, projectId = projectId, title = asset.title, summary = asset.summary, styleId = spec.styleId, captureMode = captureMode, settings = settings, approximations = asset.approximations, providerId = "muse-ember", modelId = "muse-ember-1.0", generatedAtEpochMs = now, promptTokens = usage.promptTokens, completionTokens = usage.completionTokens, totalTokens = usage.totalTokens, assetCodePath = asset.id + "/asset.js", createdAtEpochMs = now, updatedAtEpochMs = now)
                            projectRepo.insertAsset(rec)
                        } catch (_: Exception) {}
                        current = current.copy(status = OutputStatus.COMPLETED, asset = asset)
                        outputsState[outputId] = current
                        allJobs[jobId] = GenerationJob(jobId, projectId, outputsState.values.filter { it.jobId == jobId }) 
                        publishJobs()
                        return current
                    } else {
                        val err = res.error
                        val retryable = err != null && err.isRetryable
                        if (retryable && attempts <= RetryPolicy.MAX_AUTO_RETRIES) { delay(500); continue }
                        else { current = current.copy(status = OutputStatus.FAILED, error = err?.message); outputsState[outputId] = current; return current }
                    }
                } catch (e: Exception) {
                    val isTimeout = e is java.io.IOException || e is java.net.SocketTimeoutException
                    if (isTimeout && attempts <= RetryPolicy.MAX_AUTO_RETRIES) continue
                    current = current.copy(status = OutputStatus.FAILED, error = e.message?.take(500) ?: "error")
                    outputsState[outputId] = current
                    return current
                }
            }
            current = current.copy(status = OutputStatus.FAILED, error = "max attempts")
            outputsState[outputId] = current
            return current
        } finally { semaphore.release() }
    }

    fun cancelRemainingWork(jobId: String) {
        outputsState.values.filter { it.jobId == jobId && (it.status == OutputStatus.QUEUED || it.status == OutputStatus.IN_PROGRESS) }.forEach {
            canceled.add(it.id)
            outputsState[it.id] = it.copy(status = OutputStatus.CANCELED)
            activeJobs[it.id]?.cancel()
        }
        val job = allJobs[jobId]
        if (job != null) {
            allJobs[jobId] = job.copy(outputs = outputsState.values.filter { it.jobId == jobId })
            publishJobs()
        }
    }
    suspend fun retryOutput(jobId: String, outputId: String) {
        val cur = outputsState[outputId] ?: return
        if (cur.status != OutputStatus.FAILED && cur.status != OutputStatus.CANCELED) return
        if (cur.attempts >= RetryPolicy.MAX_TOTAL_ATTEMPTS_PER_OUTPUT) return
        canceled.remove(outputId)
        outputsState[outputId] = cur.copy(status = OutputStatus.QUEUED)
        val spec = PlannedOutputSpec(cur.styleId, cur.variationIndex, cur.variationTotal, BuiltInArtStyles.displayName(cur.styleId))
        val meta = jobMeta[jobId]
        val pid = meta?.projectId ?: allJobs[jobId]?.projectId ?: "proj"
        val settings = meta?.settings ?: GenerationSettings()
        val base64 = meta?.imageBase64 ?: emptyList()
        val result = scope.async { runSingle(outputId, jobId, pid, spec, settings, base64) }.await()
        outputsState[outputId] = result
        val job = allJobs[jobId]
        if (job != null) {
            allJobs[jobId] = job.copy(outputs = outputsState.values.filter { it.jobId == jobId })
        } else {
            allJobs[jobId] = GenerationJob(jobId, pid, outputsState.values.filter { it.jobId == jobId })
        }
        publishJobs()
    }
}
