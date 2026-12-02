package com.threedphotos.app.feature.renderer
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.JavaScriptReplyProxy
import com.threedphotos.app.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import android.os.Handler
import android.os.Looper
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class BridgeStats(val meshCount: Int = 0, val triangleCount: Int = 0, val boundingSize: List<Float> = emptyList())

@Serializable
data class RenderSnapshot(val angle: String, val base64Jpeg: String)

@Serializable
data class SnapshotItem(val angle: String, val base64Jpeg: String)

sealed interface SandboxInspectResult {
    data class Success(val stats: BridgeStats, val snapshots: List<RenderSnapshot>) : SandboxInspectResult
    data class Failure(val code: String, val message: String) : SandboxInspectResult
}

@Serializable
data class SandboxBridgeMessage(
    val type: String = "",
    val requestSeq: Long? = null,
    val code: String? = null,
    val preset: String? = null,
    val backgroundHex: String? = null,
    val mode: String? = null,
    val exportId: String? = null,
    val index: Int? = null,
    val totalChunks: Int? = null,
    val base64Slice: String? = null,
    val byteLength: Int? = null,
    val protocolVersion: String? = null,
    val threeVersion: String? = null,
    val message: String? = null,
    val stats: BridgeStats? = null,
    val snapshots: List<SnapshotItem>? = null,
    val executionMs: Long? = null
)

interface SandboxBridge {
    suspend fun loadAndInspect(code: String, timeoutMs: Long = 12_000L): SandboxInspectResult
    suspend fun verifyGlbExport(timeoutMs: Long = 15_000L): Result<ByteArray>
}

object SandboxUrlPolicy {
    private val ALLOWED_HOST = "appassets.androidplatform.net"
    fun isAllowedSandboxUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        if (rawUrl.contains("\\\\") || rawUrl.contains("?") || rawUrl.contains("#") || rawUrl.contains("%")) return false
        if (rawUrl.any { it < ' ' }) return false
        val uri = try { java.net.URI(rawUrl) } catch (_: Exception) { return false }
        if (!uri.scheme.equals("https", true)) return false
        if (uri.host != ALLOWED_HOST) return false
        if (uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val path = uri.path ?: ""
        if (path.isBlank() || path == "/") return false
        if (!path.startsWith("/assets/threejs_sandbox/")) return false
        val segments = path.split("/").filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." || it.isEmpty() }) return false
        return true
    }
}
const val WEBVIEW_BRIDGE_NAME = "threedphotosBridge"
const val MAX_EXECUTION_MS = 3000L
const val MAX_MESH_COUNT = 500
const val MAX_TRIANGLE_COUNT = 200000
const val MAX_TEXTURE_COUNT = 16
const val MAX_TEXTURE_EDGE = 1024
const val SANDBOX_LOAD_TIMEOUT_MS = 10000L
const val SANDBOX_EXPORT_TIMEOUT_MS = 15000L
const val MAX_GLB_BYTES = 25_165_824
const val RAW_CHUNK_BYTES = 196_608

class SandboxWebViewClient(
    private val allowed: (String) -> Boolean = { SandboxUrlPolicy.isAllowedSandboxUrl(it) },
    private val onBlocked: (String) -> Unit = {},
    private val assetLoader: androidx.webkit.WebViewAssetLoader? = null
) : android.webkit.WebViewClient() {
    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        val url = request?.url?.toString() ?: view?.url ?: ""
        if (!allowed(url)) {
            onBlocked(url)
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", mapOf("Cache-Control" to "no-store"), java.io.ByteArrayInputStream("".toByteArray()))
        }
        if (assetLoader != null && view != null) {
            try {
                val resp = assetLoader.shouldInterceptRequest(android.net.Uri.parse(url))
                if (resp != null) return resp
            } catch (_: Exception) {}
        }
        return null
    }
    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
    override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean = true
}

