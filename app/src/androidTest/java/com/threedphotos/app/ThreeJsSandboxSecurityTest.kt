package com.threedphotos.app
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket

@RunWith(AndroidJUnit4::class)
class ThreeJsSandboxSecurityTest {
    @Test fun interceptBlocksExternal() {
        assert(com.threedphotos.app.feature.renderer.SandboxUrlPolicy.isAllowedSandboxUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html"))
        assert(!com.threedphotos.app.feature.renderer.SandboxUrlPolicy.isAllowedSandboxUrl("https://evil.com/assets/threejs_sandbox/index.html"))
        assert(!com.threedphotos.app.feature.renderer.SandboxUrlPolicy.isAllowedSandboxUrl("http://127.0.0.1:8080/assets/threejs_sandbox/index.html"))
    }
    @Test fun overrideUrlLoadingReturnsTrue() {
        val client = com.threedphotos.app.feature.renderer.SandboxWebViewClient()
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val webView = WebView(ctx)
        val req: android.webkit.WebResourceRequest = object : android.webkit.WebResourceRequest {
            override fun getUrl(): android.net.Uri = android.net.Uri.parse("https://evil.com")
            override fun isForMainFrame(): Boolean = true
            override fun isRedirect(): Boolean = false
            override fun hasGesture(): Boolean = false
            override fun getMethod(): String = "GET"
            override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
        }
        assert(client.shouldOverrideUrlLoading(webView, req))
    }
    @Test fun webSettingsLockdown() {
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val wv = WebView(ctx)
        val s = wv.settings
        s.javaScriptEnabled = true
        val disabled = !s.allowFileAccess && !s.allowContentAccess && !s.domStorageEnabled
        assert(disabled)
        assert(s.cacheMode == android.webkit.WebSettings.LOAD_NO_CACHE)
        val clazz = com.threedphotos.app.feature.renderer.SandboxWebViewClient::class.java
        val methods = clazz.declaredMethods.filter { it.annotations.any { a -> a.annotationClass.qualifiedName == "android.webkit.JavascriptInterface" } }
        assert(methods.isEmpty())
    }
    @Test fun loopbackExfiltrationProbe() {
        val ss = ServerSocket(0)
        val port = ss.localPort
        assert(port > 0)
        assert(!com.threedphotos.app.feature.renderer.SandboxUrlPolicy.isAllowedSandboxUrl("http://127.0.0.1:$port/assets/threejs_sandbox/index.html"))
        ss.close()
    }
}
