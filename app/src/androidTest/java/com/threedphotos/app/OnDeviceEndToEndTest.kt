package com.threedphotos.app

import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.threedphotos.app.core.model.CaptureMode
import com.threedphotos.app.core.model.CaptureProject
import com.threedphotos.app.core.model.SavedAssetRecord
import com.threedphotos.app.core.security.EncryptedSecretStore
import com.threedphotos.app.core.security.KeystoreAeadProvider
import com.threedphotos.app.core.storage.ProjectDatabaseHelper
import com.threedphotos.app.core.storage.SqliteProjectIndex
import com.threedphotos.app.feature.renderer.GlbExportController
import com.threedphotos.app.feature.renderer.SandboxBridgeMessage
import com.threedphotos.app.feature.renderer.configureSandboxWebView
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class OnDeviceEndToEndTest {
    @Test fun webViewBridgeAssetLoadedAndGlbExportEndToEnd() {
        val json = Json { ignoreUnknownKeys = true }
        val readyLatch = CountDownLatch(1)
        val loadedLatch = CountDownLatch(1)
        val completeLatch = CountDownLatch(1)
        val readyMsg = AtomicReference<SandboxBridgeMessage?>()
        val loadedMsg = AtomicReference<SandboxBridgeMessage?>()
        val chunks = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val byteLengthRef = java.util.concurrent.atomic.AtomicLong(0)
        val replyProxyRef = AtomicReference<androidx.webkit.JavaScriptReplyProxy?>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val ctx = instrumentation.targetContext
            val wv = WebView(ctx)
            configureSandboxWebView(wv, onMessage = { data, proxy ->
                val msg = try { json.decodeFromString<SandboxBridgeMessage>(data) } catch (_: Exception) { SandboxBridgeMessage() }
                when (msg.type) {
                    "sandboxReady" -> {
                        replyProxyRef.set(proxy)
                        readyMsg.set(msg)
                        readyLatch.countDown()
                    }
                    "assetLoaded" -> {
                        loadedMsg.set(msg)
                        loadedLatch.countDown()
                    }
                    "exportChunk" -> {
                        chunks[msg.index ?: 0] = msg.base64Slice ?: ""
                    }
                    "exportComplete" -> {
                        byteLengthRef.set((msg.byteLength ?: 0).toLong())
                        completeLatch.countDown()
                    }
                }
            })
            wv.loadUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html")
        }
        assertTrue("sandboxReady timed out", readyLatch.await(30, TimeUnit.SECONDS))
        val ready = readyMsg.get()!!
        assertEquals("170", ready.threeVersion)
        val proxy = replyProxyRef.get()!!
        val code = "function createAsset(THREE){ const top = new THREE.Mesh(new THREE.BoxGeometry(1,1,1)); top.position.y = 1; return top; }"
        instrumentation.runOnMainSync {
            proxy.postMessage(buildJsonObject { put("type", "loadAsset"); put("code", code); put("requestSeq", 1L) }.toString())
        }
        assertTrue("assetLoaded timed out", loadedLatch.await(30, TimeUnit.SECONDS))
        val loaded = loadedMsg.get()!!
        assertTrue("meshCount > 0, was " + loaded.stats?.meshCount, (loaded.stats?.meshCount ?: 0) > 0)
        assertTrue("triangleCount > 0, was " + loaded.stats?.triangleCount, (loaded.stats?.triangleCount ?: 0) > 0)
        instrumentation.runOnMainSync {
            proxy.postMessage(buildJsonObject { put("type", "exportGlb"); put("exportId", "e2e1"); put("requestSeq", 2L) }.toString())
        }
        assertTrue("exportComplete timed out", completeLatch.await(30, TimeUnit.SECONDS))
        val total = if (chunks.isNotEmpty()) chunks.size else 0
        assertTrue("export chunks received", total > 0)
        val ordered = (0 until total).map { chunks[it] ?: "" }
        assertTrue(ordered.all { it.isNotEmpty() })
        val bytes = GlbExportController().assembleChunks(ordered)
        assertEquals(byteLengthRef.get(), bytes.size.toLong())
        assertTrue(GlbExportController().validateGlb(bytes))
    }

    @Test fun keystoreTinkAeadRoundTripTestSlot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val store = EncryptedSecretStore(ctx, KeystoreAeadProvider(ctx))
        runBlocking {
            try {
                store.saveSecret("_android_test_slot", "dummy-test-value-123")
                assertEquals("dummy-test-value-123", store.readSecret("_android_test_slot"))
                assertTrue(store.hasSecret("_android_test_slot"))
            } finally {
                store.clearSlot("_android_test_slot")
            }
            assertEquals(null, store.readSecret("_android_test_slot"))
        }
    }

    @Test fun sqliteCascadeUpsertOnDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val helper = ProjectDatabaseHelper(ctx)
        helper.writableDatabase.use { db ->
            db.rawQuery("PRAGMA foreign_keys", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
        }
        val index = SqliteProjectIndex(helper)
        val pid = "test_project_e2e"
        val aid = "test_asset_e2e"
        try {
            index.upsertProject(CaptureProject(projectId = pid, captureMode = CaptureMode.SNAP_PHOTO, projectJsonPath = "project.json", createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
            index.insertAsset(SavedAssetRecord(assetId = aid, projectId = pid, title = "Old", summary = "s", assetCodePath = aid + "/asset.js", createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
            assertEquals("Old", index.getAsset(aid)?.title)
            index.renameAsset(aid, "Renamed")
            assertEquals("Renamed", index.getAsset(aid)?.title)
            assertEquals(1, index.listAssets().count { it.assetId == aid })
            // ON DELETE CASCADE: removing the project row must remove its assets
            helper.writableDatabase.use { db -> db.delete("projects", "projectId=?", arrayOf(pid)) }
            assertEquals(null, index.getAsset(aid))
        } finally {
            try { index.deleteAsset(aid) } catch (_: Exception) {}
            try { helper.writableDatabase.use { db -> db.delete("projects", "projectId=?", arrayOf(pid)) } } catch (_: Exception) {}
        }
    }
}
