package com.frankdev.xxxcorevpn

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ClientAuthAccount(
    val username: String,
    val planName: String,
    val subscriptionExpiresAt: Long,
    val quotaBytes: Long,
    val sessionExpiresAt: Long
)

class ClientAuthException(
    val httpCode: Int,
    override val message: String
) : Exception(message)

object ClientAuthManager {

    private const val BASE_URL =
        "https://frankdev-xxxcore-server.fotsofrancklin020.workers.dev"

    private const val PREFS_NAME = "xxx_core_auth_secure"
    private const val TOKEN_CIPHER = "token_ciphertext"
    private const val TOKEN_IV = "token_iv"
    private const val KEY_ALIAS = "xxx_core_client_auth_aes"

    private const val CONNECT_TIMEOUT = 15000
    private const val READ_TIMEOUT = 15000

    fun login(
        context: Context,
        username: String,
        password: String
    ): ClientAuthAccount {
        val cleanUsername = username.trim().lowercase()

        require(cleanUsername.matches(Regex("[a-z0-9_.-]{3,32}"))) {
            "Nom d'utilisateur invalide."
        }
        require(password.isNotEmpty() && password.length <= 128) {
            "Mot de passe invalide."
        }

        val body = JSONObject().apply {
            put("username", cleanUsername)
            put("password", password)
        }

        val response = request("/client/login", body, null)
        val token = response.optString("token")
        if (response.optString("status") != "authenticated" ||
            response.optString("role") != "client" ||
            response.optString("token_type") != "Bearer" ||
            !token.matches(Regex("[0-9a-f]{64}"))
        ) {
            throw IllegalStateException("Réponse d'authentification invalide.")
        }

        val client = response.optJSONObject("client")
            ?: throw IllegalStateException("Réponse client incomplète.")
        val subscription = response.optJSONObject("subscription")
            ?: throw IllegalStateException("Abonnement client absent.")
        val expiresAt = response.optLong("expires_at", 0L)
        val subscriptionExpiresAt = subscription.optLong("expires_at", 0L)
        val now = System.currentTimeMillis() / 1000L
        require(client.optString("username").isNotBlank() &&
            subscription.optString("plan_name").isNotBlank() &&
            expiresAt > now && subscriptionExpiresAt > now
        ) { "Compte, session ou abonnement invalide." }

        saveToken(context, token)

        return ClientAuthAccount(
            username = client.getString("username"),
            planName = subscription.getString("plan_name"),
            subscriptionExpiresAt = subscriptionExpiresAt,
            quotaBytes = subscription.optLong("quota_bytes"),
            sessionExpiresAt = expiresAt
        )
    }

    fun verifySession(context: Context): ClientAuthAccount? {
        val token = loadToken(context) ?: return null

        val response = try {
            request("/client/me", JSONObject(), token)
        } catch (error: ClientAuthException) {
            if (error.httpCode == 401 || error.httpCode == 403) {
                clearToken(context)
            }
            throw error
        }

        try {
            require(response.optString("status") == "authenticated" &&
                response.optString("role") == "client") {
                "Session client non authentifiée."
            }
            val client = response.optJSONObject("client")
                ?: throw IllegalStateException("Réponse client incomplète.")
            val subscription = response.optJSONObject("subscription")
                ?: throw IllegalStateException("Abonnement client absent.")
            val session = response.optJSONObject("session")
                ?: throw IllegalStateException("Session serveur absente.")
            val expiresAt = session.optLong("expires_at", 0L)
            val subscriptionExpiresAt = subscription.optLong("expires_at", 0L)
            val now = System.currentTimeMillis() / 1000L
            require(client.optString("username").isNotBlank() &&
                subscription.optString("plan_name").isNotBlank() &&
                expiresAt > now && subscriptionExpiresAt > now) {
                "Compte, session ou abonnement invalide."
            }

            return ClientAuthAccount(
                username = client.getString("username"),
                planName = subscription.getString("plan_name"),
                subscriptionExpiresAt = subscriptionExpiresAt,
                quotaBytes = subscription.optLong("quota_bytes"),
                sessionExpiresAt = expiresAt
            )
        } catch (error: Exception) {
            clearToken(context)
            throw ClientAuthException(403, "Réponse de session invalide ou accès refusé.")
        }
    }

    fun hasStoredToken(context: Context): Boolean {
        return loadToken(context) != null
    }

    /**
     * Always clears local credentials. A failed remote revocation is reported
     * to the caller, but never prevents a local logout.
     */
    fun logout(context: Context): Boolean {
        val token = loadToken(context)
        if (token == null) {
            clearToken(context)
            return true
        }

        return try {
            val response = request("/client/logout", JSONObject(), token)
            response.optString("status") == "logged_out" ||
                response.optString("error").contains("already", true)
        } catch (error: ClientAuthException) {
            error.httpCode == 401 || error.httpCode == 403
        } catch (_: Exception) {
            false
        } finally {
            clearToken(context)
        }
    }

    private fun request(
        path: String,
        body: JSONObject,
        token: String?
    ): JSONObject {
        val connection = (URL(BASE_URL + path).openConnection()
            as HttpURLConnection)

        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT
            connection.readTimeout = READ_TIMEOUT
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json")

            if (!token.isNullOrBlank()) {
                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $token"
                )
            }

            connection.doOutput = true
            connection.outputStream.use { output ->
                output.write(body.toString().toByteArray(Charsets.UTF_8))
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val responseText = stream?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()

            val response = try {
                if (responseText.isBlank()) JSONObject()
                else JSONObject(responseText)
            } catch (_: Exception) {
                JSONObject()
            }

            if (statusCode !in 200..299) {
                val message = response.optString("error")
                    .ifBlank {
                        response.optString("message")
                    }
                    .ifBlank {
                        "Erreur du serveur ($statusCode)."
                    }

                throw ClientAuthException(statusCode, message)
            }

            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun saveToken(context: Context, token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())

        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(
                TOKEN_CIPHER,
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
            )
            .putString(
                TOKEN_IV,
                Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            )
            .apply()
    }

    private fun loadToken(context: Context): String? {
        val prefs = context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )

        val encryptedText = prefs.getString(TOKEN_CIPHER, null)
            ?: return null
        val ivText = prefs.getString(TOKEN_IV, null)
            ?: return null

        return try {
            val encrypted = Base64.decode(encryptedText, Base64.NO_WRAP)
            val iv = Base64.decode(ivText, Base64.NO_WRAP)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(128, iv)
            )

            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (_: Exception) {
            clearToken(context)
            null
        }
    }

    private fun clearToken(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)

        val existingKey = keyStore.getKey(KEY_ALIAS, null)
        if (existingKey is SecretKey) {
            return existingKey
        }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or
                KeyProperties.PURPOSE_DECRYPT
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
