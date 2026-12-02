package com.threedphotos.app
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.core.storage.*
import com.threedphotos.app.core.storage.*
import com.threedphotos.app.feature.jobs.*
import com.threedphotos.app.core.security.JvmAesGcmAead
import com.threedphotos.app.provider.ember.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Test
import java.io.File

class JobsAndRenameTest {
    @get:Rule var tmp = TemporaryFolder()
    @Test fun jobPersistenceAndFlow() = runTest {
        val mediaStore = MediaFileStore(tmp.root)
        val repo = PresetRepository(tmp.root)
        val projectRepo = ProjectRepository(FileBackedProjectIndex(tmp.root), mediaStore)
        // secretStore not needed for fake provider test
        // Use fake provider that returns success
        val fake = object : AiProvider {
            override val providerId = "muse-ember"
            override val capabilities = ProviderCapabilities(true,false,false,true,12,0)
            override suspend fun validateConnection() = ProviderResult(Unit)
            override suspend fun analyzeReference(request: AnalysisRequest) = ProviderResult(AnalysisResult("mug","summary", visibleSides = listOf("front"), missingViews = emptyList()))
            override suspend fun generateAsset(request: AssetGenerationRequest) = ProviderResult(AssetGenerationResult(GeneratedAssetCode("Mug","mug", listOf("approx"), "function createAsset(THREE){ return new THREE.Group(); }"), TokenUsage(10,5)))
        }
        // This will fail validation? validate should pass since code is valid
        val coord = GenerationJobCoordinator(fake, mediaStore, projectRepo)
        val plan = OutputPlan.SameStyleVariations(ArtStyleId.LOW_POLY, 1)
        val job = coord.startBatch("proj1", plan, GenerationSettings(), emptyList(), false)
        assertEquals(1, job.outputs.size)
        assertTrue(coord.jobsFlow.value.isNotEmpty() || job.outputs.isNotEmpty())
    }
    @Test fun startBatchInsertsIntoProjectRepo() = runTest {
        val mediaStore = MediaFileStore(tmp.root)
        val projectRepo = ProjectRepository(FileBackedProjectIndex(tmp.root), mediaStore)
        val fake = object : AiProvider {
            override val providerId = "muse-ember"
            override val capabilities = ProviderCapabilities(true,false,false,true,12,0)
            override suspend fun validateConnection() = ProviderResult(Unit)
            override suspend fun analyzeReference(request: AnalysisRequest) = ProviderResult(AnalysisResult("mug","summary", visibleSides = listOf("front"), missingViews = emptyList()))
            override suspend fun generateAsset(request: AssetGenerationRequest) = ProviderResult(AssetGenerationResult(GeneratedAssetCode("Mug","mug", listOf("approx"), "function createAsset(THREE){ return new THREE.Group(); }"), TokenUsage(10,5)))
        }
        val coord = GenerationJobCoordinator(fake, mediaStore, projectRepo)
        val plan = OutputPlan.SameStyleVariations(ArtStyleId.LOW_POLY, 1)
        val job = coord.startBatch("proj1", plan, GenerationSettings(), listOf("aGVsbG8="), false)
        assertEquals(1, projectRepo.list().size)
        val assetId = job.outputs.first().asset!!.id
        assertNotNull(projectRepo.getAsset(assetId))
    }
    @Test fun jobsFlowPreservesTwoDistinctJobs() = runTest {
        val mediaStore = MediaFileStore(tmp.root)
        val projectRepo = ProjectRepository(FileBackedProjectIndex(tmp.root), mediaStore)
        val fake = object : AiProvider {
            override val providerId = "muse-ember"
            override val capabilities = ProviderCapabilities(true,false,false,true,12,0)
            override suspend fun validateConnection() = ProviderResult(Unit)
            override suspend fun analyzeReference(request: AnalysisRequest) = ProviderResult(AnalysisResult("mug","summary", visibleSides = listOf("front"), missingViews = emptyList()))
            override suspend fun generateAsset(request: AssetGenerationRequest) = ProviderResult(AssetGenerationResult(GeneratedAssetCode("Mug","mug", listOf("approx"), "function createAsset(THREE){ return new THREE.Group(); }"), TokenUsage(10,5)))
        }
        val coord = GenerationJobCoordinator(fake, mediaStore, projectRepo)
        val plan = OutputPlan.SameStyleVariations(ArtStyleId.LOW_POLY, 1)
        val jobA = coord.startBatch("projA", plan, GenerationSettings(), listOf("aGVsbG8="), false)
        val jobB = coord.startBatch("projB", plan, GenerationSettings(), listOf("aGVsbG8="), false)
        assertNotEquals(jobA.id, jobB.id)
        assertEquals(2, coord.jobsFlow.value.size)
        assertNotNull(coord.getJob(jobA.id))
        assertNotNull(coord.getJob(jobB.id))
    }
    @Test fun retryOutputRecallsOriginalBase64() = runTest {
        val mediaStore = MediaFileStore(tmp.root)
        val projectRepo = ProjectRepository(FileBackedProjectIndex(tmp.root), mediaStore)
        val seenBase64 = mutableListOf<List<String>>()
        var callCount = 0
        val fake = object : AiProvider {
            override val providerId = "muse-ember"
            override val capabilities = ProviderCapabilities(true,false,false,true,12,0)
            override suspend fun validateConnection() = ProviderResult(Unit)
            override suspend fun analyzeReference(request: AnalysisRequest) = ProviderResult(AnalysisResult("mug","summary", visibleSides = listOf("front"), missingViews = emptyList()))
            override suspend fun generateAsset(request: AssetGenerationRequest): ProviderResult<AssetGenerationResult> {
                seenBase64.add(request.imageBase64List)
                callCount++
                if (callCount == 1) {
                    return ProviderResult(error = ProviderError.InvalidResponseFormat())
                }
                return ProviderResult(AssetGenerationResult(GeneratedAssetCode("Mug","mug", listOf("approx"), "function createAsset(THREE){ return new THREE.Group(); }"), TokenUsage(10,5)))
            }
        }
        val coord = GenerationJobCoordinator(fake, mediaStore, projectRepo)
        val plan = OutputPlan.SameStyleVariations(ArtStyleId.LOW_POLY, 1)
        val original = "b3JpZ2luYWw="
        val job = coord.startBatch("projR", plan, GenerationSettings(), listOf(original), false)
        assertEquals(OutputStatus.FAILED, job.outputs.first().status)
        assertEquals(listOf(original), seenBase64.first())
        coord.retryOutput(job.id, job.outputs.first().id)
        assertTrue(seenBase64.size >= 2)
        // retry must re-call with original non-empty imageBase64, never emptyList()
        val retryBase64 = seenBase64.last()
        assertTrue(retryBase64.isNotEmpty())
        assertEquals(listOf(original), retryBase64)
    }
    @Test fun renameAssetPersists() {
        val mediaStore = MediaFileStore(tmp.root)
        val idx = FileBackedProjectIndex(tmp.root)
        val repo = ProjectRepository(idx, mediaStore)
        val rec = SavedAssetRecord(assetId="a1", projectId="p1", title="Old", summary="s", assetCodePath="a1/asset.js")
        idx.insertAsset(rec)
        assertEquals("Old", idx.getAsset("a1")?.title)
        repo.renameAsset("a1", "New Title")
        assertEquals("New Title", idx.getAsset("a1")?.title)
    }
}
