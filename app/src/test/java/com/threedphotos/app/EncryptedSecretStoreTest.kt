package com.threedphotos.app
import com.threedphotos.app.core.security.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class EncryptedSecretStoreTest {
    @get:Rule
    var tmpFolder = TemporaryFolder()
    @Test fun encryptDecryptJVM() = runTest {
        val aead = JvmAesGcmAead()
        val plain = "secret-key-value"
        val ct = aead.encrypt(plain.toByteArray(), "ember_api_key".toByteArray())
        val pt = String(aead.decrypt(ct, "ember_api_key".toByteArray()))
        assertEquals(plain, pt)
    }
    @Test fun crossSlotAadFails() {
        val aead = JvmAesGcmAead()
        val ct = aead.encrypt("hello".toByteArray(), "slotA".toByteArray())
        try {
            aead.decrypt(ct, "slotB".toByteArray())
            fail("should fail with wrong AAD")
        } catch (e: Exception) {
            assertTrue(true)
        }
    }
    @Test fun base64Encoding() {
        val data = ByteArray(10) { it.toByte() }
        val b64 = Base64.getEncoder().encodeToString(data)
        assertEquals(data.toList(), Base64.getDecoder().decode(b64).toList())
    }
}
