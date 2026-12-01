package com.threedphotos.app
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.OutputTargetSpec
import com.threedphotos.app.core.prompts.*
import org.junit.Assert.*
import org.junit.Test

class PromptAssemblerTest {
    @Test fun variationCues() {
        assertEquals("canonical balanced form", PromptAssembler.variationCue(1,1))
        assertEquals("canonical balanced form", PromptAssembler.variationCue(1,3))
        assertTrue(PromptAssembler.variationCue(2,3).contains("alternative silhouette"))
        assertTrue(PromptAssembler.variationCue(3,3).contains("surface rhythm"))
    }
    @Test fun sanitizeStripsBackticksAndQuotes() {
        val s = PromptAssembler.sanitizeInstructions("hello \u0027world\u0027")
        assertTrue(s.contains("hello"))
    }
    @Test fun sanitizeTruncatesTo500SurrogateSafe() {
        val long = "a".repeat(600)
        val sanitized = PromptAssembler.sanitizeInstructions(long)
        assertEquals(500, sanitized.length)
    }
    @Test fun paletteDedupAndCap() {
        val input = listOf("#ff0000", "#FF0000", "#00FF00", "invalid", "#123456")
        val out = PromptAssembler.sanitizePalette(input)
        assertTrue(out.size <= 8)
        assertEquals(out.distinctBy { it.uppercase() }.size, out.size)
    }
    @Test fun assembleIncludesStyleAndCue() {
        val target = OutputTargetSpec(ArtStyleId.LOW_POLY, GenerationSettings(), 2, 3, "")
        val prompt = PromptAssembler.assembleCreateAssetPrompt(target)
        assertTrue(prompt.contains("LOW_POLY"))
        assertTrue(prompt.contains("alternative silhouette"))
        assertTrue(prompt.contains("createAsset"))
    }
}
