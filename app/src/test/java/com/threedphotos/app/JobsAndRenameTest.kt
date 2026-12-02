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
