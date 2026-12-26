package com.frankdev.xxxcorevpn

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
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

data class ZivpnServer(
    val id: String,
    val provider: String,
    val host: String,
    val port: Int,
    val portRange: String,
    val password: String,
    val expiresAt: Long,
    val countryCode: String = "UN",
    val countryName: String = "Pays non défini",
    val displayName: String = "",
    val accessLevel: String = "FREE"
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
    private const val PENDING_TOKEN_CIPHER = "pending_logout_ciphertext"
    private const val PENDING_TOKEN_IV = "pending_logout_iv"
    private const val PENDING_LOGOUT_WORK = "xxx_core_pending_logout"
    private const val KEY_ALIAS = "xxx_core_client_auth_aes"

    private const val CONNECT_TIMEOUT = 15000
    private const val READ_TIMEOUT = 15000

    fun login(
        context: Context,
        username: String,
        password: String
    ): ClientAuthAccount {
        if (!retryPendingLogout(context)) {
            throw ClientAuthException(409, "Une ancienne session attend sa révocation. Réessaie dès que la connexion Internet est stable.")
        }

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

        try {
            saveToken(context, token)
        } catch (storageError: Exception) {
            // The server has issued a live session, but this device cannot
            // persist its credential. Queue revocation so the server session
            // is not silently orphaned and blocks the next login.
            val pendingSaved = try {
                savePendingLogout(context, token)
            } catch (_: Exception) {
                false
            }
            val revoked = if (pendingSaved) {
                revokePendingLogout(context)
            } else {
                // Even if local storage is unavailable, make a best-effort
                // direct revocation with the token still held in memory.
                try {
                    val logoutResponse = request("/client/logout", JSONObject(), token)
                    logoutResponse.optString("status") == "logged_out"
                } catch (error: ClientAuthException) {
                    error.httpCode == 401 || error.httpCode == 403
                } catch (_: Exception) {
                    false
                }
            }
            if (pendingSaved && !revoked) {
                schedulePendingLogoutRetry(context)
            }
            throw IllegalStateException(
                "Session non enregistrée sur cet appareil. Recommence la connexion.",
                storageError
            )
        }

        return ClientAuthAccount(
            username = client.getString("username"),
            planName = subscription.getString("plan_name"),
            subscriptionExpiresAt = subscriptionExpiresAt,
            quotaBytes = subscription.optLong("quota_bytes"),
            sessionExpiresAt = expiresAt
        )
    }

    fun reportZivpnTraffic(context: Context, serverId: String, deviceId: String, sessionId: String, uploadBytes: Long, downloadBytes: Long) {
        if (serverId.isBlank() || uploadBytes < 0L || downloadBytes < 0L) return
        val token = try { loadToken(context) } catch (_: Exception) { null }
        val body = JSONObject().apply {
            put("server_id", serverId)
            put("device_id", deviceId)
            put("session_id", sessionId)
            put("upload_bytes", uploadBytes)
            put("download_bytes", downloadBytes)
        }
        try { request("/client/zivpn/traffic", body, token) } catch (_: Exception) { }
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
        } catch (_: Exception) {
            // A malformed 2xx response is a server/protocol failure, not proof
            // that the credential was revoked. Preserve it for a safe retry.
            throw ClientAuthException(502, "Réponse de session invalide. Réessaie ultérieurement.")
        }
    }

    fun fetchAppDisplaySettings(): Pair<String, String> {
        val connection = (URL(BASE_URL + "/client/app-settings").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT
            connection.readTimeout = READ_TIMEOUT
            connection.setRequestProperty("Accept", "application/json")
            val statusCode = connection.responseCode
            if (statusCode !in 200..299) throw ClientAuthException(statusCode, "Version de l'application indisponible.")
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            return Pair(response.optString("app_name", "XXX-CORE VPN"), response.optString("app_version", "1.0.0"))
        } finally { connection.disconnect() }
    }

    fun fetchZivpnServers(context: Context): List<ZivpnServer> {
        val connection = (URL(BASE_URL + "/public/zivpn/servers").openConnection() as HttpURLConnection)
        val response = try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT
            connection.readTimeout = READ_TIMEOUT
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
            if (code !in 200..299) throw ClientAuthException(code, json.optString("error", "Catalogue ZIVPN indisponible."))
            json
        } finally { connection.disconnect() }
        require(response.optString("status") == "ok") { "Réponse du catalogue ZIVPN invalide." }
        val rows = response.optJSONArray("servers") ?: throw IllegalStateException("Catalogue ZIVPN absent.")
        return (0 until rows.length()).map { index ->
            val item = rows.getJSONObject(index)
            ZivpnServer(
                id = item.getString("id"), provider = item.getString("provider"),
                host = "", port = 0,
                portRange = "", password = "", expiresAt = item.getLong("expires_at"),
                countryCode = item.optString("country_code", "UN"),
                countryName = item.optString("country_name", "Pays non défini"),
                displayName = item.optString("display_name", item.optString("provider")),
                accessLevel = item.optString("access_level", "FREE")
            ).also { server ->
                require(server.id.isNotBlank() && server.provider.isNotBlank() &&
                    server.accessLevel in setOf("FREE", "PREMIUM") && server.expiresAt > 0L) {
                    "Entrée serveur ZIVPN invalide."
                }
            }
        }
    }

    fun fetchZivpnConnection(context: Context, serverId: String): ZivpnServer {
        val token = loadToken(context)
        val response = request("/public/zivpn/connect", JSONObject().put("server_id", serverId), token)
        require(response.optString("status") == "ok") { "Réponse de connexion ZIVPN invalide." }
        val item = response.optJSONObject("server") ?: throw IllegalStateException("Configuration ZIVPN absente.")
        return ZivpnServer(
            id = item.getString("id"), provider = item.getString("provider"),
            host = item.getString("host"), port = item.getInt("port"),
            portRange = item.optString("port_range", item.getInt("port").toString()),
            password = item.getString("password"), expiresAt = item.getLong("expires_at"),
            countryCode = item.optString("country_code", "UN"),
            countryName = item.optString("country_name", "Pays non défini"),
            displayName = item.optString("display_name", item.optString("provider")),
            accessLevel = item.optString("access_level", "FREE")
        ).also { server ->
            require(server.password.isNotBlank() && server.host.isNotBlank() &&
                server.port in 1..65535 && server.portRange.isNotBlank()) {
                "Configuration du serveur ZIVPN invalide."
            }
        }
    }

    fun hasStoredToken(context: Context): Boolean {
        return loadToken(context) != null
    }

    /**
     * Clears the active local credential immediately, while keeping a separately
     * encrypted copy only until the server confirms revocation.
     */
    @Synchronized
    fun logout(context: Context): Boolean {
        val token = try {
            loadToken(context)
        } catch (_: Exception) {
            // Keep damaged credentials on disk: deleting them would make
            // remote revocation impossible to retry safely.
            return false
        }

        if (token == null) {
            if (hasActiveTokenMaterial(context)) return false
            return !hasPendingLogout(context) || retryPendingLogout(context)
        }

        // Do not erase the active token unless its encrypted revocation copy
        // has been synchronously persisted and verified.
        val pendingSaved = try {
            savePendingLogout(context, token)
        } catch (_: Exception) {
            false
        }
        if (!pendingSaved) return false
        clearToken(context)

        val revoked = revokePendingLogout(context)
        if (!revoked) schedulePendingLogoutRetry(context)
        return revoked
    }

    /** Retries a queued server revocation. False means it must remain queued. */
    @Synchronized
    fun retryPendingLogout(context: Context): Boolean {
        if (!hasPendingLogout(context)) return true
        val revoked = revokePendingLogout(context)
        if (!revoked) schedulePendingLogoutRetry(context)
        return revoked
    }

    private fun revokePendingLogout(context: Context): Boolean {
        return try {
            val token = loadPendingLogout(context)
                ?: return !hasPendingLogout(context)
            val response = request("/client/logout", JSONObject(), token)
            val done = response.optString("status") == "logged_out"
            if (done) clearPendingLogout(context)
            done
        } catch (error: ClientAuthException) {
            if (error.httpCode == 401 || error.httpCode == 403) {
                // The server rejected this credential as invalid or expired.
                clearPendingLogout(context)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            // Missing/corrupt encrypted queue data must remain pending.
            false
        }
    }

    private fun schedulePendingLogoutRetry(context: Context) {
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val work = OneTimeWorkRequestBuilder<PendingLogoutWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                PENDING_LOGOUT_WORK,
                ExistingWorkPolicy.KEEP,
                work
            )
        } catch (_: Exception) {
            // The encrypted queue remains on disk and LoginActivity retries it
            // on the next launch; a WorkManager error must not crash logout.
        }
    }

    internal fun hasPendingLogout(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.contains(PENDING_TOKEN_CIPHER) ||
            prefs.contains(PENDING_TOKEN_IV)
    }

    private fun hasActiveTokenMaterial(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.contains(TOKEN_CIPHER) || prefs.contains(TOKEN_IV)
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
            .commit()
            .also { committed ->
                check(committed) { "Impossible d'enregistrer la session client de façon sécurisée." }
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
            "Jeton client incomplet : conservation pour diagnostic sécurisé."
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
        require(token.matches(Regex("[0-9a-f]{64}"))) {
            "Jeton client illisible : conservation pour diagnostic sécurisé."
        }
        return token
    }

    private fun savePendingLogout(context: Context, token: String): Boolean {
        require(token.matches(Regex("[0-9a-f]{64}"))) {
            "Jeton de révocation invalide."
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encryptedText = Base64.encodeToString(
            cipher.doFinal(token.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP
        )
        val ivText = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        val committed = prefs.edit()
            .putString(PENDING_TOKEN_CIPHER, encryptedText)
            .putString(PENDING_TOKEN_IV, ivText)
            .commit()

        return committed &&
            prefs.getString(PENDING_TOKEN_CIPHER, null) == encryptedText &&
            prefs.getString(PENDING_TOKEN_IV, null) == ivText
    }

    private fun loadPendingLogout(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encryptedText = prefs.getString(PENDING_TOKEN_CIPHER, null)
        val ivText = prefs.getString(PENDING_TOKEN_IV, null)
        if (encryptedText == null && ivText == null) return null
        require(!encryptedText.isNullOrBlank() && !ivText.isNullOrBlank()) {
            "Jeton de révocation incomplet : nouvelle tentative nécessaire."
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP))
        )
        val token = String(
            cipher.doFinal(Base64.decode(encryptedText, Base64.NO_WRAP)),
            Charsets.UTF_8
        )
        require(token.matches(Regex("[0-9a-f]{64}"))) {
            "Jeton de révocation illisible : conservation de la file d'attente."
        }
        return token
    }

    private fun clearPendingLogout(context: Context) {
        val cleared = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(PENDING_TOKEN_CIPHER)
            .remove(PENDING_TOKEN_IV)
            .commit()
        check(cleared) { "Impossible de confirmer la suppression du jeton de révocation." }
    }

    private fun clearToken(context: Context) {
        val cleared = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(TOKEN_CIPHER)
            .remove(TOKEN_IV)
            .commit()
        check(cleared) { "Impossible de supprimer la session client locale." }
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
