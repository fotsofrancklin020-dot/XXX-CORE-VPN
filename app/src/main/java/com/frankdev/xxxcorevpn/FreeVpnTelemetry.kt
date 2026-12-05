package com.frankdev.xxxcorevpn

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Reports FREE VPN metadata only; never transmits passwords, UUIDs, keys or tokens. */
object FreeVpnTelemetry {
    private const val TAG = "FreeVpnTelemetry"
    private const val BASE_URL = "https://frankdev-xxxcore-server.fotsofrancklin020.workers.dev"
    private const val PREFS = "xxx_core_access"
    private const val PROFILE_ID = "free_profile_id"
    private const val SESSION_ID = "free_session_id"
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "XXXCore-FreeTelemetry").apply { isDaemon = true }
    }
    @Volatile private var heartbeat: ScheduledFuture<*>? = null

    @Synchronized
    fun start(context: Context, outboundJson: String, requestedProfileName: String) {
        stop(context)
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val profileId = prefs.getString(PROFILE_ID, null) ?: UUID.randomUUID().toString().also {
                check(prefs.edit().putString(PROFILE_ID, it).commit())
            }
            val outbound = JSONObject(outboundJson)
            val protocol = outbound.optString("type", "unknown").lowercase()
                .filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(32).ifBlank { "unknown" }
            val host = outbound.optString("server", "").trim()
            val port = outbound.optInt("server_port", 0)
            val serverAddress = if (port in 1..65535) "$host:$port" else host
            val nestedName = outbound.optJSONArray("users")?.optJSONObject(0)?.optString("name").orEmpty()
            val username = sequenceOf(outbound.optString("username"), outbound.optString("user"), nestedName)
                .firstOrNull { it.isNotBlank() }?.take(64).orEmpty()
            val profileName = requestedProfileName.trim().take(80).ifBlank { "Custom Profile" }
            val sessionId = UUID.randomUUID().toString()
            check(prefs.edit().putString(SESSION_ID, sessionId).commit())
            val event = JSONObject()
                .put("event", "connected").put("profile_id", profileId).put("session_id", sessionId)
                .put("profile_name", profileName).put("username", username)
                .put("server_address", serverAddress.take(255)).put("protocol", protocol)
            executor.execute { post(event) }
            heartbeat = executor.scheduleAtFixedRate({ post(event) }, 60, 60, TimeUnit.SECONDS)
        } catch (error: Exception) {
            Log.w(TAG, "FREE telemetry could not be initialized", error)
        }
    }

    @Synchronized
    fun stop(context: Context) {
        heartbeat?.cancel(false)
        heartbeat = null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val profileId = prefs.getString(PROFILE_ID, null)
        val sessionId = prefs.getString(SESSION_ID, null)
        if (!profileId.isNullOrBlank() && !sessionId.isNullOrBlank()) {
            val event = JSONObject().put("event", "disconnected")
                .put("profile_id", profileId).put("session_id", sessionId)
            try { executor.execute { post(event) } }
            catch (error: Exception) { Log.w(TAG, "FREE disconnect telemetry could not be queued", error) }
        }
        prefs.edit().remove(SESSION_ID).apply()
    }

    private fun post(payload: JSONObject) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("$BASE_URL/client/free-vpn-event").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 8000; readTimeout = 8000; doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) Log.w(TAG, "FREE telemetry rejected (HTTP $code)")
        } catch (error: Exception) {
            Log.w(TAG, "FREE telemetry unavailable", error)
        } finally { connection?.disconnect() }
    }
}
