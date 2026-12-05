package com.frankdev.xxxcorevpn

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM storage for credentials and proxy configuration.
 * Encryption keys remain inside Android Keystore and are not included in backups.
 */
object SecurePreferenceStore {
    private const val PREFS_NAME = "xxx_core_sensitive_secure"
    private const val KEY_ALIAS = "xxx_core_sensitive_aes"
    private const val IV_LENGTH = 12
    private const val TAG = "SecurePreferenceStore"

    fun putString(context: Context, key: String, value: String?) {
        if (value == null) {
            remove(context, key)
            return
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val payload = ByteArray(cipher.iv.size + encrypted.size)
        System.arraycopy(cipher.iv, 0, payload, 0, cipher.iv.size)
        System.arraycopy(encrypted, 0, payload, cipher.iv.size, encrypted.size)

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key, Base64.encodeToString(payload, Base64.NO_WRAP))
            .commit()
            .also { committed ->
                check(committed) { "Impossible d'enregistrer la préférence sécurisée." }
            }
    }

    /**
     * Encrypts every value before writing, then commits the whole preference
     * set in one SharedPreferences transaction.
     */
    fun putStrings(context: Context, values: Map<String, String?>) {
        val encryptedValues = values.mapValues { (_, value) ->
            value?.let {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
                val encrypted = cipher.doFinal(it.toByteArray(Charsets.UTF_8))
                ByteArray(cipher.iv.size + encrypted.size).also { payload ->
                    System.arraycopy(cipher.iv, 0, payload, 0, cipher.iv.size)
                    System.arraycopy(encrypted, 0, payload, cipher.iv.size, encrypted.size)
                }.let { payload -> Base64.encodeToString(payload, Base64.NO_WRAP) }
            }
        }

        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        encryptedValues.forEach { (key, value) ->
            if (value == null) editor.remove(key) else editor.putString(key, value)
        }
        check(editor.commit()) {
            "Impossible d'enregistrer la configuration sécurisée complète."
        }
    }

    fun getString(context: Context, key: String, defaultValue: String? = null): String? {
        val encoded = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(key, null) ?: return defaultValue

        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            require(payload.size > IV_LENGTH) { "Données chiffrées invalides" }
            val iv = payload.copyOfRange(0, IV_LENGTH)
            val ciphertext = payload.copyOfRange(IV_LENGTH, payload.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(128, iv)
            )
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (error: Exception) {
            // Preserve encrypted data when the key is temporarily unavailable or
            // the payload is damaged. Never silently destroy recoverable material.
            Log.w(TAG, "Unable to decrypt protected preference: $key", error)
            defaultValue
        }
    }

    fun remove(context: Context, key: String) {
        val removed = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(key)
            .commit()
        check(removed) { "Impossible de supprimer la préférence sécurisée." }
    }

    /**
     * Moves legacy plaintext values to encrypted storage before deleting
     * their old SharedPreferences entries.
     */
    fun migrate(
        context: Context,
        legacyPreferences: SharedPreferences,
        keys: Set<String>
    ) {
        val editor = legacyPreferences.edit()
        var changed = false

        keys.forEach { key ->
            if (legacyPreferences.contains(key)) {
                val value = legacyPreferences.getString(key, null)
                if (value != null) {
                    putString(context, key, value)
                    check(getString(context, key, null) == value) {
                        "Migration sécurisée non vérifiée pour la préférence : $key"
                    }
                }
                editor.remove(key)
                changed = true
            }
        }

        // Remove plaintext only after every encrypted copy has been persisted
        // synchronously and successfully read back.
        if (changed) {
            check(editor.commit()) {
                "Impossible de terminer la migration des préférences sécurisées."
            }
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)

        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setKeySize(256)
            .build()

        generator.init(spec)
        return generator.generateKey()
    }
}
