package com.threedphotos.app
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket

@RunWith(AndroidJUnit4::class)
class ThreeJsSandboxSecurityTest {
    @Test fun webSettingsLockdownAfterConfigure() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val ctx = instrumentation.targetContext
            val wv = WebView(ctx)
            // Configure before asserting - as required
            com.threedphotos.app.feature.renderer.configureSandboxWebView(wv, onMessage = { _, _ -> })
            val s = wv.settings
            assert(s.javaScriptEnabled)
            assert(!s.allowFileAccess)
            assert(!s.allowContentAccess)
            assert(!s.domStorageEnabled)
            assert(!s.databaseEnabled)
            assert(s.cacheMode == android.webkit.WebSettings.LOAD_NO_CACHE)
        }
    }
    @Test fun reflectiveAuditZeroJavascriptInterface() {
        val targets = listOf(
            com.threedphotos.app.feature.renderer.SandboxWebViewClient::class.java,
            Class.forName("com.threedphotos.app.feature.renderer.RendererKt")
        )
        for (clazz in targets) {
            val methods = clazz.declaredMethods.filter { it.annotations.any { a -> a.annotationClass.qualifiedName == "android.webkit.JavascriptInterface" } }
            assert(methods.isEmpty())
        }
    }
    @Test fun loopbackExfiltrationProbe() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ss = ServerSocket(0)
        val port = ss.localPort
        instrumentation.runOnMainSync {
            val ctx = instrumentation.targetContext
            val wv = WebView(ctx)
            com.threedphotos.app.feature.renderer.configureSandboxWebView(wv, onMessage = { _, _ -> })
            val client = wv.webViewClient
            assert(client != null)
            // Load sandbox via allowed URL - should not open TCP to loopback
            wv.loadUrl("https://appassets.androidplatform.net/assets/threejs_sandbox/index.html")
        }
        Thread.sleep(500)
        // Try connecting to server socket - should have 0 connections
        ss.soTimeout = 300
        try {
            val sock = ss.accept()
            fail("loopback connection should be blocked, got " + sock.toString())
        } catch (e: Exception) {
            // Expected timeout - no connection
        }
        ss.close()
    }
    @Test fun interceptBlocksExternal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val client = com.threedphotos.app.feature.renderer.SandboxWebViewClient()
            val ctx = instrumentation.targetContext
            val wv = WebView(ctx)
            // Should intercept external and return 403
            val req: android.webkit.WebResourceRequest = object : android.webkit.WebResourceRequest {
                override fun getUrl(): android.net.Uri = android.net.Uri.parse("https://evil.com")
                override fun isForMainFrame(): Boolean = true
                override fun isRedirect(): Boolean = false
                override fun hasGesture(): Boolean = false
                override fun getMethod(): String = "GET"
                override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
            }
            val resp = client.shouldInterceptRequest(wv, req)
            assert(resp != null && resp.statusCode == 403)
        }
    }
}
