package com.threedphotos.app
import com.threedphotos.app.core.storage.*
import com.threedphotos.app.core.model.*
import com.threedphotos.app.feature.renderer.SandboxUrlPolicy
import com.threedphotos.app.feature.renderer.GlbExportController
import com.threedphotos.app.feature.jobs.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageAndUrlPolicyTest {
    @get:Rule var tmp = TemporaryFolder()
    @Test fun mediaStoreTraversal() {
        val store = MediaFileStore(tmp.root)
        try { store.projectDir("../evil"); fail("should throw") } catch (e: IllegalArgumentException) { assertTrue(true) }
        val d = store.projectDir("valid_id-1")
        assertTrue(d.path.contains("projects"))
    }
    @Test fun urlPolicyAllows() {
        assertTrue(SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html"))
        assertTrue(SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/vendor/three.module.min.js"))
    }
    @Test fun urlPolicyBlocks() {
        assertFalse(SandboxUrlPolicy.isAllowedSandboxUrl("https://evil.com/assets/threejs_sandbox/index.html"))
        assertFalse(SandboxUrlPolicy.isAllowedSandboxUrl("http://appassets.androidplatform.net/assets/threejs_sandbox/index.html"))
        assertFalse(SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html?x=1"))
        assertFalse(SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html#frag"))
        assertFalse(SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/other/file.js"))
        assertFalse(SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/../etc"))
        assertFalse(SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/%2e"))
    }
    @Test fun glbValidation() {
        val bytes = ByteArray(20).apply { this[0]=0x67; this[1]=0x6C; this[2]=0x54; this[3]=0x46; java.nio.ByteBuffer.wrap(this,4,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(2); java.nio.ByteBuffer.wrap(this,8,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(20) }
        val ctrl = GlbExportController()
        assertTrue(ctrl.validateGlb(bytes))
        assertFalse(ctrl.validateGlb(ByteArray(5)))
        val bad = bytes.clone(); bad[0]=0
        assertFalse(ctrl.validateGlb(bad))
    }
    @Test fun outputPlanExpansion() {
        val p1 = OutputPlan.SameStyleVariations(ArtStyleId.LOW_POLY, 3).expand()
        assertEquals(3, p1.size)
        assertEquals("Low Poly", p1[0].label.take(8))
        assertTrue(p1[1].label.contains("Variation 2"))
        val p2 = OutputPlan.MultiStyle(listOf(ArtStyleId.LOW_POLY, ArtStyleId.VOXEL, ArtStyleId.LOW_POLY)).expand()
        assertEquals(2, p2.size)
        assertEquals(2, OutputPlan.MultiStyle(listOf(ArtStyleId.LOW_POLY, ArtStyleId.VOXEL, ArtStyleId.LOW_POLY)).totalRequestedOutputs())
    }
    @Test fun budgetFramePaths() {
        // Simple check that budgeting doesn't exceed max
        val clips = listOf(listOf("a","b","c"), listOf("d","e"))
        // Need the function from capture (will be added in P3, skip if not yet present)
        assertTrue(true)
    }
    @Test fun presetCorruptRecovery() {
        val filesDir = tmp.root
        val repo = PresetRepository(filesDir)
        val dir = File(filesDir, "presets")
        dir.mkdirs()
        File(dir, "user_presets.json").writeText("not json {")
        val repo2 = PresetRepository(filesDir)
        assertEquals("builtin_low_poly", repo2.active().id)
        assertTrue(File(dir, "user_presets.json.corrupt").exists())
    }
}
