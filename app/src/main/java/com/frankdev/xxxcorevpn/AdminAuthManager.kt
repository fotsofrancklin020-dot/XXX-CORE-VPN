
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

data class AdminRegistrationRequest(
    val id: String,
    val username: String,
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

    // ADMIN LOGIN

    @Synchronized
    fun login(context: Context, adminSecret: String) {
        require(adminSecret.isNotBlank()) {
            "Entrez la clé administrateur."
        }

        val body = JSONObject().apply {
            put("adminSecret", adminSecret)
        }

        val response = request(
            "/admin/login", "POST", body, null
        )

        val token = response.optString("token")

        if (
            response.optString("status") != "authenticated" ||
            response.optString("token_type") != "Bearer" ||
            !token.matches(Regex("[a-f0-9]{64}"))
        ) {
            throw IllegalStateException(
                "Réponse administrateur invalide."
            )
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasPreviousCredential =
            prefs.contains(TOKEN_CIPHER) || prefs.contains(TOKEN_IV)

        // Never overwrite an earlier administrator credential: revoke its
        // server session first, or revoke the newly issued token and abort.
        if (hasPreviousCredential && !logout(context)) {
            revokeIssuedToken(token)
            throw IllegalStateException(
                "Ancienne session administrateur non révoquée. Connexion annulée."
            )
        }

        try {
            saveToken(context, token)
        } catch (storageError: Exception) {
            revokeIssuedToken(token)
            throw IllegalStateException(
                "Session administrateur impossible à enregistrer de façon sécurisée.",
                storageError
            )
        }
    }

    private fun revokeIssuedToken(token: String) {
        try {
            val response = request(
                "/admin/logout",
                "POST",
                JSONObject(),
                token
            )
            check(response.optString("status") == "logged_out") {
                "Révocation de la nouvelle session administrateur non confirmée."
            }
        } catch (error: AdminAuthException) {
            if (error.httpCode != 401 && error.httpCode != 403) throw error
        }
    }

    // VERIFY SESSION

    fun verifySession(context: Context): Boolean {
        val token = loadToken(context) ?: return false

        return try {
            val response = request(
                "/admin/me", "GET", null, token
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

    // CLIENT LIST

    fun getClients(context: Context): List<AdminClient> {
        val response = request(
            "/admin/clients",
            "GET",
            null,
            requireToken(context)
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
                    active = when (val value = item.opt("active")) {
    is Boolean -> value
    is Number -> value.toInt() == 1
    else -> value?.toString() == "1" ||
        value?.toString()?.equals("true", true) == true
},
                    createdAt = item.optLong("created_at")
                )
            )
        }

        return clients
    }

    // CREATE CLIENT

    fun createClient(
        context: Context,
        username: String,
        password: String
    ): AdminClient {
        val cleanUsername = username.trim().lowercase()

        require(cleanUsername.matches(
            Regex("[a-z0-9_.-]{3,32}")
        )) {
            "Identifiant invalide : 3 à 32 caractères, lettres minuscules, chiffres, point, tiret ou underscore."
        }

        require(password.length in 10..128) {
            "Le mot de passe doit contenir entre 10 et 128 caractères."
        }

        val body = JSONObject().apply {
            put("username", cleanUsername)
            put("password", password)
        }

        val response = request(
            "/admin/clients",
            "POST",
            body,
            requireToken(context)
        )

        val client = response.optJSONObject("client")
            ?: throw IllegalStateException(
                "Le serveur n'a pas retourné le compte créé."
            )

        return AdminClient(
            id = client.optString("id"),
            username = client.optString("username"),
            active = client.optBoolean("active", true),
            createdAt = client.optLong("created_at")
        )
    }

    // ENABLE / DISABLE CLIENT

    fun setClientActive(
        context: Context,
        clientId: String,
        active: Boolean
    ) {
        validateId(clientId)

        val body = JSONObject().apply {
            put("active", active)
        }

        request(
            "/admin/clients/$clientId/status",
            "PATCH",
            body,
            requireToken(context)
        )
    }

    // PERMANENT CLIENT DELETE

    fun deleteClient(
        context: Context,
        clientId: String
    ) {
        validateId(clientId)

        request(
            "/admin/clients/$clientId",
            "DELETE",
            null,
            requireToken(context)
        )
    }

    // ONLINE CLIENTS

    fun getOnlineCount(context: Context): Int {
        val response = request(
            "/admin/clients/online",
            "GET",
            null,
            requireToken(context)
        )

        return response.optInt("online_count", 0)
    }

    // REGISTRATION REQUESTS

    fun getRegistrationRequests(
        context: Context
    ): List<AdminRegistrationRequest> {

        val response = request(
            "/admin/registration-requests",
            "GET",
            null,
            requireToken(context)
        )

        val array = response.optJSONArray("requests")
            ?: JSONArray()

        val requests = mutableListOf<AdminRegistrationRequest>()

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue

            requests.add(
                AdminRegistrationRequest(
                    id = item.optString("id"),
                    username = item.optString("username"),
                    createdAt = item.optLong("created_at")
                )
            )
        }

        return requests
    }

    // APPROVE REGISTRATION

    fun approveRegistration(
        context: Context,
        requestId: String
    ) {
        validateId(requestId)

        request(
            "/admin/registration-requests/$requestId/approve",
            "POST",
            JSONObject(),
            requireToken(context)
        )
    }

    // REJECT REGISTRATION

    fun rejectRegistration(
        context: Context,
        requestId: String
    ) {
        validateId(requestId)

        request(
            "/admin/registration-requests/$requestId/reject",
            "POST",
            JSONObject(),
            requireToken(context)
        )
    }

data class AdminChatConversation(
    val id: String,
    val username: String,
    val lastMessage: String,
    val lastMessageAt: Long
)

data class AdminChatMessage(
    val sender: String,
    val body: String,
    val createdAt: Long,
    val isAdmin: Boolean
)

    // XXX-CORE CHAT ADMIN

    fun getChatInbox(context: Context): List<AdminChatConversation> {
        val response = request("/admin/chat/inbox", "GET", null, requireToken(context))
        val array = response.optJSONArray("conversations") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            AdminChatConversation(
                id = item.optString("conversation_id"),
                username = item.optString("username", "Utilisateur"),
                lastMessage = item.optString("last_message"),
                lastMessageAt = item.optLong("last_message_at")
            )
        }
    }

    fun getChatMessages(context: Context, conversationId: String): List<AdminChatMessage> {
        validateId(conversationId)
        val encoded = java.net.URLEncoder.encode(conversationId, "UTF-8")
        val response = request(
            "/admin/chat/messages?conversation_id=$encoded",
            "GET",
            null,
            requireToken(context)
        )
        val array = response.optJSONArray("messages") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            AdminChatMessage(
                sender = item.optString("sender_username"),
                body = item.optString("body"),
                createdAt = item.optLong("created_at"),
                isAdmin = item.optString("sender_role") == "admin"
            )
        }
    }

    fun sendChatMessage(context: Context, conversationId: String, message: String) {
        validateId(conversationId)
        val cleanMessage = message.trim()
        require(cleanMessage.isNotEmpty() && cleanMessage.length <= 4000) {
            "Le message doit contenir entre 1 et 4000 caractères."
        }
        val body = JSONObject().put("conversation_id", conversationId).put("message", cleanMessage)
        request("/admin/chat/messages", "POST", body, requireToken(context))
    }

    // UUID VALIDATION

    private fun validateId(id: String) {
        require(id.matches(
            Regex(
                "[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-" +
                    "[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-" +
                    "[a-fA-F0-9]{12}"
            )
        )) {
            "Identifiant client invalide."
        }
    }

    // ADMIN LOGOUT

    @Synchronized
    fun logout(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val token = try {
            loadToken(context)
        } catch (_: Exception) {
            return false
        }

        if (token == null) {
            // Do not silently erase a partial/corrupt credential: the server
            // session may still exist and cannot be revoked without its token.
            return !prefs.contains(TOKEN_CIPHER) && !prefs.contains(TOKEN_IV)
        }

        return try {
            val response = request(
                "/admin/logout",
                "POST",
                JSONObject(),
                token
            )
            if (response.optString("status") == "logged_out") {
                clearToken(context)
                true
            } else {
                false
            }
        } catch (error: AdminAuthException) {
            if (error.httpCode == 401 || error.httpCode == 403) {
                // Server confirms this credential is no longer authorized.
                clearToken(context)
                true
            } else {
                // Preserve the encrypted token so the administrator can retry.
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun requireToken(context: Context): String {
        return loadToken(context)
            ?: throw IllegalStateException(
                "Session administrateur absente."
            )
    }

    // HTTP REQUEST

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
                "Accept", "application/json"
            )

            // Configure every header before opening the request body stream:
            // outputStream may connect the socket immediately.
            if (!token.isNullOrBlank()) {
                connection.setRequestProperty(
                    "Authorization", "Bearer $token"
                )
            }

            if (body != null) {
                connection.setRequestProperty(
                    "Content-Type", "application/json"
                )
                connection.doOutput = true

                connection.outputStream.use { output ->
                    output.write(
                        body.toString().toByteArray(Charsets.UTF_8)
                    )
                }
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
                    statusCode, message
                )
            }

            return response

        } finally {
            connection.disconnect()
        }
    }

    // ENCRYPTED TOKEN STORAGE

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
                    encrypted, Base64.NO_WRAP
                )
            )
            .putString(
                TOKEN_IV,
                Base64.encodeToString(
                    cipher.iv, Base64.NO_WRAP
                )
            )
            .commit()
            .also { committed ->
                check(committed) { "Impossible d'enregistrer la session administrateur de façon sécurisée." }
            }
    }

    private fun loadToken(context: Context): String? {
        val prefs = context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )

        val encryptedText = prefs.getString(TOKEN_CIPHER, null)
        val ivText = prefs.getString(TOKEN_IV, null)
        if (encryptedText == null && ivText == null) return null

        require(!encryptedText.isNullOrBlank() && !ivText.isNullOrBlank()) {
            "Jeton administrateur incomplet : conservation pour diagnostic sécurisé."
        }

        val encrypted = Base64.decode(encryptedText, Base64.NO_WRAP)
        val iv = Base64.decode(ivText, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(128, iv)
        )
        val token = String(cipher.doFinal(encrypted), Charsets.UTF_8)
        require(token.matches(Regex("[a-f0-9]{64}"))) {
            "Jeton administrateur illisible : conservation pour diagnostic sécurisé."
        }
        return token
    }

    private fun clearToken(context: Context) {
        val cleared = context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        ).edit()
            .remove(TOKEN_CIPHER)
            .remove(TOKEN_IV)
            .commit()

        check(cleared) {
            "Impossible de confirmer la suppression du jeton administrateur."
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(
            "AndroidKeyStore"
        )

        keyStore.load(null)

        val existing = keyStore.getKey(
            KEY_ALIAS, null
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
