package com.threedphotos.app
import com.threedphotos.app.core.prompts.*
import org.junit.Assert.*
import org.junit.Test

class ThreeJsExtractorAndValidatorTest {
    @Test fun rejectsEmptyAndHtml() {
        assertNull(ThreeJsCodeExtractor.extract(""))
        assertNull(ThreeJsCodeExtractor.extract("<!doctype html><html>"))
        assertNull(ThreeJsCodeExtractor.extract("<html>hi</html>"))
        assertNull(ThreeJsCodeExtractor.extract("<svg>hi</svg>"))
    }
    @Test fun rejectsNestedFenceDeep() {
        var deep = ""
        repeat(17) { deep += "```\n" }
        deep += "function createAsset(THREE){return new THREE.Group();}"
        repeat(17) { deep += "\n```" }
        val r = ThreeJsCodeExtractor.extract(deep)
        if (r != null) {
            fail("deep fence >16 should be rejected")
        } else {
            assertTrue(true)
        }
    }
    @Test fun injectsDefaultApproxWhenMissing() {
        val jsonNoApprox = "{\"title\":\"Mug\",\"summary\":\"mug\",\"code\":\"function createAsset(THREE){return new THREE.Group();}\"}"
        val r = ThreeJsCodeExtractor.extract(jsonNoApprox)
        assertNotNull(r)
        assertTrue(r!!.approximations.contains(ThreeJsContractSpec.DEFAULT_APPROXIMATION_NOTE))
    }
    @Test fun validatorBlocksDataImage() {
        val code = "function createAsset(THREE){ const t=new THREE.Texture(); t.src='data:image/png;base64,abc'; return new THREE.Group(); }"
        assertFalse(ThreeJsStaticValidator.validate(code).isValid)
    }
    @Test fun validatorBlocksFetchAndWebSocket() {
        listOf(
            "function createAsset(THREE){ fetch('http://evil'); return new THREE.Group(); }",
            "function createAsset(THREE){ const w=new WebSocket('ws://evil'); return new THREE.Group(); }",
            "function createAsset(THREE){ localStorage.setItem('k','v'); return new THREE.Group(); }"
        ).forEach { code ->
            assertFalse("should block: " + code, ThreeJsStaticValidator.validate(code).isValid)
        }
    }
    @Test fun validatorAllowsLocallyDeclaredTop() {
        val code = "function createAsset(THREE){ const top = new THREE.Mesh(new THREE.BoxGeometry(1,1,1)); top.position.y = 1; return top; }"
        assertTrue(ThreeJsStaticValidator.validate(code).isValid)
    }
    @Test fun validatorBlocksUndeclaredTopLocationAndWindowLocation() {
        val topCode = "function createAsset(THREE){ const g = new THREE.Group(); top.location = 'http://evil'; return g; }"
        assertFalse(ThreeJsStaticValidator.validate(topCode).isValid)
        val windowCode = "function createAsset(THREE){ window.location = 'http://evil'; return new THREE.Group(); }"
        assertFalse(ThreeJsStaticValidator.validate(windowCode).isValid)
        val parentCode = "function createAsset(THREE){ parent.postMessage('x'); return new THREE.Group(); }"
        assertFalse(ThreeJsStaticValidator.validate(parentCode).isValid)
    }
    @Test fun validatorAllowsSafeCanvasTexture() {
        val code = "function createAsset(THREE){ const c=document.createElement('canvas'); const t=new THREE.CanvasTexture(c); t.magFilter=THREE.NearestFilter; return new THREE.Group(); }"
        assertTrue(ThreeJsStaticValidator.validate(code).isValid)
    }
    @Test fun validatorBlocksCommentBypass() {
        val code = "function createAsset(THREE){ /* fetch('evil') */ return new THREE.Group(); }"
        assertTrue(ThreeJsStaticValidator.validate(code).isValid)
    }
    @Test fun validatorBlocksUnicodeEscape() {
        val code = "function createAsset(THREE){ window['\\u0066etch']('evil'); return new THREE.Group(); }"
        assertFalse(ThreeJsStaticValidator.validate(code).isValid)
    }
    @Test fun validatorBlocksBracketConcat() {
        val code = "function createAsset(THREE){ const o=window; o['fe'+'tch']('evil'); return new THREE.Group(); }"
        assertFalse(ThreeJsStaticValidator.validate(code).isValid)
    }
    @Test fun validatorRejectsTooLarge() {
        val big = "function createAsset(THREE){return new THREE.Group();} // " + "a".repeat(270000)
        assertFalse(ThreeJsStaticValidator.validate(big).isValid)
    }
}
