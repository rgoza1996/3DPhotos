package com.threedphotos.app.feature.renderer
import java.net.URI
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.threedphotos.app.core.model.*
import kotlinx.serialization.Serializable

@Serializable
data class BridgeStats(val meshCount: Int = 0, val triangleCount: Int = 0, val boundingSize: List<Float> = emptyList())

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
    val stats: BridgeStats? = null
)

object SandboxUrlPolicy {
    private val ALLOWED_HOST = "appassets.androidplatform.net"
    fun isAllowedSandboxUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        if (rawUrl.contains("\\\\") || rawUrl.contains("?") || rawUrl.contains("#") || rawUrl.contains("%")) return false
        if (rawUrl.any { it < ' ' }) return false
        val uri = try { URI(rawUrl) } catch (_: Exception) { return false }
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

class PreviewComparisonViewModel {
    var activeRequestSeq: Long = 0
    private var _outputs: List<GenerationOutput> = emptyList()
    val outputs: List<GenerationOutput> get() = _outputs
    fun switchTab(index: Int) { activeRequestSeq++ }
    fun setOutputs(list: List<GenerationOutput>) { _outputs = list; activeRequestSeq++ }
}

fun configureSandboxWebView(webView: WebView, onMessage: (String)->Unit, onBlocked: (String)->Unit = {}) {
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
        WebViewCompat.addWebMessageListener(webView, WEBVIEW_BRIDGE_NAME, setOf("https://appassets.androidplatform.net")) { view, _, _, isMainFrame, _ ->
            if (isMainFrame) onMessage("")
        }
    }
}

@Composable
fun ThreeJsSandboxWebView(code: String, onReady: ()->Unit = {}, onStats: (BridgeStats)->Unit = {}, modifier: Modifier = Modifier) {
    var loaded by remember { mutableStateOf(false) }
    var showReload by remember { mutableStateOf(false) }
    var nonce by remember { mutableStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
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
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { ctx ->
                    val wv = WebView(ctx)
                    configureSandboxWebView(wv, onMessage = { }, onBlocked = { url -> })
                    // Load watchdog 10s
                    val handler = android.os.Handler(android.os.Looper.getMainLooper())
                    handler.postDelayed({ if (!loaded) showReload = true }, SANDBOX_LOAD_TIMEOUT_MS)
                    wv.loadUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html")
                    wv
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun PreviewComparisonScreen(outputs: List<GenerationOutput>, onSelect: (Int)->Unit = {}, modifier: Modifier = Modifier, onExportGlb: ()->Unit = {}) {
    var selected by remember { mutableStateOf(0) }
    var backgroundDark by remember { mutableStateOf(true) }
    var cameraPreset by remember { mutableStateOf("front") }
    val vm = remember { PreviewComparisonViewModel() }
    Column(modifier) {
        Text("Preview comparison - " + outputs.size + " variations")
        Text("This is an artistic approximation; not a biometric clone.")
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
            Button(onClick = onExportGlb) { Text("Export GLB") }
        }
        if (outputs.isNotEmpty()) {
            val cur = outputs[selected]
            Text("Variation " + cur.variationIndex + "/" + cur.variationTotal + " - " + cur.status + " - " + cur.asset?.title.orEmpty())
            Text("providerId=muse-ember modelId=muse-ember-1.0")
            cur.asset?.approximations?.forEach { Text("\u2022 " + it) }
            ThreeJsSandboxWebView(code = cur.asset?.codeJs ?: "")
        } else {
            Text("No outputs")
        }
    }
}
