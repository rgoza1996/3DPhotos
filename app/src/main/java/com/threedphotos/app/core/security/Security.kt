package com.threedphotos.app.core.security
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import java.util.Base64

private val Context.secretsStore by preferencesDataStore(name = "threedphotos_secrets")

interface AeadProvider {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray
}

class KeystoreAeadProvider(private val context: Context) : AeadProvider {
    companion object {
        const val KEYSET_NAME = "threedphotos_aead_keyset"
        const val KEYSET_PREF_FILE_NAME = "threedphotos_secure_keyset_prefs"
        const val MASTER_KEY_URI = "android-keystore://threedphotos_master_key"
    }
    private val aead: Aead by lazy {
        try {
            createAead(context)
        } catch (e: Exception) {
            try {
                clearAndRetry(context)
                createAead(context)
            } catch (e2: Exception) {
                throw KeyStoreException("Keystore fail-closed: " + e2.message, e2)
            }
        }
    }
    private fun createAead(context: Context): Aead {
        AeadConfig.register()
        val manager = AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREF_FILE_NAME)
            .withMasterKeyUri(MASTER_KEY_URI)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .build()
        if (!manager.isUsingKeystore) throw KeyStoreException("Not using keystore")
        val handle = manager.keysetHandle
        // Use Configuration to get primitive; KeyTemplates AES256_GCM is default inside AndroidKeysetManager
        return handle.getPrimitive(Aead::class.java)
    }
    private fun clearAndRetry(context: Context) {
        try {
            context.getSharedPreferences(KEYSET_PREF_FILE_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        } catch (_: Exception) { }
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            ks.deleteEntry("threedphotos_master_key")
        } catch (_: Exception) { }
    }
    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = aead.encrypt(plaintext, associatedData)
    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray = aead.decrypt(ciphertext, associatedData)
}

interface SecretStoreApi {
    fun hasSecretFlow(slot: String): kotlinx.coroutines.flow.Flow<Boolean>
    suspend fun hasSecret(slot: String): Boolean
    suspend fun saveSecret(slot: String, plaintext: String)
    suspend fun readSecret(slot: String): String?
    suspend fun clearSlot(slot: String)
}

open class EncryptedSecretStore(private val context: Context, private val aead: AeadProvider) : SecretStoreApi {
    override fun hasSecretFlow(slot: String) = context.secretsStore.data.map { it[stringPreferencesKey(slot)] != null }
    override suspend fun hasSecret(slot: String): Boolean = context.secretsStore.data.first()[stringPreferencesKey(slot)] != null
    override suspend fun saveSecret(slot: String, plaintext: String) {
        val ct = aead.encrypt(plaintext.toByteArray(Charsets.UTF_8), slot.toByteArray(Charsets.UTF_8))
        context.secretsStore.edit { it[stringPreferencesKey(slot)] = Base64.getEncoder().encodeToString(ct) }
    }
    override suspend fun readSecret(slot: String): String? {
        val b64 = context.secretsStore.data.first()[stringPreferencesKey(slot)] ?: return null
        val ct = Base64.getDecoder().decode(b64)
        return String(aead.decrypt(ct, slot.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
    }
    override suspend fun clearSlot(slot: String) {
        context.secretsStore.edit { it.remove(stringPreferencesKey(slot)) }
    }
}

class KeyStoreException(msg: String, cause: Throwable? = null) : Exception(msg, cause)

// For JVM unit tests: in-memory AEAD
class JvmAesGcmAead : AeadProvider {
    private val key = javax.crypto.spec.SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val iv = ByteArray(12)
        java.security.SecureRandom().nextBytes(iv)
        val gcmSpec = javax.crypto.spec.GCMParameterSpec(128, iv)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key, gcmSpec)
        if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
        val ct = cipher.doFinal(plaintext)
        return iv + ct
    }
    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
        require(ciphertext.size > 12) { "ciphertext too short" }
        val iv = ciphertext.copyOfRange(0, 12)
        val ct = ciphertext.copyOfRange(12, ciphertext.size)
        val gcmSpec = javax.crypto.spec.GCMParameterSpec(128, iv)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key, gcmSpec)
        if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
        return cipher.doFinal(ct)
    }
}