class GlbExportController {
    fun validateGlb(bytes: ByteArray): Boolean {
        if (bytes.size < 12 || bytes.size > MAX_GLB_BYTES) return false
        if (bytes[0] != 0x67.toByte() || bytes[1] != 0x6C.toByte() || bytes[2] != 0x54.toByte() || bytes[3] != 0x46.toByte()) return false
        val len = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8) or ((bytes[10].toInt() and 0xFF) shl 16) or ((bytes[11].toInt() and 0xFF) shl 24)
        if (len != bytes.size) return false
        val version = (bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8) or ((bytes[6].toInt() and 0xFF) shl 16) or ((bytes[7].toInt() and 0xFF) shl 24)
        return version == 2
    }
    fun assembleChunks(chunks: List<String>): ByteArray {
        val decoded = chunks.map { java.util.Base64.getDecoder().decode(it) }
        return decoded.fold(ByteArray(0)) { acc, b -> acc + b }
    }
}

class WebViewSandboxBridge : SandboxBridge {
    private val readyState = CompletableDeferred<Unit>()
    @Volatile private var proxy: JavaScriptReplyProxy? = null
    private val mutex = Mutex()
    private val seqGen = AtomicLong(1L)
    private val glbController = GlbExportController()
    private val json = Json { ignoreUnknownKeys = true }
    private val mainHandler = Handler(Looper.getMainLooper())

    // inspect pending state (guarded by mutex; deferreds completed from handleMessage)
    private var pendingAssetSeq: Long? = null
    private var pendingAssetDeferred: CompletableDeferred<SandboxInspectResult>? = null
    private var pendingSnapshotSeq: Long? = null
    private var pendingSnapshotDeferred: CompletableDeferred<List<RenderSnapshot>>? = null

    // export pending state
    private var pendingExportId: String? = null
    private val exportChunks = mutableMapOf<Int, String>()
    private var exportTotal: Int? = null
    private var pendingExportDeferred: CompletableDeferred<ByteArray>? = null
    private var pendingExportExpectedLength: Int? = null

    fun handleMessage(data: String, replyProxy: JavaScriptReplyProxy) {
        val msg = try { json.decodeFromString<SandboxBridgeMessage>(data) } catch (_: Exception) { return }
        when (msg.type) {
            "sandboxReady" -> {
                proxy = replyProxy
                if (!readyState.isCompleted) readyState.complete(Unit)
            }
            "assetLoaded" -> {
                val seq = msg.requestSeq
                val deferred = pendingAssetDeferred
                if (seq != null && deferred != null && seq == pendingAssetSeq && !deferred.isCompleted) {
                    val stats = msg.stats ?: BridgeStats()
                    deferred.complete(SandboxInspectResult.Success(stats, emptyList()))
                }
            }
            "sandboxError" -> {
                val seq = msg.requestSeq
                val deferred = pendingAssetDeferred
                if (seq != null && deferred != null && seq == pendingAssetSeq && !deferred.isCompleted) {
                    deferred.complete(SandboxInspectResult.Failure(msg.code ?: "SANDBOX_ERROR", msg.message ?: "sandbox error"))
                }
                val snapSeq = msg.requestSeq
                val snapDeferred = pendingSnapshotDeferred
                if (snapSeq != null && snapDeferred != null && snapSeq == pendingSnapshotSeq && !snapDeferred.isCompleted) {
                    snapDeferred.completeExceptionally(IllegalStateException(msg.message ?: "snapshot capture failed"))
                }
            }
            "snapshotsReady" -> {
                val seq = msg.requestSeq
                val deferred = pendingSnapshotDeferred
                if (seq != null && deferred != null && seq == pendingSnapshotSeq && !deferred.isCompleted) {
                    val list = (msg.snapshots ?: emptyList()).map { RenderSnapshot(it.angle, it.base64Jpeg) }
                    deferred.complete(list)
                }
            }
            "exportChunk" -> {
                if (msg.exportId != null && msg.exportId == pendingExportId && pendingExportDeferred != null) {
                    val idx = msg.index ?: return
                    exportChunks[idx] = msg.base64Slice ?: ""
                    exportTotal = msg.totalChunks
                }
            }
            "exportComplete" -> {
                if (msg.exportId != null && msg.exportId == pendingExportId) {
                    val deferred = pendingExportDeferred
                    if (deferred != null && !deferred.isCompleted) {
                        val total = msg.totalChunks ?: exportChunks.size
                        val ordered = (0 until total).map { exportChunks[it] ?: "" }
                        val expected = msg.byteLength
                        if (ordered.all { it.isNotEmpty() }) {
                            try {
                                val bytes = glbController.assembleChunks(ordered)
                                if (expected != null && bytes.size != expected) {
                                    deferred.completeExceptionally(IllegalStateException("GLB byteLength mismatch"))
                                } else if (!glbController.validateGlb(bytes)) {
                                    deferred.completeExceptionally(IllegalStateException("GLB validation failed"))
                                } else {
                                    pendingExportExpectedLength = expected
                                    deferred.complete(bytes)
                                }
                            } catch (e: Exception) {
                                if (!deferred.isCompleted) deferred.completeExceptionally(e)
                            }
                        } else {
                            deferred.completeExceptionally(IllegalStateException("Missing chunks"))
                        }
                    }
                }
            }
            "exportError" -> {
                if (msg.exportId != null && msg.exportId == pendingExportId) {
                    val deferred = pendingExportDeferred
                    if (deferred != null && !deferred.isCompleted) {
                        deferred.completeExceptionally(IllegalStateException(msg.message ?: "export failed"))
                    }
                }
            }
        }
    }

