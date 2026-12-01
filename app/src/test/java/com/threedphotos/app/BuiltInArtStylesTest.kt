package com.threedphotos.app
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.prompts.*
import org.junit.Assert.*
import org.junit.Test

class BuiltInArtStylesTest {
    @Test fun fourStylesExist() {
        assertEquals(4, BuiltInArtStyles.ALL.size)
        val ids = BuiltInArtStyles.ALL.map { it.first }.toSet()
        assertTrue(ids.contains(ArtStyleId.LOW_POLY))
        assertTrue(ids.contains(ArtStyleId.PIXELATED))
        assertTrue(ids.contains(ArtStyleId.VOXEL))
        assertTrue(ids.contains(ArtStyleId.IMPRESSIONISTIC))
    }
    @Test fun pixelatedRequiresNearestFilterLogic() {
        val code = "function createAsset(THREE){ const c=document.createElement(\u0027canvas\u0027); c.width=64; c.height=64; const t=new THREE.CanvasTexture(c); t.magFilter=THREE.NearestFilter; t.minFilter=THREE.NearestFilter; t.generateMipmaps=false; const g=new THREE.Group(); const m=new THREE.Mesh(new THREE.BoxGeometry(1,1,1), new THREE.MeshStandardMaterial({map:t})); g.add(m); return g; }"
        val v = ThreeJsStaticValidator.validate(code)
        assertTrue("pixelated NearestFilter should be valid, got " + v.violations, v.isValid)
    }
    @Test fun pixelatedSeparatedFromVoxel() {
        val pix = BuiltInArtStyles.ALL.first { it.first == ArtStyleId.PIXELATED }
        val vox = BuiltInArtStyles.ALL.first { it.first == ArtStyleId.VOXEL }
        assertEquals(TextureResolution.PX_64, pix.third.textureResolution)
        assertEquals(TextureResolution.NONE_VERTEX_ONLY, vox.third.textureResolution)
    }
    @Test fun voxelUsesBoxGeometryContract() {
        val code = "function createAsset(THREE){ const g=new THREE.Group(); for(let x=0;x<3;x++){ for(let y=0;y<3;y++){ const m=new THREE.Mesh(new THREE.BoxGeometry(1,1,1), new THREE.MeshStandardMaterial({color:0xff0000})); m.position.set(x,y,0); g.add(m); } } return g; }"
        assertTrue(ThreeJsStaticValidator.validate(code).isValid)
    }
    @Test fun lowPolyContract() {
        val code = "function createAsset(THREE){ const g=new THREE.Group(); const m=new THREE.Mesh(new THREE.BoxGeometry(1,1,1), new THREE.MeshStandardMaterial({flatShading:true})); g.add(m); return g; }"
        assertTrue(ThreeJsStaticValidator.validate(code).isValid)
    }
}
