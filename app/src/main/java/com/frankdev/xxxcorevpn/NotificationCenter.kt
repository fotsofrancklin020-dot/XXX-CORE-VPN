package com.frankdev.xxxcorevpn

import android.app.AlertDialog
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.content.Context
import android.util.Log
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local history of VPN session events. Only non-secret connection metadata is stored. */
object NotificationCenter {
    private const val TAG = "NotificationCenter"
    private const val PREFS_NAME = "xxx_core_app_notifications"
    private const val EVENTS_KEY = "events"
    private const val MAX_EVENTS = 50

    data class SessionDetails(
        val accessMode: String,
        val profileName: String,
        val protocol: String,
        val serverAddress: String,
        val username: String
    )

    fun createSessionDetails(
        outboundJson: String,
        requestedProfileName: String,
        isFree: Boolean,
        accessModeOverride: String? = null
    ): SessionDetails {
        return try {
            val outbound = JSONObject(outboundJson)
            val host = outbound.optString("server", "").trim()
            val port = outbound.optInt("server_port", 0)
            val serverAddress = when {
                host.isBlank() -> ""
                port in 1..65535 -> "$host:$port"
                else -> host
            }
            val nestedUsername = outbound.optJSONArray("users")
                ?.optJSONObject(0)?.optString("name").orEmpty()
            val username = sequenceOf(
                outbound.optString("username", ""),
                outbound.optString("user", ""),
                nestedUsername
            ).firstOrNull { it.isNotBlank() }?.take(64).orEmpty()

            SessionDetails(
                accessMode = accessModeOverride ?: if (isFree) "FREE" else "PAID",
                profileName = requestedProfileName.trim().take(80).ifBlank { "Custom Profile" },
                protocol = outbound.optString("type", "unknown")
                    .trim().uppercase(Locale.ROOT).take(32).ifBlank { "UNKNOWN" },
                serverAddress = serverAddress.take(255),
                username = username
            )
        } catch (error: Exception) {
            Log.w(TAG, "Unable to parse safe VPN session metadata", error)
            SessionDetails(
                accessMode = if (isFree) "FREE" else "PAID",
                profileName = requestedProfileName.trim().take(80).ifBlank { "Custom Profile" },
                protocol = "UNKNOWN",
                serverAddress = "",
                username = ""
            )
        }
    }

    fun record(context: Context, connected: Boolean, details: SessionDetails) {
        try {
            val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = JSONArray(preferences.getString(EVENTS_KEY, "[]") ?: "[]")
            val updated = JSONArray()
            updated.put(
                JSONObject()
                    .put("event", if (connected) "CONNECTED" else "DISCONNECTED")
                    .put("access_mode", details.accessMode)
                    .put("profile_name", details.profileName)
                    .put("protocol", details.protocol)
                    .put("server_address", details.serverAddress)
                    .put("username", details.username)
                    .put("timestamp", System.currentTimeMillis())
            )
            for (index in 0 until minOf(existing.length(), MAX_EVENTS - 1)) {
                existing.optJSONObject(index)?.let { updated.put(it) }
            }
            check(preferences.edit().putString(EVENTS_KEY, updated.toString()).commit()) {
                "Unable to persist VPN notification history"
            }
        } catch (error: Exception) {
            Log.w(TAG, "Unable to record VPN notification", error)
        }
    }

