package com.threedphotos.app
import org.junit.Assert.*
import org.junit.Test
import java.io.File
class SecurityRegistrationTest {
    @Test fun securityRegistersAeadConfigAndUsesKeysetNameAndAES() {
        val base = File(System.getProperty("user.dir"))
        // Test working dir is app module dir or project root; try both
        val candidates = listOf(
            File(base, "src/main/java/com/threedphotos/app/core/security/Security.kt"),
            File(base, "app/src/main/java/com/threedphotos/app/core/security/Security.kt"),
            File(base, "3DPhotos/app/src/main/java/com/threedphotos/app/core/security/Security.kt"),
            File("src/main/java/com/threedphotos/app/core/security/Security.kt"),
            File("app/src/main/java/com/threedphotos/app/core/security/Security.kt"),
            File("3DPhotos/app/src/main/java/com/threedphotos/app/core/security/Security.kt")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("Security.kt not found, tried " + candidates.map { it.path }, file)
        val txt = file!!.readText()
        assertTrue(txt.contains("AeadConfig.register()"))
        assertTrue(txt.contains("KEYSET_NAME"))
        assertTrue(txt.contains("AES256_GCM"))
        assertTrue(txt.contains("withSharedPref"))
        assertTrue(txt.contains("withSharedPref(context, KEYSET_NAME, KEYSET_PREF_FILE_NAME)"))
    }
}
