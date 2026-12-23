package com.pdfixer.app.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the optional BYOK API key with an AES-256-GCM key held in the
 * Android Keystore. Only the IV and ciphertext are kept in SharedPreferences.
 * The key material never leaves the Keystore, and this class never logs it.
 */
class SecureKeyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun saveApiKey(apiKey: String) = saveSlot(TEXT_SLOT, apiKey)

    @Synchronized
    fun loadApiKey(): String? = loadSlot(TEXT_SLOT)

    @Synchronized
    fun hasApiKey(): Boolean = loadApiKey()?.isNotBlank() == true

    @Synchronized
    fun clearApiKey() = clearSlot(TEXT_SLOT)

    /** Separate key for the photo description provider, which may be a different API. */
    @Synchronized
    fun saveVisionKey(apiKey: String) = saveSlot(VISION_SLOT, apiKey)

    @Synchronized
    fun loadVisionKey(): String? = loadSlot(VISION_SLOT)

    @Synchronized
    fun hasVisionKey(): Boolean = loadVisionKey()?.isNotBlank() == true

    @Synchronized
    fun clearVisionKey() = clearSlot(VISION_SLOT)

    private fun saveSlot(slot: String, apiKey: String) {
        val trimmed = apiKey.trim()
        require(trimmed.isNotEmpty()) { "API key is empty" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey(slot))
        val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        prefs.edit()
            .putString(prefKey(slot, KEY_IV), Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(prefKey(slot, KEY_CIPHERTEXT), Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .commit()
    }

    private fun loadSlot(slot: String): String? {
        return try {
            val ivText = prefs.getString(prefKey(slot, KEY_IV), null) ?: return null
            val cipherText = prefs.getString(prefKey(slot, KEY_CIPHERTEXT), null) ?: return null
            val iv = Base64.decode(ivText, Base64.NO_WRAP)
            val ciphertext = Base64.decode(cipherText, Base64.NO_WRAP)
            val secretKey = existingSecretKey(slot) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    private fun clearSlot(slot: String) {
        prefs.edit()
            .remove(prefKey(slot, KEY_IV))
            .remove(prefKey(slot, KEY_CIPHERTEXT))
            .commit()
    }

    // The first slot keeps the original prefs names and alias, so existing keys stay valid.
    private fun prefKey(slot: String, name: String): String = if (slot == TEXT_SLOT) name else "${slot}_$name"

    private fun aliasFor(slot: String): String = if (slot == TEXT_SLOT) KEY_ALIAS else "${KEY_ALIAS}_$slot"

    private fun existingSecretKey(slot: String): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return (keyStore.getEntry(aliasFor(slot), null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun getOrCreateSecretKey(slot: String): SecretKey {
        existingSecretKey(slot)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                aliasFor(slot),
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val TEXT_SLOT = "text"
        private const val VISION_SLOT = "vision"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "pdfixer_ai_api_key_v1"
        private const val PREFS_NAME = "pdfixer_secure_keys"
        private const val KEY_IV = "iv"
        private const val KEY_CIPHERTEXT = "ciphertext"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