    private fun postMessage(payload: JsonObject) {
        val text = payload.toString()
        val p = proxy ?: return
        mainHandler.post { try { p.postMessage(text) } catch (_: Exception) {} }
    }

    override suspend fun loadAndInspect(code: String, timeoutMs: Long): SandboxInspectResult {
        currentCoroutineContext().ensureActive()
        val readyTimeout = minOf(timeoutMs, 5000L)
        val readyOk = withTimeoutOrNull(readyTimeout) { readyState.await(); true }
        if (readyOk == null || proxy == null || !readyState.isCompleted) {
            return SandboxInspectResult.Failure("SANDBOX_NOT_READY", "sandbox not ready")
        }
        return mutex.withLock {
            currentCoroutineContext().ensureActive()
            val n = seqGen.getAndIncrement()
            val snapSeq = n + 1
            seqGen.set(n + 2)
            val deadlineMs = timeoutMs
            // stage 1: loadAsset
            val assetDeferred = CompletableDeferred<SandboxInspectResult>()
            pendingAssetSeq = n
            pendingAssetDeferred = assetDeferred
            try {
                postMessage(buildJsonObject { put("type", "loadAsset"); put("code", code); put("requestSeq", n) })
                val assetResult = withTimeoutOrNull(deadlineMs) { assetDeferred.await() }
                if (assetResult == null) {
                    return SandboxInspectResult.Failure("TIMEOUT", "timeout waiting for assetLoaded requestSeq=$n")
                }
                if (assetResult is SandboxInspectResult.Failure) {
                    return assetResult
                }
                val stats = (assetResult as SandboxInspectResult.Success).stats
                currentCoroutineContext().ensureActive()
                // stage 2: captureSnapshots
                val snapDeferred = CompletableDeferred<List<RenderSnapshot>>()
                pendingSnapshotSeq = snapSeq
                pendingSnapshotDeferred = snapDeferred
                try {
                    postMessage(buildJsonObject {
                        put("type", "captureSnapshots")
                        put("requestSeq", snapSeq)
                        put("size", 384)
                        val arr = JsonArray(listOf("front", "three_quarter", "side", "top").map { kotlinx.serialization.json.JsonPrimitive(it) })
                        put("angles", arr)
                    })
                    val snapshots: List<RenderSnapshot>? = try {
                        withTimeoutOrNull(deadlineMs) { snapDeferred.await() }
                    } catch (e: Exception) {
                        return SandboxInspectResult.Failure("SANDBOX_ERROR", e.message ?: "snapshot capture failed")
                    }
                    if (snapshots == null) {
                        return SandboxInspectResult.Failure("TIMEOUT", "timeout waiting for snapshotsReady requestSeq=$snapSeq")
                    }
                    return SandboxInspectResult.Success(stats, snapshots)
                } finally {
                    if (pendingSnapshotSeq == snapSeq) { pendingSnapshotSeq = null; pendingSnapshotDeferred = null }
                }
            } finally {
                if (pendingAssetSeq == n) { pendingAssetSeq = null; pendingAssetDeferred = null }
            }
        }
    }

