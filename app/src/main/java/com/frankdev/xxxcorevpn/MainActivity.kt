
package com.frankdev.xxxcorevpn

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.frankdev.xxxcorevpn.engine.XxxXrayConfigBuilder
import org.json.JSONObject

class MainActivity : Activity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(AppLanguage.wrap(newBase)) }

    private val vpnRequestCode = 1001
    private val configRequestCode = 1002
    private val exportRequestCode = 1003

    private var pendingExportContent: String? = null
    private var vpnButton: Button? = null
    private var vpnEngineActive = false
    private var vpnStartRequested = false
    private var currentUploadRate = 0L
    private var currentDownloadRate = 0L
    private var vpnTrafficDetected = false

    // JOURNAUX DU MOTEUR XXX-CORE
    private lateinit var engineLogView: TextView
    private val engineLogLines = mutableListOf<String>()
    private val pendingEngineLogLines = mutableListOf<String>()
    private val logFlushHandler = Handler(Looper.getMainLooper())
    private var logFlushScheduled = false
    private var lastConnectionButtonVisualState = -1
    private var engineLogReceiverRegistered = false

    private lateinit var uploadTrafficView: TextView
    private lateinit var downloadTrafficView: TextView
    private lateinit var totalTrafficView: TextView
    private lateinit var trafficRateView: TextView
    private lateinit var uploadRateView: TextView
    private lateinit var downloadRateView: TextView
    private lateinit var protocolView: TextView
    private lateinit var serverCardView: TextView

    private val engineLogReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                FrankVpnService.ACTION_VPN_STATE -> {
                    val connected = intent.getBooleanExtra(FrankVpnService.EXTRA_VPN_CONNECTED, false)
                    val connecting = intent.getBooleanExtra(FrankVpnService.EXTRA_VPN_CONNECTING, false)
                    val protocol = intent.getStringExtra(FrankVpnService.EXTRA_PROTOCOL_NAME).orEmpty()
                    runOnUiThread {
                        if (::protocolView.isInitialized) {
                            protocolView.text = when {
                                connected -> "Protocole actif : $protocol"
                                connecting && protocol.isNotBlank() -> "Protocole détecté : $protocol · connexion..."
                                else -> "Protocole : aucun"
                            }
                        }
                        vpnEngineActive = connected
                        if (!connected) {
                            vpnTrafficDetected = false
                            currentUploadRate = 0L
                            currentDownloadRate = 0L
                        } else {
                            vpnTrafficDetected = false
                        }
                        refreshServerCard()
                        vpnStartRequested = connecting
                        if (::status.isInitialized) {
                            status.text = when {
                                connected -> "VPN CONNECTÉ · trafic bidirectionnel confirmé"
                                connecting -> "CONNEXION · initialisation du moteur"
                                else -> "PRÊT À CONNECTER"
                            }
                        }
                        updateConnectionButton()
                    }
                }
                FrankVpnService.ACTION_ENGINE_LOG -> {
                    val level = intent.getIntExtra(FrankVpnService.EXTRA_LOG_LEVEL, -1)
                    val message = intent.getStringExtra(FrankVpnService.EXTRA_LOG_MESSAGE) ?: return
                    appendEngineLog(level, message)
                }
                FrankVpnService.ACTION_TRAFFIC_STATS -> {
                    updateTrafficStats(
                        intent.getLongExtra(FrankVpnService.EXTRA_UPLOAD_TOTAL, 0L),
                        intent.getLongExtra(FrankVpnService.EXTRA_DOWNLOAD_TOTAL, 0L),
                        intent.getLongExtra(FrankVpnService.EXTRA_UPLOAD_RATE, 0L),
                        intent.getLongExtra(FrankVpnService.EXTRA_DOWNLOAD_RATE, 0L),
                        intent.getBooleanExtra(FrankVpnService.EXTRA_TRAFFIC_AVAILABLE, false),
                        intent.getBooleanExtra(FrankVpnService.EXTRA_VPN_ACTIVE, false)
                    )
                }
            }
        }
    }

    private fun formatTrafficBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return String.format(java.util.Locale.US, "%.2f %s", value, units[unit])
    }

    private fun updateTrafficStats(
        upload: Long, download: Long, uploadRate: Long, downloadRate: Long,
        available: Boolean, active: Boolean
    ) {
        runOnUiThread {
            if (!::uploadTrafficView.isInitialized) return@runOnUiThread
            uploadTrafficView.text = "Envoyées : ${formatTrafficBytes(upload)}"
            downloadTrafficView.text = "Reçues : ${formatTrafficBytes(download)}"
            totalTrafficView.text = "Total consommé : ${formatTrafficBytes(upload + download)}"
            currentUploadRate = uploadRate
            currentDownloadRate = downloadRate
            if (active && uploadRate + downloadRate > 0L) vpnTrafficDetected = true
            if (!active) vpnTrafficDetected = false
            if (::status.isInitialized) {
                status.text = when {
                    !active -> "PRÊT À CONNECTER"
                    vpnTrafficDetected -> "CONNECTÉ · trafic VPN détecté"
                    else -> "CONNEXION EN COURS · en attente du trafic"
                }
            }
            uploadRateView.text = "↑ Envoi : ${formatTrafficBytes(uploadRate)}/s"
            downloadRateView.text = "↓ Réception : ${formatTrafficBytes(downloadRate)}/s"
            trafficRateView.text = when {
                !available -> "Statistiques de débit indisponibles"
                active && uploadRate + downloadRate > 0L -> "Trafic VPN en cours"
                active -> "Service actif · en attente de trafic"
                else -> "VPN déconnecté"
            }
            updateConnectionButton()
        }
    }

    // CLIENT AUTHENTICATION
    private var isAuthenticated = false

    private lateinit var authUsernameInput: EditText
    private lateinit var authPasswordInput: EditText
    private lateinit var accountStatus: TextView
    private lateinit var status: TextView

    private var shouldRefreshTheme = false

    private fun refreshServerCard() {
        if (!::serverCardView.isInitialized) return

        val prefs = getPreferences(MODE_PRIVATE)
        val outboundText = SecurePreferenceStore.getString(this, "imported_vmess_outbound", null)
        val configName = SecurePreferenceStore.getString(this, "imported_vmess_name", "").orEmpty()

        if (outboundText.isNullOrBlank()) {
            serverCardView.text = "SERVEUR\nAucun serveur sélectionné\nImporte une configuration pour commencer."
            serverCardView.alpha = 0.82f
            return
        }

        try {
            val outbound = JSONObject(outboundText)
            val type = outbound.optString("type", "unknown").lowercase()
            val protocol = when (type) {
                "vmess" -> "VMess"
                "vless" -> "VLESS"
                "shadowsocks" -> "Shadowsocks"
                "trojan" -> "Trojan"
                "socks" -> "SOCKS"
                "http" -> "HTTP"
                "wireguard" -> "WireGuard"
                "ssh" -> "SSH"
                "hysteria", "hysteria2" -> "Hysteria"
                "tuic" -> "TUIC"
                else -> type.uppercase()
            }
            val host = outbound.optString("server", "Serveur inconnu")
            val port = outbound.optInt("server_port", 0)
            val name = configName.ifBlank { "$host:$port" }
            val flag = prefs.getString("custom_server_flag", "").orEmpty()
            val state = when {
                !vpnEngineActive && !vpnStartRequested -> "PRÊT À CONNECTER"
                vpnTrafficDetected -> "CONNECTÉ"
                else -> "CONNEXION EN COURS"
            }

            serverCardView.text =
                "SERVEUR\n${if (flag.isNotBlank()) "$flag  " else ""}$name\n$protocol  ·  $host:$port\nÉTAT : $state"
            serverCardView.alpha = 1f
        } catch (_: Exception) {
            serverCardView.text = "SERVEUR\nConfiguration enregistrée mais illisible."
            serverCardView.alpha = 0.82f
        }
    }

    private fun updateConnectionButton() {
        val button = vpnButton ?: return
        val realTraffic = vpnEngineActive && vpnTrafficDetected
        val canStop = vpnEngineActive || vpnStartRequested
        val visualState = when {
            realTraffic -> 2
            canStop -> 1
            else -> 0
        }
        if (visualState == lastConnectionButtonVisualState) return
        lastConnectionButtonVisualState = visualState

        button.text = when (visualState) {
            2 -> "CONNECTED"
            1 -> "RECONNECTION"
            else -> "CONNECTION"
        }
        button.contentDescription = if (canStop) {
            "Moteur VPN démarré ou en cours de démarrage. Appuyer pour arrêter."
        } else {
            "VPN déconnecté. Appuyer pour se connecter."
        }
        button.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(
                when (visualState) {
                    2 -> android.graphics.Color.rgb(15, 145, 105)
                    1 -> android.graphics.Color.rgb(145, 75, 175)
                    else -> android.graphics.Color.rgb(0, 115, 190)
                }
            )
            setStroke((3 * resources.displayMetrics.density).toInt(), android.graphics.Color.rgb(190, 105, 255))
        }
    }


    private fun showTweakDialog() {
        val prefs = getPreferences(MODE_PRIVATE)
        val raw = SecurePreferenceStore.getString(this, "imported_vmess_outbound", null)
        if (raw.isNullOrBlank()) {
            Toast.makeText(this, "Importe d'abord une configuration.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val outbound = JSONObject(raw)
            val protocol = outbound.optString("type", "").lowercase()
            val tls = outbound.optJSONObject("tls")
            val supportsTls = tls?.optBoolean("enabled", false) == true
            val supportsMultiplex = protocol in setOf("vmess", "vless", "trojan", "hysteria", "hysteria2", "tuic")
            val labels = mutableListOf<String>()
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(22, 8, 22, 4)
            }
            content.addView(TextView(this).apply {
                text = "Sélection multiple · Source : configuration importée localement. Les options cochées seront appliquées ensemble."
                textSize = 13f
                setTextColor(android.graphics.Color.LTGRAY)
                setPadding(0, 0, 0, 12)
            })

            var insecureCheck: CheckBox? = null
            var sniCheck: CheckBox? = null
            var multiplexCheck: CheckBox? = null
            var sniInput: EditText? = null

            if (supportsTls) {
                insecureCheck = CheckBox(this).apply {
                    text = "TLS · Autoriser les certificats non vérifiés"
                    isChecked = tls?.optBoolean("insecure", false) == true
                }
                sniCheck = CheckBox(this).apply { text = "TLS · Utiliser un SNI personnalisé" }
                sniInput = EditText(this).apply {
                    hint = "Nom SNI (ex. example.com)"
                    setSingleLine(true)
                    setText(tls?.optString("server_name", "").orEmpty())
                    textSize = 14f
                    visibility = View.GONE
                }
                sniCheck?.setOnCheckedChangeListener { _, checked ->
                    sniInput?.visibility = if (checked) View.VISIBLE else View.GONE
                }
                content.addView(insecureCheck)
                content.addView(sniCheck)
                content.addView(sniInput)
            }
            if (supportsMultiplex) {
                multiplexCheck = CheckBox(this).apply {
                    text = "Activer Multiplex"
                    isChecked = outbound.optJSONObject("multiplex")?.optBoolean("enabled", false) == true
                }
                content.addView(multiplexCheck)
            }
            if (!supportsTls && !supportsMultiplex) {
                AlertDialog.Builder(this)
                    .setTitle("TWEAKS DISPONIBLES")
                    .setMessage("La configuration ${protocol.uppercase()} ne contient aucun réglage TWEAK indépendant compatible. Aucun réglage fictif ne sera proposé.")
                    .setPositiveButton("FERMER", null)
                    .show()
                return
            }

            AlertDialog.Builder(this)
                .setTitle("TWEAKS DISPONIBLES")
                .setView(content)
                .setNegativeButton("ANNULER", null)
                .setPositiveButton("APPLIQUER") { _, _ ->
                    try {
                        val updated = JSONObject(raw)
                        val updatedTls = updated.optJSONObject("tls")
                        if (insecureCheck != null && updatedTls != null) {
                            if (insecureCheck!!.isChecked) updatedTls.put("insecure", true)
                            else updatedTls.remove("insecure")
                        }
                        if (sniCheck?.isChecked == true && updatedTls != null) {
                            val sni = sniInput?.text?.toString()?.trim().orEmpty()
                            if (sni.isBlank() || sni.any { it.isWhitespace() }) {
                                Toast.makeText(this, "SNI invalide.", Toast.LENGTH_LONG).show()
                                return@setPositiveButton
                            }
                            updatedTls.put("server_name", sni)
                        }
                        if (multiplexCheck != null) {
                            if (multiplexCheck!!.isChecked) updated.put("multiplex", JSONObject().put("enabled", true))
                            else updated.remove("multiplex")
                        }
                        val selected = listOfNotNull(
                            if (insecureCheck?.isChecked == true) "tls_insecure" else null,
                            if (sniCheck?.isChecked == true) "custom_sni" else null,
                            if (multiplexCheck?.isChecked == true) "multiplex" else null
                        )
                        SecurePreferenceStore.putString(this, "imported_vmess_outbound", updated.toString())
                        prefs.edit().putString("xxxcore_selected_tweaks", selected.joinToString(",")).apply()
                        refreshServerCard()
                        Toast.makeText(this, "TWEAKS enregistrés ensemble · effet à la prochaine connexion", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this, e.message ?: "Impossible d'appliquer les tweaks.", Toast.LENGTH_LONG).show()
                    }
                }
                .show()
        } catch (_: Exception) {
            Toast.makeText(this, "Configuration illisible.", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * UDP Custom account profile editor. Password stays in encrypted preferences.
     * No HTTP payload, TLS or SNI fields: upstream UDP Custom is a UDP relay service.
     */
    private fun showUdpCustomEditor() {
        val density = resources.displayMetrics.density
        val savedServer = SecurePreferenceStore.getString(this, "udp_server", "").orEmpty()
        val savedPorts = SecurePreferenceStore.getString(this, "udp_ports", SecurePreferenceStore.getString(this, "udp_port_range", "1-65535")).orEmpty()
        val initialServerHostPort = when {
            savedServer.isBlank() -> ""
            savedServer.startsWith("[") && savedServer.contains("]:") -> savedServer
            savedServer.count { it == ':' } > 1 -> "[$savedServer]:$savedPorts"
            savedServer.contains(":") -> savedServer
            else -> "$savedServer:$savedPorts"
        }
        fun field(label: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT): EditText =
            EditText(this).apply {
                hint = label
                setSingleLine(true)
                setText(value)
                inputType = type
                textSize = 14f
                setTextColor(android.graphics.Color.WHITE)
                setHintTextColor(android.graphics.Color.GRAY)
                setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
                setBackgroundColor(android.graphics.Color.rgb(28, 22, 40))
            }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (8 * density).toInt(), (20 * density).toInt(), (8 * density).toInt())
            setBackgroundColor(android.graphics.Color.rgb(11, 10, 17))
        }
        fun add(view: EditText) {
            val params = LinearLayout.LayoutParams(-1, -2)
            params.bottomMargin = (10 * density).toInt()
            content.addView(view, params)
        }
        val serverHostPort = field(
            "Server host:port · ex. 173.214.164.104:1-65535",
            initialServerHostPort
        )
        val username = field("Nom d'utilisateur", SecurePreferenceStore.getString(this, "udp_username", "").orEmpty())
        val password = field(
            "Mot de passe",
            SecurePreferenceStore.getString(this, "udp_password", "").orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        add(serverHostPort)
        add(username)
        add(password)

        val dialog = AlertDialog.Builder(this)
            .setTitle("UDP CUSTOM · FRANKDEV CORE")
            .setMessage("Serveur au format host:port, liste ou plage, puis identifiants. Aucun champ Payload, TLS ou SNI.")
            .setView(ScrollView(this).apply { setBackgroundColor(android.graphics.Color.rgb(11, 10, 17)); addView(content) })
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("ENREGISTRER", null)
            .create()

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(android.R.color.black)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(android.graphics.Color.rgb(190, 120, 255))
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(android.graphics.Color.LTGRAY)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val endpoint = com.frankdev.xxxcorevpn.engine.XxxUdpCustomConfig.fromServerHostPort(
                        serverHostPort.text.toString()
                    )
                    val config = com.frankdev.xxxcorevpn.engine.XxxUdpCustomConfig(
                        serverHost = endpoint.host,
                        serverPorts = endpoint.ports,
                        username = username.text.toString(),
                        password = password.text.toString()
                    ).validate()

                    SecurePreferenceStore.putStrings(this, mapOf(
                        "udp_server" to config.serverHost,
                        "udp_ports" to config.serverPorts,
                        "udp_username" to config.username,
                        "udp_password" to config.password
                    ))
                    getPreferences(MODE_PRIVATE).edit()
                        .putString("custom_setup_protocol", "UDP CUSTOM")
                        .putString("custom_setup_variant", "UDP Custom")
                        .apply()
                    dialog.dismiss()
                    Toast.makeText(this, "Profil UDP Custom enregistré de façon chiffrée.", Toast.LENGTH_LONG).show()
                } catch (error: Exception) {
                    Toast.makeText(this, error.message ?: "Configuration UDP Custom invalide.", Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun showVmessEditor(variant: String) {
        val density = resources.displayMetrics.density
        val existingRaw = SecurePreferenceStore.getString(this, "imported_vmess_outbound", null)
        val existing = try {
            if (existingRaw.isNullOrBlank()) JSONObject() else JSONObject(existingRaw)
        } catch (_: Exception) {
            JSONObject()
        }
        val existingTransport = existing.optJSONObject("transport") ?: JSONObject()
        val existingTls = existing.optJSONObject("tls") ?: JSONObject()
        val transportType = when (variant) {
            "TCP / RAW" -> "tcp"
            "WebSocket (WS · sans TLS)", "WebSocket sécurisé (WSS · TLS)" -> "ws"
            "HTTP (legacy)" -> "http"
            "gRPC" -> "grpc"
            "HTTP Upgrade" -> "httpupgrade"
            else -> throw IllegalArgumentException("Transport VMess non pris en charge.")
        }
        fun field(hintText: String, value: String, inputType: Int = InputType.TYPE_CLASS_TEXT): EditText =
            EditText(this).apply {
                hint = hintText
                setSingleLine(true)
                setText(value)
                this.inputType = inputType
                textSize = 14f
            }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (8 * density).toInt(), (20 * density).toInt(), (8 * density).toInt())
        }
        fun addField(view: EditText) { content.addView(view, LinearLayout.LayoutParams(-1, -2)) }
        val server = field("Adresse IP / nom d’hôte", existing.optString("server"))
        val port = field("Port (1–65535)", if (existing.has("server_port")) existing.optInt("server_port").toString() else "", InputType.TYPE_CLASS_NUMBER)
        val uuid = field("UUID", existing.optString("uuid"))
        val alterId = field("Alter ID", existing.optInt("alter_id", 0).toString(), InputType.TYPE_CLASS_NUMBER)
        val security = field("Chiffrement : auto, none, aes-128-gcm…", existing.optString("security", "auto"))
        val hostValue = when (transportType) {
            "http" -> existingTransport.optJSONArray("host")?.optString(0).orEmpty()
                .ifBlank { existingTransport.optString("host") }
            else -> existingTransport.optJSONObject("headers")?.optString("Host").orEmpty()
        }
        val host = field("Host / domaine (facultatif)", hostValue)
        val path = field("Path (ex. /websocket)", existingTransport.optString("path", "/"))
        val serviceName = field("gRPC service name", existingTransport.optString("service_name"))
        val tlsEnabled = CheckBox(this).apply {
            text = "Activer TLS"
            isChecked = when (variant) {
                "WebSocket (WS · sans TLS)" -> false
                "WebSocket sécurisé (WSS · TLS)" -> true
                else -> existingTls.optBoolean("enabled", variant == "TCP / RAW" && false)
            }
        }
        val sni = field("SNI (server name)", existingTls.optString("server_name"))
        val alpn = field("ALPN séparés par des virgules", existingTls.optJSONArray("alpn")?.let { array ->
            (0 until array.length()).joinToString(",") { array.optString(it) }
        }.orEmpty())
        content.addView(TextView(this).apply {
            text = "CONFIGURATION VMESS · $variant"
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.rgb(175, 140, 255))
            setPadding(0, 0, 0, (8 * density).toInt())
        })
        addField(server); addField(port); addField(uuid); addField(alterId); addField(security)
        if (transportType != "tcp") { addField(host); addField(path) }
        if (transportType == "grpc") addField(serviceName)
        content.addView(tlsEnabled)
        addField(sni); addField(alpn)
        val dialog = AlertDialog.Builder(this)
            .setTitle("XXX-CORE · PARAMÈTRES VMESS")
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("ENREGISTRER", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val serverValue = server.text.toString().trim()
                    val portValue = port.text.toString().trim().toIntOrNull()
                    val uuidValue = uuid.text.toString().trim()
                    val alterValue = alterId.text.toString().trim().toIntOrNull()
                    val securityValue = security.text.toString().trim().ifBlank { "auto" }
                    require(serverValue.isNotBlank() && !serverValue.any { it.isWhitespace() }) { "Adresse serveur invalide." }
                    require(portValue != null && portValue in 1..65535) { "Le port doit être compris entre 1 et 65535." }
                    require(uuidValue.matches(Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"))) { "UUID invalide." }
                    require(alterValue != null && alterValue >= 0) { "Alter ID invalide." }
                    val outbound = JSONObject()
                        .put("type", "vmess")
                        .put("tag", "xxx-vmess")
                        .put("server", serverValue)
                        .put("server_port", portValue)
                        .put("uuid", uuidValue)
                        .put("alter_id", alterValue)
                        .put("security", securityValue)
                    if (transportType != "tcp") {
                        val transport = JSONObject().put("type", transportType)
                        val hostValueNow = host.text.toString().trim()
                        val pathValue = path.text.toString().trim()
                        if (pathValue.isNotBlank()) transport.put("path", pathValue)
                        when (transportType) {
                            "ws", "httpupgrade" -> if (hostValueNow.isNotBlank()) {
                                transport.put("headers", JSONObject().put("Host", hostValueNow))
                            }
                            "http" -> {
                                if (hostValueNow.isNotBlank()) transport.put("host", org.json.JSONArray().put(hostValueNow))
                                transport.put("method", "GET")
                            }
                            "grpc" -> {
                                val service = serviceName.text.toString().trim()
                                if (service.isNotBlank()) transport.put("service_name", service)
                            }
                        }
                        outbound.put("transport", transport)
                    }
                    if (tlsEnabled.isChecked) {
                        val tls = JSONObject().put("enabled", true)
                        val sniValue = sni.text.toString().trim()
                        if (sniValue.isNotBlank()) tls.put("server_name", sniValue)
                        val alpnValues = alpn.text.toString().split(",").map { it.trim() }.filter { it.isNotBlank() }
                        if (alpnValues.isNotEmpty()) tls.put("alpn", org.json.JSONArray(alpnValues))
                        outbound.put("tls", tls)
                    } else {
                        outbound.put("tls", JSONObject().put("enabled", false))
                    }
                    // Vérifie la compatibilité avec le générateur Xray avant de sauvegarder.
                    XxxXrayConfigBuilder.buildVmess(outbound.toString())
                    SecurePreferenceStore.putString(this, "imported_vmess_outbound", outbound.toString())
                    getPreferences(MODE_PRIVATE).edit()
                        .putString("imported_vmess_name", "$serverValue:$portValue")
                        .putString("custom_setup_protocol", "VMESS")
                        .putString("custom_setup_variant", variant)
                        .apply()
                    refreshServerCard()
                    refreshCustomSetupCard()
                    Toast.makeText(this, "Profil VMess enregistré · prêt pour la prochaine connexion", Toast.LENGTH_LONG).show()
                    dialog.dismiss()
                } catch (error: Exception) {
                    Toast.makeText(this, error.message ?: "Paramètres VMess invalides.", Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun showCustomSetupDialog() {
        val prefs = getPreferences(MODE_PRIVATE)
        val density = resources.displayMetrics.density
        data class ProtocolGroup(val title: String, val protocols: List<String>)
        val groups = listOf(
            ProtocolGroup("X-RAY · MOTEUR VMESS INTÉGRÉ", listOf("VMESS")),
            ProtocolGroup("X-RAY · PROCHAINS MOTEURS", listOf("VLESS", "TROJAN", "SHADOWSOCKS", "HYSTERIA2", "TUIC")),
            ProtocolGroup("TUNNELS À INTÉGRER", listOf("OPENVPN", "SSH", "UDP CUSTOM", "UDP REQUEST", "ZIVUDP"))
        )
        fun variantsFor(protocol: String): List<String> = when (protocol) {
            "VMESS" -> listOf("TCP / RAW", "WebSocket (WS · sans TLS)", "WebSocket sécurisé (WSS · TLS)", "HTTP (legacy)", "gRPC", "HTTP Upgrade")
            "VLESS" -> listOf("TCP / RAW", "WebSocket (WS)", "gRPC", "HTTP Upgrade", "XHTTP")
            "TROJAN" -> listOf("TCP / TLS", "WebSocket (WS)", "gRPC", "HTTP Upgrade")
            "SHADOWSOCKS" -> listOf("TCP", "UDP", "TCP + UDP")
            "HYSTERIA2", "TUIC" -> listOf("QUIC / UDP")
            "OPENVPN" -> listOf("UDP", "TCP")
            "SSH" -> listOf("SSH direct", "SSH + WebSocket")
            "UDP CUSTOM" -> listOf("UDP Custom")
            "UDP REQUEST" -> listOf("UDP Request")
            "ZIVUDP" -> listOf("ZIVUDP")
            else -> listOf("Standard")
        }
        fun showVariants(protocol: String) {
            val variants = variantsFor(protocol)
            AlertDialog.Builder(this)
                .setTitle("$protocol · MOYENS DE TRANSPORT")
                .setItems(variants.toTypedArray()) { dialog, which ->
                    val variant = variants[which]
                    if (protocol == "UDP CUSTOM") {
                        prefs.edit().putString("custom_setup_protocol", protocol)
                            .putString("custom_setup_variant", variant).apply()
                        dialog.dismiss()
                        showUdpCustomEditor()
                        return@setItems
                    }
                    if (protocol != "VMESS") {
                        AlertDialog.Builder(this)
                            .setTitle("$protocol · À INTÉGRER")
                            .setMessage("Cette sélection sert de catalogue de référence. Ce protocole n'est pas encore relié au moteur XXX-CORE ; aucune connexion ne sera lancée avec ce choix.")
                            .setPositiveButton("COMPRIS", null)
                            .show()
                        dialog.dismiss()
                        return@setItems
                    }
                    try {
                        showVmessEditor(variant)
                        prefs.edit().putString("custom_setup_protocol", protocol)
                            .putString("custom_setup_variant", variant).apply()
                        dialog.dismiss()
                    } catch (error: Exception) {
                        Toast.makeText(this, error.message ?: "Impossible d’ouvrir les paramètres VMess.", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("RETOUR", null)
                .show()
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * density).toInt(), (8 * density).toInt(), (18 * density).toInt(), (8 * density).toInt())
        }
        panel.addView(TextView(this).apply {
            text = "CHOISIS UN PROTOCOLE, PUIS SON TRANSPORT"
            textSize = 12f
            letterSpacing = 0.08f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.rgb(175, 140, 255))
            setPadding(0, 0, 0, (8 * density).toInt())
        })
        panel.addView(TextView(this).apply {
            text = "Seul VMess est actuellement relié au moteur Xray. Les autres familles sont classées pour les prochaines intégrations."
            textSize = 13f
            setTextColor(android.graphics.Color.LTGRAY)
            setPadding(0, 0, 0, (12 * density).toInt())
        })
        val selectionDialog = AlertDialog.Builder(this)
            .setTitle("XXX-CORE · CUSTOM SETUP")
            .setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton("FERMER", null)
            .create()
        groups.forEach { group ->
            panel.addView(TextView(this).apply {
                text = group.title
                textSize = 11f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(android.graphics.Color.rgb(155, 115, 245))
                setPadding(0, (12 * density).toInt(), 0, (6 * density).toInt())
            })
            group.protocols.forEach { protocol ->
                val selected = prefs.getString("custom_setup_protocol", "") == protocol
                val item = TextView(this).apply {
                    text = (if (selected) "✓   " else "      ") + protocol +
                        if (protocol == "VMESS") "   ·   MOTEUR INTÉGRÉ" else "   ·   EN PRÉPARATION"
                    textSize = 13f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(if (selected) android.graphics.Color.rgb(190, 155, 255) else android.graphics.Color.WHITE)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((14 * density).toInt(), (13 * density).toInt(), (10 * density).toInt(), (13 * density).toInt())
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (selected) android.graphics.Color.rgb(48, 36, 70) else android.graphics.Color.rgb(35, 37, 48))
                        cornerRadius = 14f * density
                        setStroke(density.toInt().coerceAtLeast(1), if (selected) android.graphics.Color.rgb(155, 115, 245) else android.graphics.Color.rgb(65, 67, 82))
                    }
                    setOnClickListener { showVariants(protocol) }
                }
                panel.addView(item, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (6 * density).toInt()
                })
            }
        }
        selectionDialog.show()
    }

    private fun refreshCustomSetupCard() {
        // La carte d'accueil relit les préférences lors de chaque changement de mode.
    }

    private fun showWhatsAppGroupsDialog() {
        val links = arrayOf(
            "https://chat.whatsapp.com/CklD1bALdPN4QztR3jpUqS?s=cl&p=a&iam=2",
            "https://chat.whatsapp.com/H6WfMk5m5PO1tBMuJifWMt?s=cl&p=a&iam=2"
        )
        val names = arrayOf(
            "VPN CAMEROUN MTN, ORANGE, CAMTEL, BY FOTSO FRANCKLIN",
            "XXX-CORE-VPN Community"
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 12, 24, 8)
        }
        names.forEachIndexed { index, name ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(18, 16, 18, 16)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(android.graphics.Color.rgb(25, 38, 42))
                    cornerRadius = 18f
                    setStroke(2, android.graphics.Color.rgb(37, 211, 102))
                }
            }
            val groupTitle = TextView(this).apply {
                text = name
                textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(android.graphics.Color.WHITE)
            }
            val details = TextView(this).apply {
                text = "Communauté XXX-CORE VPN · Invitation WhatsApp"
                textSize = 12f
                setTextColor(android.graphics.Color.LTGRAY)
                setPadding(0, 6, 0, 10)
            }
            val join = Button(this).apply {
                text = "REJOINDRE CE GROUPE"
                setTextColor(android.graphics.Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(android.graphics.Color.rgb(25, 160, 85))
                    cornerRadius = 14f
                }
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(links[index])))
                    } catch (_: Exception) {
                        Toast.makeText(this@MainActivity, "Impossible d'ouvrir WhatsApp", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            card.addView(groupTitle)
            card.addView(details)
            card.addView(join)
            content.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14 })
        }
        AlertDialog.Builder(this)
            .setTitle("REJOIGNEZ NOTRE COMMUNAUTÉ")
            .setView(content)
            .setNegativeButton("FERMER", null)
            .show()
    }
    private var drawerScrollView: ScrollView? = null
    private var drawerScrimView: View? = null
    private var drawerOpen = false

    private fun openNavigationDrawer() {
        val drawer = drawerScrollView ?: return
        val scrim = drawerScrimView ?: return
        drawerOpen = true
        drawer.visibility = View.VISIBLE
        scrim.visibility = View.VISIBLE
        drawer.animate().cancel()
        scrim.animate().cancel()
        drawer.translationX = -drawer.width.toFloat()
        scrim.alpha = 0f
        scrim.animate().alpha(0.52f).setDuration(180L).start()
        drawer.animate().translationX(0f).setDuration(220L).start()
    }

    private fun closeNavigationDrawer() {
        val drawer = drawerScrollView ?: return
        val scrim = drawerScrimView ?: return
        if (!drawerOpen && drawer.visibility != View.VISIBLE) return
        drawerOpen = false
        drawer.animate().cancel()
        scrim.animate().cancel()
        drawer.animate().translationX(-drawer.width.toFloat()).setDuration(180L)
            .withEndAction {
                if (!drawerOpen) drawer.visibility = View.GONE
            }.start()
        scrim.animate().alpha(0f).setDuration(180L)
            .withEndAction {
                if (!drawerOpen) scrim.visibility = View.GONE
            }.start()
    }

    // ENREGISTREMENT DU RECEPTEUR
    override fun onStart() {
        super.onStart()

        val filter = IntentFilter().apply {
            addAction(FrankVpnService.ACTION_ENGINE_LOG)
            addAction(FrankVpnService.ACTION_VPN_STATE)
            addAction(FrankVpnService.ACTION_TRAFFIC_STATS)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                engineLogReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(engineLogReceiver, filter)
        }

        engineLogReceiverRegistered = true
    }

    override fun onStop() {
        if (engineLogReceiverRegistered) {
            unregisterReceiver(engineLogReceiver)
            engineLogReceiverRegistered = false
        }

        super.onStop()
    }


    private fun currentTimeLabel(): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

    private fun networkTypeLabel(type: Int): String = when (type) {
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        TelephonyManager.NETWORK_TYPE_IDEN -> "2G"
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        TelephonyManager.NETWORK_TYPE_EHRPD,
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_LTE -> "4G/LTE"
        20 -> "5G"
        else -> "Type non disponible"
    }

    private fun buildDeviceNetworkHeader(): String {
        val manufacturer = Build.MANUFACTURER.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
        }
        val model = Build.MODEL
        val device = Build.DEVICE
        val appVersion = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "Inconnue"
        } catch (_: Exception) {
            "Inconnue"
        }
        val lines = mutableListOf(
            "[${currentTimeLabel()}] Running on $manufacturer $model ($device) Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}",
            "Version : $appVersion Frankdev Build"
        )

        val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork
        val capabilities = if (network != null) connectivity.getNetworkCapabilities(network) else null
        val internetAvailable = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

        when {
            capabilities == null -> lines.add("Réseau : hors ligne ou indisponible")
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                lines.add("Réseau : Wi-Fi connecté · Internet ${if (internetAvailable) "disponible" else "non confirmé"}")
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                var typeLabel = "Type non disponible"
                try {
                    val telephony = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                    val dataType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        val dataSubId = SubscriptionManager.getDefaultDataSubscriptionId()
                        if (dataSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                            telephony.createForSubscriptionId(dataSubId).dataNetworkType
                        } else telephony.dataNetworkType
                    } else telephony.networkType
                    typeLabel = networkTypeLabel(dataType)
                } catch (_: Exception) { }
                lines.add("Réseau : données mobiles $typeLabel · Internet ${if (internetAvailable) "disponible" else "non confirmé"}")
            }
            else -> lines.add("Réseau : autre connexion · Internet ${if (internetAvailable) "disponible" else "non confirmé"}")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val manager = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                val activeDataId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    SubscriptionManager.getDefaultDataSubscriptionId()
                } else SubscriptionManager.INVALID_SUBSCRIPTION_ID
                val subscriptions = manager.activeSubscriptionInfoList.orEmpty()
                if (subscriptions.isEmpty()) {
                    lines.add("SIM : aucune carte détectée")
                } else {
                    subscriptions.take(2).forEach { sim ->
                        val carrier = sim.carrierName?.toString()?.takeIf { it.isNotBlank() }
                            ?: sim.displayName?.toString()?.takeIf { it.isNotBlank() }
                            ?: "Opérateur indisponible"
                        val slot = if (sim.simSlotIndex >= 0) "SIM ${sim.simSlotIndex + 1}" else "SIM"
                        val dataMark = if (sim.subscriptionId == activeDataId) " · données mobiles" else ""
                        lines.add("$slot : $carrier$dataMark")
                    }
                }
            } catch (_: SecurityException) {
                lines.add("SIM : informations protégées par Android")
            } catch (_: Exception) {
                lines.add("SIM : informations indisponibles")
            }
        } else {
            lines.add("SIM : autorisation Téléphone non accordée")
        }

        return lines.joinToString("\n")
    }

    private fun refreshDeviceLogHeader() {
        if (!::engineLogView.isInitialized) return
        val header = buildDeviceNetworkHeader()
        if (engineLogLines.isEmpty()) engineLogLines.add(header)
        else engineLogLines[0] = header
        engineLogView.text = engineLogLines.joinToString("\n")
    }

    private fun requestSimPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                this,
                "Autorise l'accès Téléphone pour afficher les opérateurs et les cartes SIM. Le VPN reste utilisable sans cette autorisation.",
                Toast.LENGTH_LONG
            ).show()
            requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 1101)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1101) refreshDeviceLogHeader()
    }

    // Regroupe les événements rapprochés pour éviter de reconstruire le journal
    // complet à chaque ligne émise par le moteur.
    private val engineLogFlushTask = Runnable {
        logFlushScheduled = false
        if (!::engineLogView.isInitialized) {
            pendingEngineLogLines.clear()
            return@Runnable
        }
        if (pendingEngineLogLines.isEmpty()) return@Runnable

        if (engineLogLines.isEmpty()) engineLogLines.add(buildDeviceNetworkHeader())
        engineLogLines.addAll(pendingEngineLogLines)
        pendingEngineLogLines.clear()

        while (engineLogLines.size > 100) {
            engineLogLines.removeAt(0)
        }
        engineLogView.text = engineLogLines.joinToString("\n")
    }

    private fun appendEngineLog(level: Int, message: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { appendEngineLog(level, message) }
            return
        }
        if (!::engineLogView.isInitialized) return

        val cleanedMessage = message.trim().take(240)
        val line = "[${currentTimeLabel()}] [NIVEAU $level] $cleanedMessage"

        if (pendingEngineLogLines.size >= 300) pendingEngineLogLines.removeAt(0)
        pendingEngineLogLines.add(line)

        if (!logFlushScheduled) {
            logFlushScheduled = true
            logFlushHandler.postDelayed(engineLogFlushTask, 250L)
        }
    }

    // EFFACER LES JOURNAUX
    private fun clearEngineLogs() {
        logFlushHandler.removeCallbacks(engineLogFlushTask)
        logFlushScheduled = false
        pendingEngineLogLines.clear()
        engineLogLines.clear()
        engineLogLines.add(buildDeviceNetworkHeader())

        if (::engineLogView.isInitialized) {
            engineLogView.text = engineLogLines.joinToString("\n")
        }
    }

    override fun onResume() {
        super.onResume()

        if (shouldRefreshTheme) {
            shouldRefreshTheme = false
            recreate()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getPreferences(MODE_PRIVATE)
        try {
            SecurePreferenceStore.migrate(
                this,
                prefs,
                setOf("subscription_url", "imported_vmess_outbound", "imported_vmess_name", "udp_server", "udp_ports", "udp_listener_port", "udp_port_range", "udp_username", "udp_password")
            )
        } catch (error: Exception) {
            // Fail closed: never start the VPN UI while sensitive legacy data
            // could not be migrated and verified in encrypted storage.
            Toast.makeText(
                this,
                "Migration sécurisée impossible. Vérifie le stockage de l'appareil puis réessaie.",
                Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }

        val themePrefs = getSharedPreferences(
            "xxx_core_prefs",
            MODE_PRIVATE
        )

        val rootLayout = FrameLayout(this)

        // DRAWER
        val drawerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(
                android.graphics.Color.rgb(18, 18, 24)
            )
        }

        // DASHBOARD
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
        }

        // THEMES
        val selectedTheme = themePrefs.getInt(
            "selected_theme",
            1
        )

        val backgroundColor: Int
        val accentColor: Int
        val textColor: Int

        when (selectedTheme) {
            0 -> {
                backgroundColor = android.graphics.Color.WHITE
                accentColor = android.graphics.Color.BLUE
                textColor = android.graphics.Color.BLACK
            }

            1 -> {
                backgroundColor = android.graphics.Color.rgb(9, 16, 29)
                accentColor = android.graphics.Color.rgb(0, 205, 220)
                textColor = android.graphics.Color.WHITE
            }

            2 -> {
                backgroundColor = android.graphics.Color.BLACK
                accentColor = android.graphics.Color.rgb(0, 190, 255)
                textColor = android.graphics.Color.WHITE
            }

            else -> {
                backgroundColor = android.graphics.Color.BLACK
                accentColor = android.graphics.Color.rgb(230, 190, 70)
                textColor = android.graphics.Color.WHITE
            }
        }

        // DRAWER LOGO
        val drawerLogo = ImageView(this).apply {
            setImageResource(R.drawable.xxx_core_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            setPadding(8, 16, 8, 8)
        }

        drawerLayout.addView(
            drawerLogo,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (220 * resources.displayMetrics.density).toInt()
            )
        )

        // BRAND
        val drawerBrand = TextView(this).apply {
            text = "XXX-CORE VPN\nFRANKDEV BUILD"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(0, 190, 255))
            setPadding(0, 8, 0, 24)
        }

        drawerLayout.addView(drawerBrand)

        // COMMUNICATION SHORTCUTS: compact horizontal rows with labels beside icons.
        val communicationShortcuts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 12)
        }

        fun addCommunicationShortcut(
            label: String,
            iconRes: Int,
            tint: Int,
            onClick: () -> Unit
        ) {
            val option = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(
                    (14 * resources.displayMetrics.density).toInt(),
                    0,
                    (14 * resources.displayMetrics.density).toInt(),
                    0
                )
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 14f * resources.displayMetrics.density
                    setColor(android.graphics.Color.rgb(22, 27, 45))
                    setStroke(
                        (1.2f * resources.displayMetrics.density).toInt(),
                        tint
                    )
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                contentDescription = label
            }

            val iconView = ImageView(this).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
            }
            option.addView(iconView, LinearLayout.LayoutParams(
                (26 * resources.displayMetrics.density).toInt(),
                (26 * resources.displayMetrics.density).toInt()
            ))

            val labelView = TextView(this).apply {
                text = label
                textSize = 14f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(android.graphics.Color.WHITE)
                maxLines = 1
                setPadding((12 * resources.displayMetrics.density).toInt(), 0, 0, 0)
            }
            option.addView(labelView, LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ))

            communicationShortcuts.addView(option, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (54 * resources.displayMetrics.density).toInt()
            ).apply {
                marginStart = (4 * resources.displayMetrics.density).toInt()
                marginEnd = (4 * resources.displayMetrics.density).toInt()
                topMargin = (4 * resources.displayMetrics.density).toInt()
                bottomMargin = (4 * resources.displayMetrics.density).toInt()
            })
        }

        addCommunicationShortcut(
            "XXX-CORE Chat",
            R.drawable.ic_xxxcore_chat,
            android.graphics.Color.rgb(0, 190, 255)
        ) {
            startActivity(Intent(this@MainActivity, ChatActivity::class.java))
        }
        addCommunicationShortcut(
            "Notification",
            R.drawable.ic_xxxcore_notification,
            android.graphics.Color.rgb(190, 105, 255)
        ) {
            NotificationCenter.show(this@MainActivity)
        }
        drawerLayout.addView(communicationShortcuts)

        fun styleDrawerButton(button: Button, icon: Int) {
            button.textSize = 16f
            button.setCompoundDrawablesWithIntrinsicBounds(
                icon, 0, 0, 0
            )
            button.compoundDrawablePadding = 16
            button.gravity = Gravity.CENTER
        }

        // CUSTOM SERVER
        val customServerButton = Button(this).apply {
            text = "Protocoles / Serveurs"
            styleDrawerButton(this, android.R.drawable.ic_menu_edit)

            setOnClickListener {
                Toast.makeText(
                    this@MainActivity,
                    "La configuration des protocoles sera intégrée ultérieurement.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        drawerLayout.addView(customServerButton)

        // THEME SETTINGS
        val themeSettingsButton = Button(this).apply {
            text = "Theme Settings"
            styleDrawerButton(
                this,
                android.R.drawable.ic_menu_preferences
            )

            setOnClickListener {
                startActivity(
                    Intent(
                        this@MainActivity,
                        SettingsActivity::class.java
                    )
                )
            }
        }

        drawerLayout.addView(themeSettingsButton)

        // APP SETTINGS
        val appSettingsButton = Button(this).apply {
            text = "App Settings"
            styleDrawerButton(
                this,
                android.R.drawable.ic_menu_manage
            )

            setOnClickListener {
                startActivity(
                    Intent(
                        this@MainActivity,
                        SettingsActivity::class.java
                    )
                )
            }
        }

        drawerLayout.addView(appSettingsButton)

        // OTHER DRAWER OPTIONS
        fun addDrawerOption(label: String, icon: Int) {
            val optionButton = Button(this).apply {
                text = label
                styleDrawerButton(this, icon)

                setOnClickListener {
                    when (label) {
                        "Import Config" -> showImportOptionsDialog()

                        "Notifications" -> NotificationCenter.show(this@MainActivity)
                        "XXX-CORE Chat" -> startActivity(Intent(this@MainActivity, ChatActivity::class.java))

                        "Groupes WhatsApp" -> showWhatsAppGroupsDialog()

                        "Export Config" -> {
                            startActivity(
                                Intent(
                                    this@MainActivity,
                                    ExportConfigActivity::class.java
                                )
                            )
                        }

                        else -> Toast.makeText(
                            this@MainActivity,
                            "$label sera configuré dans une prochaine étape",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }

            drawerLayout.addView(optionButton)
        }

        addDrawerOption("V2ray Settings", android.R.drawable.ic_menu_share)
        addDrawerOption("OpenVPN Settings", android.R.drawable.ic_lock_lock)
        addDrawerOption("Mobile IP Hunter", android.R.drawable.ic_menu_mylocation)
        addDrawerOption("SlowDns Checker", android.R.drawable.ic_menu_search)
        addDrawerOption("Beginner Tutorial", android.R.drawable.ic_menu_help)
        addDrawerOption("Hotspot Share", android.R.drawable.ic_menu_upload)
        addDrawerOption("IP Address Checker", android.R.drawable.ic_menu_info_details)
        addDrawerOption("HostName Finder", android.R.drawable.ic_menu_compass)
        addDrawerOption("HWID", android.R.drawable.ic_menu_view)
        addDrawerOption("Export Config", android.R.drawable.ic_menu_save)
        addDrawerOption("Import Config", android.R.drawable.ic_menu_add)
        addDrawerOption("Import Cloud Config", android.R.drawable.ic_menu_upload)
        addDrawerOption("Import QR Code Config", android.R.drawable.ic_menu_camera)
        addDrawerOption("Host Checker", android.R.drawable.ic_menu_directions)
        addDrawerOption("Groupes WhatsApp", android.R.drawable.ic_menu_send)
        addDrawerOption("Optimize Battery", android.R.drawable.ic_menu_manage)
        addDrawerOption("About Info", android.R.drawable.ic_menu_info_details)

        // DRAWER SCROLL
        val drawerScrollView = ScrollView(this).apply {
            isFillViewport = true
            visibility = View.GONE
            clipToPadding = false
        }
        this.drawerScrollView = drawerScrollView

        drawerScrollView.addView(
            drawerLayout,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // MENU BUTTON
        val menuButton = Button(this).apply {
            text = "☰  MENU"
            textSize = 14f
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(35, 29, 65))
                cornerRadius = 18f
            }
            setOnClickListener {
                if (drawerOpen) closeNavigationDrawer() else openNavigationDrawer()
            }
        }

        val returnButton = Button(this).apply {
            text = "‹  RETOUR"
            textSize = 14f
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(105, 45, 155))
                cornerRadius = 18f
            }
            setOnClickListener {
                returnToPreviousSection()
            }
        }

        val logoutButton = Button(this).apply {
            text = "DÉCONNEXION"
            textSize = 11f
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(145, 45, 65))
                cornerRadius = 18f
            }
            setOnClickListener { confirmClientLogout() }
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(menuButton, LinearLayout.LayoutParams(0, (48 * resources.displayMetrics.density).toInt(), 1f).apply {
                marginEnd = (6 * resources.displayMetrics.density).toInt()
            })
            addView(returnButton, LinearLayout.LayoutParams(0, (48 * resources.displayMetrics.density).toInt(), 1f).apply {
                marginEnd = (6 * resources.displayMetrics.density).toInt()
            })
            addView(logoutButton, LinearLayout.LayoutParams(0, (48 * resources.displayMetrics.density).toInt(), 1f))
        }

        // TITLE
        val title = TextView(this).apply {
            text = "XXX-CORE VPN"
            textSize = 27f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            setShadowLayer(12f, 0f, 0f, accentColor)
            setPadding(0, 12, 0, 10)
        }

        // VPN STATUS
        status = TextView(this).apply {
            text = "PRÊT À CONNECTER"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(textColor)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(18, 12, 18, 12)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (selectedTheme == 0) android.graphics.Color.rgb(225, 235, 250) else android.graphics.Color.rgb(30, 25, 52))
                cornerRadius = 22f
            }
        }

        protocolView = TextView(this).apply {
            text = "Protocole : aucun"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
        }

        // CARTE SERVEUR - ACCUEIL
        serverCardView = TextView(this).apply {
            text = "SERVEUR\nAucun serveur sélectionné\nImporte une configuration pour commencer."
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(textColor)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(18, 16, 18, 16)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(20, 29, 48))
                cornerRadius = 20f
                setStroke((2 * resources.displayMetrics.density).toInt(), accentColor)
            }
        }

        // CUSTOM SETUP SWITCH + CARTE CONTEXTUELLE (ACCUEIL)
        val setupPrefs = getPreferences(MODE_PRIVATE)
        val setupHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 4, 4, 4)
        }
        val setupTitle = TextView(this).apply {
            text = "CUSTOM SETUP"
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(textColor)
        }
        val setupSwitch = Switch(this).apply {
            isChecked = setupPrefs.getBoolean("custom_setup_enabled", false)
        }
        setupHeader.addView(setupTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        setupHeader.addView(setupSwitch)

        val setupCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 14, 16, 14)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(20, 29, 48))
                cornerRadius = 18f
                setStroke((1 * resources.displayMetrics.density).toInt(), accentColor)
            }
        }
        val setupGear = TextView(this).apply {
            text = "⚙"
            textSize = 28f
            setTextColor(android.graphics.Color.rgb(77, 182, 172))
        }
        val setupCardText = TextView(this).apply {
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(textColor)
        }
        setupCard.addView(setupGear, LinearLayout.LayoutParams(
            (42 * resources.displayMetrics.density).toInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        setupCard.addView(setupCardText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val gearAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 3000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { setupGear.rotation = it.animatedValue as Float }
        }
        fun refreshSetupModeCard(enabled: Boolean) {
            val protocolName = setupPrefs.getString("custom_setup_protocol", "").orEmpty()
            val variantName = setupPrefs.getString("custom_setup_variant", "").orEmpty()
            if (enabled) {
                setupCardText.text = "CUSTOM SETUP ACTIVÉ\n${protocolName.ifBlank { "Choisir un protocole" }}\n${variantName.ifBlank { "Choisir une sous-variante" }}"
                if (!gearAnimator.isStarted) gearAnimator.start()
            } else {
                val tweakCount = setupPrefs.getString("xxxcore_selected_tweaks", "").orEmpty()
                    .split(",").count { it.isNotBlank() }
                setupCardText.text = "TWEAKS DISPONIBLES\nConfiguration importée localement · sélection multiple\n$tweakCount tweak(s) sélectionné(s)"
                if (gearAnimator.isStarted) gearAnimator.cancel()
                setupGear.rotation = 0f
            }
        }
        refreshSetupModeCard(setupSwitch.isChecked)
        setupSwitch.setOnCheckedChangeListener { _, enabled ->
            setupPrefs.edit().putBoolean("custom_setup_enabled", enabled).apply()
            refreshSetupModeCard(enabled)
        }
        setupCard.setOnClickListener {
            if (setupSwitch.isChecked) showCustomSetupDialog() else showTweakDialog()
        }
        setupCard.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (setupSwitch.isChecked && !gearAnimator.isStarted) gearAnimator.start()
            }
            override fun onViewDetachedFromWindow(v: View) {
                if (gearAnimator.isStarted) gearAnimator.cancel()
            }
        })
        val serverToolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(setupHeader, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(setupCard, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (4 * resources.displayMetrics.density).toInt() })
        }

        // INFORMATIONS DE L'APPAREIL
        val appVersion = try {
            packageManager.getPackageInfo(packageName, 0).versionName
                ?: "Inconnue"
        } catch (_: Exception) {
            "Inconnue"
        }
        val deviceInfoView = TextView(this).apply {
            text = "APPAREIL : ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                "ANDROID : ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                "XXX-CORE VPN : v$appVersion"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(textColor)
            setPadding(12, 12, 12, 12)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(28, 25, 42))
                cornerRadius = 18f
                setStroke(1, accentColor)
            }
        }

        // STATISTIQUES DE TRAFIC
        val trafficTitle = TextView(this).apply {
            text = "STATISTIQUES DU TRAFIC"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
            setPadding(0, 20, 0, 10)
        }

        val trafficPrefs = getSharedPreferences("xxx_core_traffic", MODE_PRIVATE)
        uploadTrafficView = TextView(this).apply {
            text = "Envoyées : ${formatTrafficBytes(trafficPrefs.getLong("total_upload", 0L))}"
            textSize = 14f
            setTextColor(textColor)
        }
        downloadTrafficView = TextView(this).apply {
            text = "Reçues : ${formatTrafficBytes(trafficPrefs.getLong("total_download", 0L))}"
            textSize = 14f
            setTextColor(textColor)
        }
        totalTrafficView = TextView(this).apply {
            val total = trafficPrefs.getLong("total_upload", 0L) +
                trafficPrefs.getLong("total_download", 0L)
            text = "Total consommé : ${formatTrafficBytes(total)}"
            textSize = 15f
            setTextColor(accentColor)
        }
        trafficRateView = TextView(this).apply {
            text = "Statistiques de débit en attente"
            textSize = 12f
            setTextColor(textColor)
            gravity = Gravity.CENTER
        }
        uploadRateView = TextView(this).apply {
            text = "↑ Envoi : 0 B/s"
            textSize = 13f
            setTextColor(textColor)
            gravity = Gravity.CENTER
        }
        downloadRateView = TextView(this).apply {
            text = "↓ Réception : 0 B/s"
            textSize = 13f
            setTextColor(textColor)
            gravity = Gravity.CENTER
        }

        // JOURNAUX VPN
        val engineLogTitle = TextView(this).apply {
            text = "JOURNAUX VPN"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
            setPadding(0, 20, 0, 10)
        }

        engineLogView = TextView(this).apply {
            text = "Informations de l'appareil et du réseau..."
            textSize = 12f
            gravity = Gravity.START
            setTextColor(textColor)
            setPadding(12, 12, 12, 12)
            setTextIsSelectable(true)
        }

        val engineLogScroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(
                android.graphics.Color.rgb(10, 10, 16)
            )

            addView(
    engineLogView,
    android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val clearLogsButton = Button(this).apply {
            text = "EFFACER LES JOURNAUX"

            setOnClickListener {
                clearEngineLogs()
            }
        }

        // CONNECT / DISCONNECT BUTTON
        val connectButton = Button(this).apply {
            text = "CONNECTION"

            setOnClickListener {
                if (vpnEngineActive || vpnStartRequested) {
                    text = "STOPPING..."
                    vpnEngineActive = false
                    vpnStartRequested = false
                    currentUploadRate = 0L
                    currentDownloadRate = 0L
                    vpnTrafficDetected = false

                    clearEngineLogs()

                    val stopIntent = Intent(
                        this@MainActivity,
                        FrankVpnService::class.java
                    ).apply {
                        action = FrankVpnService.ACTION_DISCONNECT
                    }

                    startService(stopIntent)

                    status.text = "VPN déconnexion demandée"
                    updateConnectionButton()

                } else {
                    verifyAccessAndPrepareVpn()
                }
            }
        }

        vpnButton = connectButton
        updateConnectionButton()

        // SETTINGS BUTTON
        val settingsButton = Button(this).apply {
            text = "⚙ PARAMÈTRES"

            setOnClickListener {
                shouldRefreshTheme = true

                startActivity(
                    Intent(
                        this@MainActivity,
                        SettingsActivity::class.java
                    )
                )
            }
        }

        // NAVIGATION TABS - HOME / LOGS
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(4, 4, 4, 4)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(20, 31, 49))
                cornerRadius = 18f
            }
        }
        fun makeTab(label: String): Button = Button(this).apply {
            text = label
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(0, 145, 170))
                cornerRadius = 14f
            }
            isAllCaps = false
        }
        val homeTab = makeTab("ACCUEIL")
        val logsTab = makeTab("JOURNAUX")
        tabs.addView(homeTab, LinearLayout.LayoutParams(0, (44 * resources.displayMetrics.density).toInt(), 1f).apply {
            marginEnd = 6
        })
        tabs.addView(logsTab, LinearLayout.LayoutParams(0, (44 * resources.displayMetrics.density).toInt(), 1f))

        // DASHBOARD ELEMENTS
        layout.addView(topBar)
        layout.addView(title)
        layout.addView(tabs)
        layout.addView(status)
        layout.addView(protocolView)
        layout.addView(serverCardView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = (10 * resources.displayMetrics.density).toInt()
            bottomMargin = (8 * resources.displayMetrics.density).toInt()
        })
        layout.addView(serverToolsRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (8 * resources.displayMetrics.density).toInt() })
        layout.addView(connectButton, LinearLayout.LayoutParams(
            (190 * resources.displayMetrics.density).toInt(),
            (190 * resources.displayMetrics.density).toInt()
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (14 * resources.displayMetrics.density).toInt()
            bottomMargin = (14 * resources.displayMetrics.density).toInt()
        })

        fun trafficMetricCard(view: TextView): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(10, 14, 10, 14)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(20, 29, 48))
                cornerRadius = 18f
                setStroke((1 * resources.displayMetrics.density).toInt(), android.graphics.Color.rgb(75, 65, 130))
            }
            addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val trafficRowOne = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(trafficMetricCard(uploadTrafficView), LinearLayout.LayoutParams(0, (76 * resources.displayMetrics.density).toInt(), 1f).apply { marginEnd = 6 })
            addView(trafficMetricCard(downloadTrafficView), LinearLayout.LayoutParams(0, (76 * resources.displayMetrics.density).toInt(), 1f).apply { marginStart = 6 })
        }
        val trafficRowTwo = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(trafficMetricCard(uploadRateView), LinearLayout.LayoutParams(0, (76 * resources.displayMetrics.density).toInt(), 1f).apply { marginEnd = 6 })
            addView(trafficMetricCard(downloadRateView), LinearLayout.LayoutParams(0, (76 * resources.displayMetrics.density).toInt(), 1f).apply { marginStart = 6 })
        }
        val trafficTotalCard = trafficMetricCard(totalTrafficView)
        layout.addView(trafficTitle)
        layout.addView(trafficRowOne)
        layout.addView(trafficRowTwo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 10 })
        layout.addView(trafficTotalCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (70 * resources.displayMetrics.density).toInt()).apply { topMargin = 10 })
        layout.addView(trafficRateView)

        val logsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 12, 12, 12)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(8, 12, 20))
                cornerRadius = 20f
                setStroke((2 * resources.displayMetrics.density).toInt(), android.graphics.Color.rgb(0, 190, 255))
            }
        }
        engineLogView.apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(android.graphics.Color.rgb(110, 255, 190))
            text = buildDeviceNetworkHeader() + "\n────────────────────────\nXXX-CORE VPN · JOURNAUX"
        }
        engineLogScroll.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        logsCard.addView(engineLogTitle)
        logsCard.addView(engineLogScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (210 * resources.displayMetrics.density).toInt()
        ))
        logsCard.addView(clearLogsButton)
        layout.addView(logsCard)
        logsCard.visibility = View.GONE

        val homeViews = listOf(
            status, protocolView, serverCardView, serverToolsRow, deviceInfoView, connectButton,
            trafficTitle, trafficRowOne, trafficRowTwo,
            trafficTotalCard, trafficRateView, settingsButton
        )
        homeTab.setOnClickListener {
            homeViews.forEach { it.visibility = View.VISIBLE }
            logsCard.visibility = View.GONE
            homeTab.alpha = 1f
            logsTab.alpha = 0.65f
        }
        logsTab.setOnClickListener {
            homeViews.forEach { it.visibility = View.GONE }
            logsCard.visibility = View.VISIBLE
            refreshDeviceLogHeader()
            requestSimPermissionIfNeeded()
            homeTab.alpha = 0.65f
            logsTab.alpha = 1f
        }
        homeTab.alpha = 1f
        logsTab.alpha = 0.65f

        layout.addView(settingsButton)

        val communityButton = Button(this).apply {
            text = "●  REJOIGNEZ-NOUS SUR WHATSAPP"
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.rgb(25, 160, 85))
                cornerRadius = 22f
            }
            setPadding(18, 16, 18, 16)
            setOnClickListener { showWhatsAppGroupsDialog() }
        }
        layout.addView(communityButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = (24 * resources.displayMetrics.density).toInt()
        })

        layout.setPadding(
            (18 * resources.displayMetrics.density).toInt(),
            (18 * resources.displayMetrics.density).toInt(),
            (18 * resources.displayMetrics.density).toInt(),
            (28 * resources.displayMetrics.density).toInt()
        )
        layout.gravity = Gravity.CENTER_HORIZONTAL
        layout.setBackgroundColor(backgroundColor)

        fun styleDashboardButton(button: Button, color: Int) {
            button.textSize = 14f
            button.typeface = android.graphics.Typeface.DEFAULT_BOLD
            button.setTextColor(android.graphics.Color.WHITE)
            button.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = 18f
            }
            button.minimumHeight = (50 * resources.displayMetrics.density).toInt()
            button.setPadding(12, 8, 12, 8)
        }

        styleDashboardButton(clearLogsButton, android.graphics.Color.rgb(55, 48, 82))
        connectButton.apply {
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.WHITE)
            isAllCaps = false
            elevation = 18f
            minimumWidth = 0
            minimumHeight = 0
            setPadding(12, 12, 12, 12)
        }
        styleDashboardButton(settingsButton, android.graphics.Color.rgb(105, 55, 175))
        communityButton.elevation = 8f

        val dashboardScroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(layout)
        }

        rootLayout.addView(
            dashboardScroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val drawerScrim = View(this).apply {
            visibility = View.GONE
            alpha = 0f
            setBackgroundColor(android.graphics.Color.BLACK)
            setOnClickListener { closeNavigationDrawer() }
            contentDescription = "Fermer le menu"
        }
        drawerScrimView = drawerScrim
        rootLayout.addView(
            drawerScrim,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val drawerWidth = (248 * resources.displayMetrics.density).toInt()
        drawerScrollView.translationX = -drawerWidth.toFloat()
        val drawerParams = FrameLayout.LayoutParams(
            drawerWidth,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.START
        )

        rootLayout.addView(drawerScrollView, drawerParams)

        setContentView(rootLayout)
        refreshDeviceLogHeader()
        refreshServerCard()
    }

    private fun confirmClientLogout() {
        AlertDialog.Builder(this)
            .setTitle("Déconnexion du compte")
            .setMessage("Le tunnel VPN sera arrêté et la session client sera fermée sur cet appareil.")
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("SE DÉCONNECTER") { _, _ ->
                vpnStartRequested = false
                vpnEngineActive = false
                startService(Intent(this, FrankVpnService::class.java).apply {
                    action = FrankVpnService.ACTION_DISCONNECT
                })
                listOf(
                    "subscription_url",
                    "imported_vmess_outbound",
                    "imported_vmess_name",
                    "udp_server",
                    "udp_ports",
                    "udp_listener_port",
                    "udp_port_range",
                    "udp_username",
                    "udp_password",
                ).forEach { SecurePreferenceStore.remove(this, it) }
                getSharedPreferences("xxx_core_access", MODE_PRIVATE)
                    .edit()
                    .remove("free_mode")
                    .apply()
                Thread({
                    val revoked = try {
                        ClientAuthManager.logout(applicationContext)
                    } catch (_: Exception) {
                        // Never leave the user trapped in MainActivity because
                        // a network, crypto or WorkManager operation failed.
                        false
                    }

                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread

                        Toast.makeText(
                            this,
                            if (revoked) {
                                "Session client fermée."
                            } else {
                                "Déconnexion locale effectuée. Révocation serveur en attente de confirmation."
                            },
                            Toast.LENGTH_LONG
                        ).show()

                        startActivity(Intent(this, LoginActivity::class.java).apply {
                            putExtra("show_access_selector", true)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TASK
                        })
                        finish()
                    }
                }, "xxx-core-client-logout").start()
            }
            .show()
    }

    private fun returnToPreviousSection() {
        if (intent.getBooleanExtra("from_admin", false)) {
            finish()
            return
        }

        val selector = Intent(this, LoginActivity::class.java).apply {
            putExtra("show_access_selector", true)
        }
        startActivity(selector)
        finish()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (drawerOpen || drawerScrollView?.visibility == View.VISIBLE) {
            closeNavigationDrawer()
            return
        }
        returnToPreviousSection()
    }

    // IMPORT CONFIG OPTIONS
    private fun showImportOptionsDialog() {
        val options = arrayOf(
            "VMess / VLESS Link",
            "XXXCORE File"
        )

        AlertDialog.Builder(this)
            .setTitle("IMPORT CONFIG")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showLinkImportDialog()
                    1 -> openConfigPicker()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    // IMPORT VMESS / VLESS LINK
    private fun showLinkImportDialog() {
        val linkInput = EditText(this).apply {
            hint = "Colle ton lien vmess://, darktunnel:// ou vless://"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            setPadding(24, 16, 24, 16)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("IMPORT VMess / VLESS")
            .setView(linkInput)
            .setPositiveButton("Importer", null)
            .setNegativeButton("Annuler", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    val link = linkInput.text.toString().trim()

                    try {
                        require(link.isNotBlank()) {
                            "Colle un lien avant de continuer."
                        }

                        when {
                            (link.startsWith("vmess://", true) || link.startsWith("darktunnel://", true)) -> {
                                val config = VmessLinkParser.parse(link)

                                val outbound =
                                    VmessLinkParser.toSingBoxOutboundJson(config)

                                val configName = config.name.ifBlank {
                                    "${config.server}:${config.port}"
                                }

                                SecurePreferenceStore.putString(this, "imported_vmess_outbound", outbound.toString(2))
                                SecurePreferenceStore.putString(this, "imported_vmess_name", configName)
                                clearSignedXxxCoreMetadataAfterManualImport()

                                refreshServerCard()
                                dialog.dismiss()
                                showImportedConfig(config)
                            }

                            link.startsWith("vless://", true) -> {
                                val outbound = VlessLinkParser.parse(link)

                                val configName =
                                    VlessLinkParser.getName(link).ifBlank {
                                        "${outbound.getString("server")}:" +
                                            outbound.getInt("server_port")
                                    }

                                SecurePreferenceStore.putString(this, "imported_vmess_outbound", outbound.toString(2))
                                SecurePreferenceStore.putString(this, "imported_vmess_name", configName)
                                clearSignedXxxCoreMetadataAfterManualImport()

                                refreshServerCard()
                                dialog.dismiss()

                                AlertDialog.Builder(this)
                                    .setTitle("Configuration VLESS importée")
                                    .setMessage(
                                        "Nom : $configName\n\n" +
                                            "Protocole : VLESS\n" +
                                            "Serveur : ${outbound.getString("server")}\n" +
                                            "Port : ${outbound.getInt("server_port")}\n\n" +
                                            "Configuration enregistrée localement."
                                    )
                                    .setPositiveButton("OK", null)
                                    .show()

                                Toast.makeText(
                                    this,
                                    "Importation VLESS réussie",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }

                            else -> {
                                throw IllegalArgumentException(
                                    "Lien non reconnu. Utilise vmess://, darktunnel:// ou vless://."
                                )
                            }
                        }

                    } catch (e: Exception) {
                        Toast.makeText(
                            this,
                            e.message ?: "Échec de l'importation.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
        }

        dialog.show()
    }

    // OPEN ANDROID FILE PICKER
    private fun openConfigPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "application/json",
                    "text/plain",
                    "application/octet-stream"
                )
            )
        }

        try {
            startActivityForResult(intent, configRequestCode)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Impossible d'ouvrir les fichiers.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // READ AND IMPORT XXXCORE FILE
    private fun importSelectedConfig(uri: Uri) {
        try {
            val content = contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                ?: throw IllegalArgumentException(
                    "Impossible de lire ce fichier."
                )

            require(content.isNotBlank()) {
                "Le fichier est vide."
            }

            XxxCoreSignatureVerifier.verify(content)

            val envelope = JSONObject(content)

            if (envelope.optBoolean("encrypted", false)) {
                showXxxCorePasswordDialog(content)
            } else {
                completeXxxCoreImport(content, null)
            }

        } catch (e: Exception) {
            showImportError(
                e.message ?: "Fichier XXXCORE invalide."
            )
        }
    }

    /**
     * A manually imported VMess/VLESS link is not governed by the expiry
     * or Protextras metadata of a previously imported signed XXXCORE file.
     * Clear that metadata only after the new outbound has been saved.
     */
    private fun clearSignedXxxCoreMetadataAfterManualImport() {
        val cleared = getPreferences(MODE_PRIVATE).edit()
            .remove("xxxcore_expires_at")
            .remove("expiry_date")
            .remove("protextras")
            .commit()
        check(cleared) {
            "Impossible de réinitialiser les métadonnées de l'ancien fichier XXXCORE."
        }
    }

    // XXXCORE PASSWORD DIALOG
    private fun showXxxCorePasswordDialog(content: String) {
        val passwordInput = EditText(this).apply {
            hint = "Mot de passe du fichier"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Fichier XXXCORE protégé")
            .setMessage(
                "Entre le mot de passe pour déchiffrer ce fichier."
            )
            .setView(passwordInput)
            .setPositiveButton("Déverrouiller", null)
            .setNegativeButton("Annuler", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    val password = passwordInput.text.toString()

                    if (password.isBlank()) {
                        passwordInput.error = "Mot de passe obligatoire"
                        return@setOnClickListener
                    }

                    try {
                        completeXxxCoreImport(content, password)
                        dialog.dismiss()
                    } catch (e: Exception) {
                        passwordInput.error =
                            e.message ?: "Mot de passe incorrect"
                    }
                }
        }

        dialog.show()
    }

    // RESTORE VERIFIED XXXCORE CONFIG
    private fun completeXxxCoreImport(
        content: String,
        password: String?
    ) {
        XxxCoreSignatureVerifier.verify(content)

        val envelope = JSONObject(content)
        val payload = XxxCoreFile.read(content, password)
        val expiry = envelope.getLong("expiresAt")

        val prefs = getPreferences(MODE_PRIVATE)
        val editor = prefs.edit()

        val hasUdpConfig = payload.has("udp_server")
        val importedUdp = if (hasUdpConfig) {
            val endpoint = com.frankdev.xxxcorevpn.engine.XxxUdpCustomConfig.fromServerHostPort(
                payload.optString("udp_server", ""),
                payload.optString("udp_ports", payload.optString("udp_port_range", "1-65535"))
            )
            com.frankdev.xxxcorevpn.engine.XxxUdpCustomConfig(
                serverHost = endpoint.host,
                serverPorts = endpoint.ports,
                username = payload.optString("udp_username", ""),
                password = payload.optString("udp_password", "")
            ).validate()
        } else null

        SecurePreferenceStore.putStrings(
            this,
            mapOf(
                "subscription_url" to payload.optString("subscription_url", ""),
                "imported_vmess_outbound" to payload.optString("imported_vmess_outbound", ""),
                "imported_vmess_name" to payload.optString("imported_vmess_name", ""),
                "udp_server" to importedUdp?.serverHost,
                "udp_ports" to importedUdp?.serverPorts,
                "udp_username" to importedUdp?.username,
                "udp_password" to importedUdp?.password
            )
        )

        editor.putString("expiry_date", payload.optString("expiry_date", ""))
        editor.putLong("xxxcore_expires_at", expiry)
        val protextras = payload.optJSONObject("protextras")
        if (protextras != null) {
            editor.putString("protextras", protextras.toString())
        } else {
            editor.remove("protextras")
        }

        check(editor.commit()) {
            "Impossible d'enregistrer les métadonnées de la configuration importée."
        }
        refreshServerCard()

        AlertDialog.Builder(this)
            .setTitle("XXXCORE importé avec succès")
            .setMessage(
                "Configuration vérifiée et enregistrée.\n\n" +
                    "Nom : ${payload.optString("imported_vmess_name", "Sans nom")}\n" +
                    "Expiration : ${payload.optString("expiry_date", "Non précisée")}\n\n" +
                    "Signature Admin Signer valide."
            )
            .setPositiveButton("OK", null)
            .show()
    }

    // DISPLAY IMPORT ERROR
    private fun showImportError(message: String) {
        AlertDialog.Builder(this)
            .setTitle("Échec de l'importation")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    // DISPLAY IMPORTED VMESS CONFIG
    private fun showImportedConfig(config: VmessConfig) {
        val details = """
            Nom : ${config.name.ifBlank { "Sans nom" }}

            Protocole : VMess
            Serveur : ${config.server}
            Port : ${config.port}
            UUID : ${config.uuid}
            Alter ID : ${config.alterId}
            Sécurité : ${config.security}

            Transport : ${config.transport}
            Host : ${config.host.ifBlank { "Non défini" }}
            Path : ${config.path.ifBlank { "Non défini" }}

            TLS : ${if (config.tlsEnabled) "Activé" else "Désactivé"}
            SNI : ${config.serverName.ifBlank { "Non défini" }}
            ALPN : ${config.alpn.joinToString().ifBlank { "Non défini" }}

            Configuration analysée et enregistrée localement.
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("Configuration VMess importée")
            .setMessage(details)
            .setPositiveButton("OK", null)
            .show()

        Toast.makeText(
            this,
            "Importation VMess réussie",
            Toast.LENGTH_SHORT
        ).show()
    }

    // ACTIVITY RESULTS
    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == configRequestCode) {
            if (resultCode == RESULT_OK) {
                val uri = data?.data

                if (uri != null) {
                    importSelectedConfig(uri)
                } else {
                    Toast.makeText(
                        this,
                        "Aucun fichier sélectionné.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            return
        }

        if (requestCode == vpnRequestCode) {
            if (resultCode == RESULT_OK) {
                showVpnAuthorizationGranted()
            } else {
                status.text = "VPN déconnecté"
                vpnEngineActive = false
                updateConnectionButton()

                Toast.makeText(
                    this,
                    "Autorisation VPN refusée",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // VPN AUTHORIZATION AND ENGINE START
    /**
     * Revalidates paid client access immediately before requesting VPN consent.
     * FREE and administrator profiles keep their independent access paths.
     */
    private fun verifyAccessAndPrepareVpn() {
        val isAdmin = intent.getBooleanExtra("from_admin", false)
        val isFree = getSharedPreferences("xxx_core_access", MODE_PRIVATE)
            .getBoolean("free_mode", false)

        fun prepareVpn() {
            if (isFinishing || isDestroyed) return
            vpnStartRequested = true
            vpnTrafficDetected = false
            currentUploadRate = 0L
            currentDownloadRate = 0L
            updateConnectionButton()
            status.text = "Demande de connexion VPN..."
            val vpnIntent = VpnService.prepare(this)
            if (vpnIntent != null) {
                startActivityForResult(vpnIntent, vpnRequestCode)
            } else {
                showVpnAuthorizationGranted()
            }
        }

        if (isAdmin || isFree) {
            prepareVpn()
            return
        }

        vpnButton?.isEnabled = false
        status.text = "Vérification de votre abonnement..."
        Thread({
            val valid = try {
                ClientAuthManager.verifySession(applicationContext) != null
            } catch (_: Exception) {
                false
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                vpnButton?.isEnabled = true
                if (valid) {
                    prepareVpn()
                } else {
                    vpnStartRequested = false
                    updateConnectionButton()
                    status.text = "Session client invalide ou expirée"
                    Toast.makeText(
                        this,
                        "Reconnecte-toi à ton compte client pour utiliser l'accès payant.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }, "xxx-core-paid-session-check").start()
    }

    private fun showVpnAuthorizationGranted() {

        val prefs = getPreferences(MODE_PRIVATE)
        val signedConfigExpiry = prefs.getLong("xxxcore_expires_at", 0L)
        if (signedConfigExpiry > 0L &&
            System.currentTimeMillis() / 1000L >= signedConfigExpiry
        ) {
            status.text = "Configuration XXXCORE expirée"
            Toast.makeText(
                this,
                "Cette configuration signée a expiré. Importe un fichier valide.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val selectedProtocol = prefs.getString("custom_setup_protocol", "").orEmpty()
        if (selectedProtocol == "UDP CUSTOM") {
            status.text = "UDP CUSTOM configuré · moteur natif en attente"
            Toast.makeText(
                this,
                "Profil UDP Custom enregistré. Le client de transport UDP Custom n'est pas encore intégré ; aucune fausse connexion ne sera lancée.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val outboundJson = SecurePreferenceStore.getString(
            this,
            "imported_vmess_outbound",
            null
        )

        if (outboundJson.isNullOrBlank()) {
            status.text = "Aucune configuration importée"

            Toast.makeText(
                this,
                "Importe d'abord une configuration VMess ou VLESS",
                Toast.LENGTH_LONG
            ).show()

            return
        }

        try {
            JSONObject(outboundJson)

            clearEngineLogs()

            val serviceIntent = Intent(
                this,
                FrankVpnService::class.java
            ).apply {
                action = FrankVpnService.ACTION_CONNECT

                putExtra(
                    FrankVpnService.EXTRA_OUTBOUND_JSON,
                    outboundJson
                )
                putExtra(
                    FrankVpnService.EXTRA_CONFIG_EXPIRES_AT,
                    signedConfigExpiry
                )
                putExtra(
                    FrankVpnService.EXTRA_PROFILE_NAME,
                    SecurePreferenceStore.getString(this@MainActivity, "imported_vmess_name", "Custom Profile")
                        ?: "Custom Profile"
                )
                putExtra(
                    FrankVpnService.EXTRA_ADMIN_ACCESS,
                    intent.getBooleanExtra("from_admin", false)
                )
                putExtra(
                    FrankVpnService.EXTRA_FREE_ACCESS,
                    getSharedPreferences("xxx_core_access", MODE_PRIVATE)
                        .getBoolean("free_mode", false) &&
                        !intent.getBooleanExtra("from_admin", false)
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }

            updateConnectionButton()
            status.text = "Démarrage du service VPN..."

            Toast.makeText(
                this,
                "Démarrage de XXX-CORE VPN",
                Toast.LENGTH_SHORT
            ).show()

        } catch (e: Exception) {

            status.text = "Erreur de démarrage VPN"

            Toast.makeText(
                this,
                "Erreur : ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
