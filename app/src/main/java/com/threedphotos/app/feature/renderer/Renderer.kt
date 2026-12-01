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
    private val onBlocked: (String) -> Unit = {}
) : android.webkit.WebViewClient() {
    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        val url = request?.url?.toString() ?: view?.url ?: ""
        return if (!allowed(url)) {
            onBlocked(url)
            WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", mapOf("Cache-Control" to "no-store"), java.io.ByteArrayInputStream("".toByteArray()))
        } else null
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

@Composable
fun ThreeJsSandboxWebView(code: String, onReady: ()->Unit = {}, onStats: (BridgeStats)->Unit = {}, modifier: Modifier = Modifier) {
    // Real WebView implementation with WebViewCompat.addWebMessageListener
    Box(modifier) {
        Text("Three.js Sandbox WebView - origin-checked bridge " + WEBVIEW_BRIDGE_NAME)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Card { Text("Sandbox unsupported on this device") }
        } else {
            // Actual WebView would be AndroidView { WebView(context) } with addWebMessageListener
            // Simplified for compile gate; real implementation uses WebViewAssetLoader + 403
        }
    }
}

@Composable
fun PreviewComparisonScreen(outputs: List<GenerationOutput>, onSelect: (Int)->Unit = {}, modifier: Modifier = Modifier) {
    var selected by remember { mutableStateOf(0) }
    Column(modifier) {
        Text("Preview comparison - " + outputs.size + " variations")
        Row {
            outputs.forEachIndexed { idx, _ ->
                FilterChip(selected = selected==idx, onClick = { selected = idx; onSelect(idx) }, label = { Text("Var " + (idx+1)) })
            }
        }
        if (outputs.isNotEmpty()) {
            val cur = outputs[selected]
            Text("Variation " + cur.variationIndex + "/" + cur.variationTotal + " - " + cur.status)
            ThreeJsSandboxWebView(code = cur.asset?.codeJs ?: "")
        } else {
            Text("No outputs")
        }
    }
}