    override suspend fun verifyGlbExport(timeoutMs: Long): Result<ByteArray> {
        currentCoroutineContext().ensureActive()
        val readyTimeout = minOf(timeoutMs, 5000L)
        val readyOk = withTimeoutOrNull(readyTimeout) { readyState.await(); true }
        if (readyOk == null || proxy == null || !readyState.isCompleted) {
            return Result.failure(IllegalStateException("SANDBOX_NOT_READY"))
        }
        return try {
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                val exportId = "export_" + seqGen.getAndIncrement() + "_" + System.currentTimeMillis()
                val deferred = CompletableDeferred<ByteArray>()
                pendingExportId = exportId
                exportChunks.clear()
                exportTotal = null
                pendingExportDeferred = deferred
                pendingExportExpectedLength = null
                try {
                    postMessage(buildJsonObject { put("type", "exportGlb"); put("exportId", exportId) })
                    val bytes = withTimeoutOrNull(timeoutMs) { deferred.await() }
                    if (bytes == null) {
                        Result.failure(IllegalStateException("export timeout"))
                    } else {
                        // final validate (already done in handleMessage, re-check)
                        if (!glbController.validateGlb(bytes)) {
                            Result.failure(IllegalStateException("GLB validation failed"))
                        } else if (pendingExportExpectedLength != null && bytes.size != pendingExportExpectedLength) {
                            Result.failure(IllegalStateException("GLB byteLength mismatch"))
                        } else {
                            currentCoroutineContext().ensureActive()
                            Result.success(bytes)
                        }
                    }
                } finally {
                    if (pendingExportId == exportId) {
                        pendingExportId = null
                        pendingExportDeferred = null
                        exportChunks.clear()
                        exportTotal = null
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

class PreviewComparisonViewModel {
    var activeRequestSeq: Long = 0
    private var _outputs: List<GenerationOutput> = emptyList()
    val outputs: List<GenerationOutput> get() = _outputs
    fun switchTab(index: Int) { activeRequestSeq++ }
    fun setOutputs(list: List<GenerationOutput>) { _outputs = list; activeRequestSeq++ }
}

fun configureSandboxWebView(webView: WebView, onMessage: (String, JavaScriptReplyProxy) -> Unit, onBlocked: (String) -> Unit = {}) {
    val s = webView.settings
    s.javaScriptEnabled = true
    s.allowFileAccess = false
    s.allowContentAccess = false
    s.domStorageEnabled = false
    s.databaseEnabled = false
    s.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
    s.javaScriptCanOpenWindowsAutomatically = false
    s.setSupportMultipleWindows(false)
    s.safeBrowsingEnabled = true
    s.mediaPlaybackRequiresUserGesture = true
    s.setGeolocationEnabled(false)
    s.allowFileAccessFromFileURLs = false
    s.allowUniversalAccessFromFileURLs = false
    s.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
    val assetLoader = androidx.webkit.WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", androidx.webkit.WebViewAssetLoader.AssetsPathHandler(webView.context))
        .build()
    webView.webViewClient = SandboxWebViewClient(assetLoader = assetLoader, onBlocked = onBlocked)
    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        WebViewCompat.addWebMessageListener(webView, WEBVIEW_BRIDGE_NAME, setOf("https://appassets.androidplatform.net")) { _, message, _, isMainFrame, replyProxy ->
            if (isMainFrame) {
                val data = try { message.data ?: return@addWebMessageListener } catch (_: Exception) { return@addWebMessageListener }
                onMessage(data, replyProxy)
            }
        }
    }
}

@Composable
fun ThreeJsSandboxWebView(
    code: String,
    onReady: ()->Unit = {},
    onStats: (BridgeStats)->Unit = {},
    modifier: Modifier = Modifier,
    cameraPreset: String = "front",
    cameraCommandNonce: Int = 0,
    backgroundDark: Boolean = true,
    exportTrigger: String? = null,
    onGlbExported: (ByteArray)->Unit = {},
    onExportError: (String)->Unit = {},
    bridge: WebViewSandboxBridge? = null
) {
    var loaded by remember { mutableStateOf(false) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var showReload by remember { mutableStateOf(false) }
    var nonce by remember { mutableStateOf(0) }
    var replyProxy by remember { mutableStateOf<JavaScriptReplyProxy?>(null) }
    var requestSeq by remember { mutableStateOf(0L) }
    var exportId by remember { mutableStateOf<String?>(null) }
    val exportChunks = remember { mutableMapOf<Int, String>() }
    var exportTotal by remember { mutableStateOf<Int?>(null) }
    val json = remember { Json { ignoreUnknownKeys = true } }
    val glbController = remember { GlbExportController() }
    val onMessage: (String, JavaScriptReplyProxy) -> Unit = { data, proxy ->
        if (bridge != null) {
            try { bridge.handleMessage(data, proxy) } catch (_: Exception) {}
        }
        val msg = try { json.decodeFromString<SandboxBridgeMessage>(data) } catch (_: Exception) { SandboxBridgeMessage() }
        when (msg.type) {
            "sandboxReady" -> {
                replyProxy = proxy
                loaded = true
                showReload = false
                if (bridge == null && code.isNotBlank()) {
                    requestSeq++
                    proxy.postMessage(buildJsonObject { put("type", "loadAsset"); put("code", code); put("requestSeq", requestSeq) }.toString())
                }
            }
            "assetLoaded" -> { loaded = true; msg.stats?.let { onStats(it) }; onReady() }
            "sandboxError" -> { errorBanner = msg.message ?: "sandbox error" }
            "exportChunk" -> {
                if (msg.exportId != null && msg.exportId == exportId) {
                    val idx = msg.index ?: 0
                    exportChunks[idx] = msg.base64Slice ?: ""
                    exportTotal = msg.totalChunks
                }
            }
            "exportComplete" -> {
                if (msg.exportId != null && msg.exportId == exportId) {
                    val total = msg.totalChunks ?: exportChunks.size
                    val ordered = (0 until total).map { exportChunks[it] ?: "" }
                    if (ordered.all { it.isNotEmpty() }) {
                        val bytes = glbController.assembleChunks(ordered)
                        if (glbController.validateGlb(bytes) && bytes.size == msg.byteLength) onGlbExported(bytes) else onExportError("GLB validation failed")
                    } else onExportError("Missing chunks")
                    exportChunks.clear()
                }
            }
            "exportError" -> {
                if (msg.exportId != null && msg.exportId == exportId) {
                    onExportError(msg.message ?: "export failed")
                    exportChunks.clear()
                }
            }
        }
    }
    LaunchedEffect(code, loaded, replyProxy) {
        if (bridge == null && loaded && replyProxy != null && code.isNotBlank()) {
            requestSeq++
            try { replyProxy?.postMessage(buildJsonObject { put("type", "loadAsset"); put("code", code); put("requestSeq", requestSeq) }.toString()) } catch (_: Exception) {}
        }
    }
    LaunchedEffect(cameraPreset, cameraCommandNonce, replyProxy, loaded) {
        if (loaded && replyProxy != null) {
            val preset = if (cameraPreset.equals("reset", true)) null else cameraPreset.lowercase()
            try {
                if (preset == null) replyProxy?.postMessage("""{"type":"resetCamera","requestSeq":$requestSeq}""")
                else replyProxy?.postMessage("""{"type":"setCameraView","preset":"$preset","requestSeq":$requestSeq}""")
            } catch (_: Exception) {}
        }
    }
    LaunchedEffect(backgroundDark, replyProxy, loaded) {
        if (loaded && replyProxy != null) {
            val hex = if (backgroundDark) "#222836" else "#F4F6FA"
            try { replyProxy?.postMessage("""{"type":"setBackground","backgroundHex":"$hex","requestSeq":$requestSeq}""") } catch (_: Exception) {}
        }
    }
    LaunchedEffect(exportTrigger, replyProxy, loaded) {
        if (exportTrigger != null && loaded && replyProxy != null) {
            exportId = exportTrigger
            exportChunks.clear()
            try { replyProxy?.postMessage("""{"type":"exportGlb","exportId":"$exportTrigger","requestSeq":$requestSeq}""") } catch (_: Exception) {}
            // 15s watchdog handled via onExportError timeout in caller if no response
        }
    }
    Box(modifier) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Card { Text("Sandbox unsupported on this device") }
        } else if (showReload) {
            Card {
                Column {
                    Text("Failed to load viewer")
                    Button(onClick = { showReload = false; nonce++ }) { Text("Reload 3D Viewer") }
                }
            }
        } else {
            if (!loaded) {
                LaunchedEffect(nonce) {
                    kotlinx.coroutines.delay(SANDBOX_LOAD_TIMEOUT_MS)
                    if (!loaded) showReload = true
                }
            }
            Column {
                if (errorBanner != null) {
                    Card { Text(errorBanner!!) }
                }
                key(nonce) {
                    androidx.compose.ui.viewinterop.AndroidView(
                        factory = { ctx ->
                            val wv = WebView(ctx)
                            configureSandboxWebView(wv, onMessage = onMessage, onBlocked = { url ->
                                if (!url.endsWith("/favicon.ico")) {
                                    errorBanner = "Blocked: " + url
                                }
                            })
                            wv.loadUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html")
                            wv
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                }
            }
        }
    }
}

/** Legacy one-shot preview. Prefer Agent Studio viewport for new flows. */
@Composable
fun PreviewComparisonScreen(outputs: List<GenerationOutput>, onSelect: (Int)->Unit = {}, modifier: Modifier = Modifier, onExportGlb: ()->Unit = {}, onRetryOutput: (String)->Unit = {}) {
    var selected by remember { mutableStateOf(0) }
    var backgroundDark by remember { mutableStateOf(true) }
    var cameraPreset by remember { mutableStateOf("front") }
    var exportTrigger by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val vm = remember { PreviewComparisonViewModel() }
    Column(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Preview comparison - " + outputs.size + " variations")
        Text("This is an artistic approximation; not a biometric clone.")
        Text("providerId=muse-ember modelId=muse-ember-1.0")
        Row {
            outputs.forEachIndexed { idx, _ ->
                FilterChip(selected = selected==idx, onClick = { selected = idx; vm.switchTab(idx); onSelect(idx) }, label = { Text("Var " + (idx+1)) })
            }
        }
        Row {
            listOf("Front","Back","Top","Side","Reset").forEach { p ->
                FilterChip(selected = cameraPreset==p.lowercase(), onClick = { cameraPreset = p.lowercase() }, label = { Text(p) })
            }
        }
        Row {
            FilterChip(selected = backgroundDark, onClick = { backgroundDark = true }, label = { Text("Dark") })
            FilterChip(selected = !backgroundDark, onClick = { backgroundDark = false }, label = { Text("Light") })
            Button(onClick = { exportTrigger = "export_" + System.currentTimeMillis() }) { Text("Export GLB") }
        }
        if (outputs.isNotEmpty()) {
            val cur = outputs[selected]
            Text("Variation " + cur.variationIndex + "/" + cur.variationTotal + " - " + cur.status + " - " + cur.asset?.title.orEmpty())
            if (cur.status == OutputStatus.FAILED || cur.error != null) {
                Card {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Generation failed: " + (cur.error ?: "Unknown error"))
                        if ((cur.error ?: "").contains("Missing credentials")) {
                            Text("Enter your Meta API key in Settings first.")
                        }
                        Button(onClick = { onRetryOutput(cur.id) }) { Text("Retry") }
                    }
                }
            } else if (cur.status == OutputStatus.IN_PROGRESS || cur.status == OutputStatus.QUEUED) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("Generating 3D model with Meta Muse Ember...")
                }
            }
            cur.asset?.approximations?.forEach { Text("\u2022 " + it) }
            ThreeJsSandboxWebView(
                code = cur.asset?.codeJs ?: "",
                cameraPreset = cameraPreset,
                backgroundDark = backgroundDark,
                exportTrigger = exportTrigger,
                onGlbExported = { bytes ->
                    // Write to cacheDir/exports and launch share + SAF save
                    val dir = File(context.cacheDir, "exports")
                    dir.mkdirs()
                    val safeTitle = (cur.asset?.title ?: "model").replace(Regex("[^a-zA-Z0-9_-]+"), "_").take(48)
                    val out = File(dir, safeTitle + ".glb")
                    Files.write(out.toPath(), bytes)
                    // SAF save via CreateDocument would be via ActivityResult; here launch share
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", out)
                    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "model/gltf-binary"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(android.content.Intent.createChooser(intent, "Share GLB"))
                },
                onExportError = { err -> }
            )
        } else {
            Text("No outputs")
        }
    }
}
