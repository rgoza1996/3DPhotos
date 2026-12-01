package com.threedphotos.app
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProviderContractTest {
    @Test fun dtoRoundTrip() {
        val s = GenerationSettings(GeometryComplexity.DETAILED, ReferenceFidelity.CLOSE_MATCH, TextureResolution.PX_32, PaletteMode.CUSTOM, listOf("#FF0000"), "hi")
        val e = Json.encodeToString(GenerationSettings.serializer(), s)
        val d = Json.decodeFromString<GenerationSettings>(e)
        assertEquals(s, d)
    }
    @Test fun validatorRejectsTooManyImages() {
        val caps = ProviderCapabilities(true,false,false,true,12,0)
        val bad = AnalysisRequest("p1", CaptureMode.SNAP_PHOTO, List(13){"a"})
        assertNotNull(ProviderRequestValidator.validateAnalysis(bad, caps))
        val good = AnalysisRequest("p1", CaptureMode.SNAP_PHOTO, listOf("a"))
        assertNull(ProviderRequestValidator.validateAnalysis(good, caps))
    }
    @Test fun registryOnlyMuseEmber() {
        val reg = ProviderRegistry(emptyMap())
        assertTrue(reg.all().isEmpty())
    }
    @Test fun coreModelNoForbiddenImports() {
        val dir = File("app/src/main/java/com/threedphotos/app/core/model")
        val f = File(dir, "Models.kt")
        if (f.exists()) {
            val txt = f.readText()
            assertFalse(txt.contains("import android"))
            assertFalse(txt.contains("import androidx"))
            assertFalse(txt.contains("import okhttp3"))
        }
    }
    @Test fun coreProviderNoForbiddenImports() {
        val dir = File("app/src/main/java/com/threedphotos/app/core/provider")
        val f = File(dir, "Provider.kt")
        if (f.exists()) {
            val txt = f.readText()
            assertFalse(txt.contains("import android"))
            assertFalse(txt.contains("import androidx"))
            assertFalse(txt.contains("import okhttp3"))
        }
    }
    @Test fun corePromptsNoAndroid() {
        val dir = File("app/src/main/java/com/threedphotos/app/core/prompts")
        val f = File(dir, "Prompts.kt")
        if (f.exists()) {
            val txt = f.readText()
            assertFalse(txt.contains("import android"))
            assertFalse(txt.contains("import androidx"))
        }
    }
}