    fun show(context: Context) {
        val events = try {
            JSONArray(
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(EVENTS_KEY, "[]") ?: "[]"
            )
        } catch (error: Exception) {
            Log.w(TAG, "Unable to read VPN notification history", error)
            JSONArray()
        }

        val content = StringBuilder()
        if (events.length() == 0) {
            content.append("Aucune notification pour le moment.")
        } else {
            val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
            for (index in 0 until events.length()) {
                val event = events.optJSONObject(index) ?: continue
                val timestamp = event.optLong("timestamp", 0L)
                content.append(event.optString("event", "EVENT"))
                    .append(" · ").append(event.optString("access_mode", ""))
                    .append('\n')
                    .append("Profil : ").append(event.optString("profile_name", "—"))
                    .append('\n')
                    .append("Protocole : ").append(event.optString("protocol", "—"))
                    .append('\n')
                val server = event.optString("server_address", "")
                if (server.isNotBlank()) content.append("Serveur : ").append(server).append('\n')
                val username = event.optString("username", "")
                if (username.isNotBlank()) content.append("Utilisateur : ").append(username).append('\n')
                if (timestamp > 0L) {
                    content.append("Date : ").append(dateFormat.format(Date(timestamp))).append('\n')
                }
                content.append('\n')
            }
        }

        val message = TextView(context).apply {
            text = content.toString()
            textSize = 13f
            setTextColor(Color.rgb(225, 222, 242))
            setLineSpacing(3f, 1.08f)
            setPadding(18, 16, 18, 16)
            setTextIsSelectable(true)
            background = GradientDrawable().apply {
                cornerRadius = 18f
                setColor(Color.rgb(23, 21, 43))
                setStroke(1, Color.rgb(65, 53, 105))
            }
        }
        val presenceDot = TextView(context).apply {
            text = "●"; textSize = 18f; setTextColor(Color.rgb(0, 230, 118))
            alpha = 0f; setPadding(14, 12, 8, 12)
        }
        val presenceText = TextView(context).apply {
            text = "Présence XXX-CORE Chat : vérification…"
            textSize = 13f; setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(4, 12, 12, 12)
        }
        val titleView = TextView(context).apply {
            text = "NOTIFICATIONS · XXX-CORE VPN"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(245, 242, 255))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 18, 24, 14)
            setBackgroundColor(Color.rgb(12, 10, 29))
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 8, 16, 12)
            setBackgroundColor(Color.rgb(12, 10, 29))
        }
        val presenceRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 16f
                setColor(Color.rgb(29, 26, 54))
                setStroke(1, Color.rgb(70, 58, 115))
            }
            addView(presenceDot); addView(presenceText)
        }
        val historyTitle = TextView(context).apply {
            text = "HISTORIQUE DES SESSIONS"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.1f
            setTextColor(Color.rgb(0, 210, 255))
            setPadding(4, 18, 4, 10)
        }
        panel.addView(presenceRow)
        panel.addView(historyTitle)
        val scroll = ScrollView(context).apply {
            addView(
                message,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (context.resources.displayMetrics.density * 340).toInt()))
        val dialog = AlertDialog.Builder(context)
            .setCustomTitle(titleView)
            .setView(panel)
            .setPositiveButton("FERMER", null)
            .setNeutralButton("EFFACER") { _, _ ->
                AlertDialog.Builder(context)
                    .setTitle("EFFACER L'HISTORIQUE ?")
                    .setMessage("Les notifications locales de connexion et déconnexion seront supprimées.")
                    .setNegativeButton("ANNULER", null)
                    .setPositiveButton("EFFACER") { _, _ ->
                        val cleared = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().remove(EVENTS_KEY).commit()
                        ToastMessage.show(context, if (cleared) "Historique effacé" else "Impossible d'effacer l'historique")
                    }
                    .show()
            }
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = 22f
                setColor(Color.rgb(12, 10, 29))
                setStroke(1, Color.rgb(75, 58, 125))
            })
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Color.rgb(0, 210, 255))
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(Color.rgb(190, 120, 255))
        }
        dialog.show()
        loadChatPresence(context, dialog, presenceDot, presenceText)
    }

    private fun loadChatPresence(context: Context, dialog: AlertDialog, dot: TextView, label: TextView) {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val handler = Handler(Looper.getMainLooper())
        var pulse: ValueAnimator? = null
        val refresh = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return
                executor.execute {
                    try {
                        val presence = if (ChatAuthManager.hasSession(context)) ChatAuthManager.presence(context) else null
                        handler.post {
                            if (!dialog.isShowing) return@post
                            pulse?.cancel()
                            if (presence == null) {
                                dot.alpha = 0f
                                label.text = "XXX-CORE Chat : connecte-toi pour voir les présences."
                            } else {
                                label.text = "XXX-CORE Chat · ${presence.onlineCount} en ligne"
                                if (presence.onlineCount > 0) {
                                    pulse = ValueAnimator.ofFloat(0.25f, 1f).apply {
                                        duration = 1300L
                                        repeatCount = ValueAnimator.INFINITE
                                        repeatMode = ValueAnimator.REVERSE
                                        interpolator = LinearInterpolator()
                                        addUpdateListener { dot.alpha = it.animatedValue as Float }
                                        start()
                                    }
                                } else {
                                    dot.alpha = 0f
                                }
                            }
                        }
                    } catch (_: Exception) {
                        handler.post {
                            if (dialog.isShowing) { pulse?.cancel(); dot.alpha = 0f; label.text = "XXX-CORE Chat : présence indisponible." }
                        }
                    }
                }
                handler.postDelayed(this, 30_000L)
            }
        }
        dialog.setOnDismissListener { handler.removeCallbacks(refresh); pulse?.cancel(); executor.shutdownNow() }
        refresh.run()
    }
    private object ToastMessage {
        fun show(context: Context, message: String) {
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
