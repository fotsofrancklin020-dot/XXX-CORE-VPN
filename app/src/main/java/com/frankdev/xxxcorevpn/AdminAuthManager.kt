
package com.frankdev.xxxcorevpn

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AdminClient(
    val id: String,
    val username: String,
    val active: Boolean,
    val createdAt: Long
)

object AdminAuthManager {

    private const val BASE_URL =
        "https://frankdev-xxxcore-server.fotsofrancklin020.workers.dev"

    private const val PREFS_NAME = "xxx_core_admin_secure"
    private const val TOKEN_CIPHER = "admin_token_cipher"
    private const val TOKEN_IV = "admin_token_iv"
    private const val KEY_ALIAS = "xxx_core_admin_auth_aes"

    private const val CONNECT_TIMEOUT = 15000
    private const val READ_TIMEOUT = 15000

    // ==============================
    // ADMIN LOGIN
    // ==============================

    fun login(context: Context, adminSecret: String) {
        require(adminSecret.isNotBlank()) {
            "Entrez la clé administrateur."
        }

        val body = JSONObject().apply {
            put("adminSecret", adminSecret)
        }

        val response = request(
            path = "/admin/login",
            method = "POST",
            body = body,
            token = null
        )

        val token = response.optString("token")
        val tokenType = response.optString("token_type")

        if (
            response.optString("status") != "authenticated" ||
            tokenType != "Bearer" ||
            !token.matches(Regex("[a-f0-9]{64}"))
        ) {
            throw IllegalStateException(
                "Réponse administrateur invalide."
            )
        }

        saveToken(context, token)
    }

    // ==============================
    // VERIFY ADMIN SESSION
    // ==============================

    fun verifySession(context: Context): Boolean {
        val token = loadToken(context) ?: return false

        return try {
            val response = request(
                path = "/admin/me",
                method = "GET",
                body = null,
                token = token
            )

            response.optString("status") == "authenticated" &&
                response.optString("role") == "admin"
        } catch (error: AdminAuthException) {
            if (error.httpCode == 401 || error.httpCode == 403) {
                clearToken(context)
            }
            throw error
        }
    }

    fun hasStoredToken(context: Context): Boolean {
        return loadToken(context) != null
    }

    // ==============================
    // CLIENT LIST
    // ==============================

    fun getClients(context: Context): List<AdminClient> {
        val token = loadToken(context)
            ?: throw IllegalStateException(
                "Session administrateur absente."
            )

        val response = request(
            path = "/admin/clients",
            method = "GET",
            body = null,
            token = token
        )

        val array = response.optJSONArray("clients")
            ?: JSONArray()

        val clients = mutableListOf<AdminClient>()

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue

            clients.add(
                AdminClient(
                    id = item.optString("id"),
                    username = item.optString("username"),
                    active = item.optInt("active") == 1,
                    createdAt = item.optLong("created_at")
                )
            )
        }

        return clients
    }

    // ==============================
    // ONLINE CLIENTS
    // ==============================

    fun getOnlineCount(context: Context): Int {
        val token = loadToken(context)
            ?: throw IllegalStateException(
                "Session administrateur absente."
            )

        val response = request(
            path = "/admin/clients/online",
            method = "GET",
            body = null,
            token = token
        )

        return response.optInt("online_count", 0)
    }

    // ==============================
    // ADMIN LOGOUT
    // ==============================

    fun logout(context: Context) {
        val token = loadToken(context)

        if (token == null) {
            clearToken(context)
            return
        }

        try {
            request(
                path = "/admin/logout",
                method = "POST",
                body = JSONObject(),
                token = token
            )
        } finally {
            clearToken(context)
        }
    }

    // ==============================
    // HTTP REQUEST
    // ==============================

    private fun request(
        path: String,
        method: String,
        body: JSONObject?,
        token: String?
    ): JSONObject {

        val connection =
            URL(BASE_URL + path).openConnection()
                as HttpURLConnection

        try {
            connection.requestMethod = method
            connection.connectTimeout = CONNECT_TIMEOUT
            connection.readTimeout = READ_TIMEOUT

            connection.setRequestProperty(
                "Accept",
                "application/json"
            )

            if (body != null) {
                connection.setRequestProperty(
                    "Content-Type",
                    "application/json"
                )
                connection.doOutput = true

                connection.outputStream.use { output ->
                    output.write(
                        body.toString().toByteArray(Charsets.UTF_8)
                    )
                }
            }

            if (!token.isNullOrBlank()) {
                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $token"
                )
            }

            val statusCode = connection.responseCode

            val stream = if (statusCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val responseText = stream
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()

            val response = try {
                if (responseText.isBlank()) {
                    JSONObject()
                } else {
                    JSONObject(responseText)
                }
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

                throw AdminAuthException(
                    statusCode,
                    message
                )
            }

            return response

        } finally {
            connection.disconnect()
        }
    }

    // ==============================
    // ENCRYPTED TOKEN STORAGE
    // ==============================

    private fun saveToken(
        context: Context,
        token: String
    ) {
        val cipher = Cipher.getInstance(
            "AES/GCM/NoPadding"
        )

        cipher.init(
            Cipher.ENCRYPT_MODE,
            getOrCreateSecretKey()
        )

        val encrypted = cipher.doFinal(
            token.toByteArray(Charsets.UTF_8)
        )

        context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        ).edit()
            .putString(
                TOKEN_CIPHER,
                Base64.encodeToString(
                    encrypted,
                    Base64.NO_WRAP
                )
            )
            .putString(
                TOKEN_IV,
                Base64.encodeToString(
                    cipher.iv,
                    Base64.NO_WRAP
                )
            )
            .apply()
    }

    private fun loadToken(
        context: Context
    ): String? {

        val prefs = context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )

        val encryptedText =
            prefs.getString(TOKEN_CIPHER, null)
                ?: return null

        val ivText =
            prefs.getString(TOKEN_IV, null)
                ?: return null

        return try {
            val encrypted = Base64.decode(
                encryptedText,
                Base64.NO_WRAP
            )

            val iv = Base64.decode(
                ivText,
                Base64.NO_WRAP
            )

            val cipher = Cipher.getInstance(
                "AES/GCM/NoPadding"
            )

            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(128, iv)
            )

            String(
                cipher.doFinal(encrypted),
                Charsets.UTF_8
            )

        } catch (_: Exception) {
            clearToken(context)
            null
        }
    }

    private fun clearToken(context: Context) {
        context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        ).edit()
            .remove(TOKEN_CIPHER)
            .remove(TOKEN_IV)
            .apply()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(
            "AndroidKeyStore"
        )

        keyStore.load(null)

        val existing = keyStore.getKey(
            KEY_ALIAS,
            null
        ) as? SecretKey

        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )

        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(
                    KeyProperties.BLOCK_MODE_GCM
                )
                .setEncryptionPaddings(
                    KeyProperties.ENCRYPTION_PADDING_NONE
                )
                .setRandomizedEncryptionRequired(true)
                .build()
        )

        return generator.generateKey()
    }
}

class AdminAuthException(
    val httpCode: Int,
    override val message: String
) : Exception(message)
