package com.frankdev.xxxcorevpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import java.util.concurrent.Executors
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import org.json.JSONObject
import com.frankdev.xxxcorevpn.engine.XxxHevTun2Socks
import com.frankdev.xxxcorevpn.engine.XxxXrayConfigBuilder
import com.frankdev.xxxcorevpn.engine.XxxXrayRuntime

class FrankVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.frankdev.xxxcorevpn.CONNECT"
        const val ACTION_DISCONNECT = "com.frankdev.xxxcorevpn.DISCONNECT"
        const val EXTRA_OUTBOUND_JSON = "outbound_json"
        const val EXTRA_CONFIG_EXPIRES_AT = "config_expires_at"
        const val EXTRA_PROFILE_NAME = "profile_name"
        const val EXTRA_FREE_ACCESS = "free_access"
        const val EXTRA_ADMIN_ACCESS = "admin_access"

        const val ACTION_ENGINE_LOG =
            "com.frankdev.xxxcorevpn.ENGINE_LOG"
        const val EXTRA_LOG_LEVEL = "log_level"
        const val EXTRA_LOG_MESSAGE = "log_message"

        const val ACTION_TRAFFIC_STATS = "com.frankdev.xxxcorevpn.TRAFFIC_STATS"
        const val EXTRA_UPLOAD_TOTAL = "upload_total"
        const val EXTRA_DOWNLOAD_TOTAL = "download_total"
        const val EXTRA_UPLOAD_RATE = "upload_rate"
        const val EXTRA_DOWNLOAD_RATE = "download_rate"
        const val EXTRA_TRAFFIC_AVAILABLE = "traffic_available"
        const val EXTRA_VPN_ACTIVE = "vpn_active"

        const val ACTION_VPN_STATE = "com.frankdev.xxxcorevpn.VPN_STATE"
        const val EXTRA_PROTOCOL_NAME = "protocol_name"
        const val EXTRA_VPN_CONNECTED = "vpn_connected"
        const val EXTRA_VPN_CONNECTING = "vpn_connecting"

        private const val TRAFFIC_PREFS = "xxx_core_traffic"
        private const val LEGACY_TOTAL_UPLOAD = "total_upload"
        private const val LEGACY_TOTAL_DOWNLOAD = "total_download"
        private const val PROTOCOL_TRAFFIC_PREFIX = "protocol_"
        private val KNOWN_TRAFFIC_PROTOCOLS = listOf(
            "vmess", "vless", "trojan", "shadowsocks", "hysteria2", "tuic",
            "openvpn", "ssh", "udp_custom", "udp_requests", "zivudp", "socks",
            "http", "wireguard", "direct", "unknown"
        )

        private const val CHANNEL_ID = "xxxcore_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "XXXCORE-VPN"
    }

    private var connection: ParcelFileDescriptor? = null
    private var xrayRuntime: XxxXrayRuntime? = null
    private var tunBridge: XxxHevTun2Socks? = null
    @Volatile private var connectionReady = false
    private var activeProtocolType = ""
    private var pendingOutboundJson = ""
    private var pendingProfileName = ""
    private var pendingFreeAccess = false
    private var pendingAccessMode: String? = null
    private var starting = false
    @Volatile private var authCheckInProgress = false
    @Volatile private var authGeneration = 0L
    private val authExecutor = Executors.newSingleThreadExecutor()
    private val expiryHandler = Handler(Looper.getMainLooper())
    @Volatile private var signedConfigExpiresAt = 0L
    @Volatile private var activeFreeVpnSession = false
    @Volatile private var activeNotificationDetails: NotificationCenter.SessionDetails? = null
    private val configExpiryTask = Runnable {
        if (signedConfigExpiresAt > 0L &&
            System.currentTimeMillis() / 1000L >= signedConfigExpiresAt &&
            xrayRuntime != null
        ) {
            Log.e(TAG, "Configuration signée expirée : arrêt immédiat du tunnel")
            stopTunnel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            showErrorNotification("Configuration XXXCORE expirée. Importe un fichier valide.")
            stopSelf()
        }
    }

    private val trafficThread = HandlerThread("XXXCore-Traffic").apply { start() }
    private val trafficHandler = Handler(trafficThread.looper)
    private var trafficBaseUpload = 0L
    private var trafficBaseDownload = 0L
    private var lastUploadBytes = 0L
    private var lastDownloadBytes = 0L
    private var lastStatsAt = 0L
    private var lastPipelineDiagnosticAt = 0L
    @Volatile
    private var trafficMonitoring = false
    @Volatile
    private var bridgeFailurePosted = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val trafficPoll = object : Runnable {
        override fun run() { collectTrafficStats() }
    }

    @Volatile
    private var activeLogSession = 0L

    private var logSessionCounter = 0L

    override fun onBind(intent: Intent?): IBinder? {
        return super.onBind(intent)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        when (intent?.action) {

            ACTION_DISCONNECT -> {
                authGeneration++
                authCheckInProgress = false
                Log.i(TAG, "Déconnexion demandée")
                stopTunnel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_CONNECT -> {

                Log.i(TAG, "Demande de connexion reçue")

                if (xrayRuntime != null || starting || authCheckInProgress) {
                    Log.w(TAG, "Connexion déjà active, vérification ou démarrage en cours")
                    return START_NOT_STICKY
                }

                val outboundJson = intent.getStringExtra(EXTRA_OUTBOUND_JSON)
                if (outboundJson.isNullOrBlank()) {
                    Log.e(TAG, "Configuration outbound absente")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }

                val requestedExpiry = intent.getLongExtra(EXTRA_CONFIG_EXPIRES_AT, 0L)
                if (requestedExpiry > 0L &&
                    System.currentTimeMillis() / 1000L >= requestedExpiry
                ) {
                    handleConnectionFailure(
                        IllegalStateException("Configuration XXXCORE expirée."),
                        startId
                    )
                    return START_NOT_STICKY
                }
                signedConfigExpiresAt = requestedExpiry

                val freeMode = intent.getBooleanExtra(
                    EXTRA_FREE_ACCESS,
                    getSharedPreferences("xxx_core_access", MODE_PRIVATE)
                        .getBoolean("free_mode", false)
                )
                val adminMode = intent.getBooleanExtra(EXTRA_ADMIN_ACCESS, false)
                val profileName = intent.getStringExtra(EXTRA_PROFILE_NAME) ?: "Custom Profile"

                if (freeMode && !adminMode) {
                    // FREE access uses the user's own outbound and does not create a paid session.
                    showForegroundNotification("Connexion VPN · FREE")
                    try {
                        startTunnel(outboundJson, true, profileName)
                    } catch (error: Throwable) {
                        handleConnectionFailure(error, startId)
                    }
                    return START_NOT_STICKY
                }

                if (adminMode) {
                    // An administrator may test custom VPN profiles without a client account,
                    // but the stored administrator session must be verified server-side.
                    authCheckInProgress = true
                    val requestedGeneration = ++authGeneration
                    showForegroundNotification("Vérification administrateur...")
                    authExecutor.execute {
                        try {
                            if (!AdminAuthManager.verifySession(applicationContext)) {
                                throw IllegalStateException("Session administrateur non valide.")
                            }
                            Handler(Looper.getMainLooper()).post {
                                if (requestedGeneration != authGeneration) return@post
                                authCheckInProgress = false
                                if (xrayRuntime != null || starting) return@post
                                try {
                                    Log.i(TAG, "Session administrateur validée")
                                    startTunnel(outboundJson, false, profileName, "ADMIN")
                                } catch (error: Throwable) {
                                    handleConnectionFailure(error, startId)
                                }
                            }
                        } catch (error: Throwable) {
                            Handler(Looper.getMainLooper()).post {
                                if (requestedGeneration != authGeneration) return@post
                                authCheckInProgress = false
                                handleConnectionFailure(error, startId)
                            }
                        }
                    }
                    return START_NOT_STICKY
                }

                // PAID access remains protected by server-side subscription validation.
                authCheckInProgress = true
                val requestedGeneration = ++authGeneration
                showForegroundNotification("Vérification du compte client...")
                authExecutor.execute {
                    try {
                        val account = ClientAuthManager.verifySession(applicationContext)
                        if (account == null) throw ClientAuthException(401, "Compte client non connecté.")
                        Handler(Looper.getMainLooper()).post {
                            if (requestedGeneration != authGeneration) return@post
                            authCheckInProgress = false
                            if (xrayRuntime != null || starting) return@post
                            try {
                                Log.i(TAG, "Session client validée : " + account.username)
                                startTunnel(outboundJson, false, profileName)
                            } catch (error: Throwable) {
                                handleConnectionFailure(error, startId)
                            }
                        }
                    } catch (error: Throwable) {
                        Handler(Looper.getMainLooper()).post {
                            if (requestedGeneration != authGeneration) return@post
                            authCheckInProgress = false
                            handleConnectionFailure(error, startId)
                        }
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    private fun handleConnectionFailure(error: Throwable, startId: Int) {
        Log.e(TAG, "Connexion refusée ou impossible", error)
        stopTunnel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        showErrorNotification(error.message ?: error.javaClass.simpleName)
        stopSelf(startId)
    }

    private fun failActiveTunnel(message: String) {
        Log.e(TAG, message)
        stopTunnel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        showErrorNotification(message)
        stopSelf()
    }
    private fun startTunnel(outboundJson: String, isFreeAccess: Boolean, profileName: String, accessModeOverride: String? = null) {
        if (starting || xrayRuntime != null) return
        starting = true
        try {
            check(VpnService.prepare(this) == null) { "Autorisation VPN non accordée" }
            Log.i(TAG, "XXX-CORE : validation du profil VMess")
            val xrayConfig = XxxXrayConfigBuilder.buildVmess(outboundJson)
            val outbound = JSONObject(outboundJson)
            val protocolType = outbound.optString("type", "vmess")
            require(protocolType.equals("vmess", ignoreCase = true)) {
                "XXX-CORE v1 prend actuellement VMess en charge uniquement"
            }
            activeProtocolType = protocolType
            broadcastVpnState(protocolType, connected = false, connecting = true)

            Log.i(TAG, "XXX-CORE : création de l'interface TUN")
            val tun = Builder()
                .setSession("XXX-CORE VPN")
                .setMtu(1500)
                .addAddress("10.77.0.1", 30)
                .addAddress("fd77:77::1", 126)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
                .establish() ?: error("Android n'a pas établi l'interface TUN")
            connection?.close()
            connection = tun

            Log.i(TAG, "XXX-CORE : démarrage du moteur Xray VMess")
            val runtime = XxxXrayRuntime(this)
            runtime.start(xrayConfig)
            check(runtime.isRunning()) { "Xray n'est pas actif" }
            xrayRuntime = runtime

            Log.i(TAG, "XXX-CORE : démarrage du pont TUN/SOCKS5")
            val bridge = XxxHevTun2Socks(filesDir)
            bridge.start(tun)
            check(bridge.isRunning()) { "Le pont Hev n'est pas actif" }
            tunBridge = bridge

            pendingOutboundJson = outbound.toString()
            pendingProfileName = profileName
            pendingFreeAccess = isFreeAccess
            pendingAccessMode = accessModeOverride
            connectionReady = false
            scheduleSignedConfigExpiry()
            showForegroundNotification("XXX-CORE actif · attente du trafic bidirectionnel")
            startTrafficMonitoring()

            Log.i(TAG, "XXX-CORE démarré ; validation du trafic en attente")
            broadcastEngineLog(2, "TUN, Xray VMess et pont Hev démarrés ; attente des réponses réseau")
        } catch (error: Throwable) {
            stopTunnel()
            throw error
        } finally {
            starting = false
            Log.i(TAG, "Fin de la procédure XXX-CORE")
        }
    }

    private fun onBidirectionalTrafficConfirmed() {
        if (connectionReady) return
        val bridge = tunBridge ?: return
        val stats = runCatching { bridge.stats() }.getOrNull() ?: return
        val xrayUpload = xrayRuntime?.uplinkBytes() ?: 0L
        val xrayDownload = xrayRuntime?.downlinkBytes() ?: 0L
        // Require real VMess outbound traffic in both directions, not only TUN bridge activity.
        if (stats.txBytes <= 0L || stats.rxBytes <= 0L) return
        if (xrayUpload <= 0L || xrayDownload <= 0L) return
        if (xrayRuntime?.isRunning() != true || bridge.isRunning().not()) return

        connectionReady = true
        val activeOutbound = runCatching { JSONObject(pendingOutboundJson) }.getOrNull()
        if (activeOutbound == null) {
            Log.e(TAG, "Profil actif introuvable après validation du trafic")
            stopTunnel()
            return
        }

        when {
            pendingFreeAccess -> {
                activeFreeVpnSession = true
                FreeVpnTelemetry.start(this, activeOutbound.toString(), pendingProfileName)
            }
            pendingAccessMode == "ADMIN" -> {
                activeFreeVpnSession = false
                ClientPresenceHeartbeat.stop()
            }
            else -> {
                activeFreeVpnSession = false
                ClientPresenceHeartbeat.start(this) {
                    Handler(Looper.getMainLooper()).post {
                        Log.e(TAG, "Session client révoquée : arrêt immédiat du tunnel")
                        stopTunnel()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        showErrorNotification("Session expirée ou révoquée. Reconnecte-toi.")
                        stopSelf()
                    }
                }
            }
        }

        showForegroundNotification("XXX-CORE connecté · " + (pendingAccessMode ?: if (pendingFreeAccess) "FREE" else "PAID"))
        val details = NotificationCenter.createSessionDetails(
            activeOutbound.toString(), pendingProfileName, pendingFreeAccess, pendingAccessMode
        )
        activeNotificationDetails = details
        NotificationCenter.record(this, true, details)
        broadcastVpnState(activeProtocolType, true)
        broadcastEngineLog(2, "Trafic sortant et réponses entrantes confirmés")
        Log.i(TAG, "XXX-CORE : trafic bidirectionnel confirmé")
    }

    private fun broadcastEngineLog(level: Int, message: String) {
        val intent = Intent(ACTION_ENGINE_LOG).apply {
            setPackage(packageName)
            putExtra(EXTRA_LOG_LEVEL, level)
            putExtra(EXTRA_LOG_MESSAGE, message.take(240))
        }
        sendBroadcast(intent)
    }

    private fun broadcastVpnState(protocolType: String, connected: Boolean, connecting: Boolean = false) {
        val protocolName = when (protocolType.lowercase()) {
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
            "direct" -> "Direct"
            else -> protocolType.uppercase().ifBlank { "Inconnu" }
        }
        sendBroadcast(Intent(ACTION_VPN_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_PROTOCOL_NAME, protocolName)
            putExtra(EXTRA_VPN_CONNECTED, connected)
            putExtra(EXTRA_VPN_CONNECTING, connecting)
        })
    }

    private fun trafficProtocolId(protocol: String): String {
        return when (protocol.trim().lowercase().replace('-', '_').replace(' ', '_')) {
            "vmess" -> "vmess"
            "vless" -> "vless"
            "trojan" -> "trojan"
            "shadowsocks", "ss" -> "shadowsocks"
            "hysteria", "hysteria2" -> "hysteria2"
            "tuic" -> "tuic"
            "openvpn" -> "openvpn"
            "ssh" -> "ssh"
            "udp_custom", "udpcustom" -> "udp_custom"
            "udp_request", "udp_requests", "udprequest", "udprequests" -> "udp_requests"
            "zivudp" -> "zivudp"
            "socks" -> "socks"
            "http" -> "http"
            "wireguard" -> "wireguard"
            "direct" -> "direct"
            else -> "unknown"
        }
    }

    private fun trafficUploadKey(protocolId: String) =
        "${PROTOCOL_TRAFFIC_PREFIX}${protocolId}_upload"

    private fun trafficDownloadKey(protocolId: String) =
        "${PROTOCOL_TRAFFIC_PREFIX}${protocolId}_download"

    private fun startTrafficMonitoring() {
        val prefs = getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE)
        val protocolId = trafficProtocolId(activeProtocolType)
        val uploadKey = trafficUploadKey(protocolId)
        val downloadKey = trafficDownloadKey(protocolId)
        val hadProtocolUpload = prefs.contains(uploadKey)
        val hadProtocolDownload = prefs.contains(downloadKey)

        // Prepare persistent independent counters for every protocol, including
        // engines not integrated yet. Switching protocols never resets another.
        val editor = prefs.edit()
        KNOWN_TRAFFIC_PROTOCOLS.forEach { id ->
            val upKey = trafficUploadKey(id)
            val downKey = trafficDownloadKey(id)
            if (!prefs.contains(upKey)) editor.putLong(upKey, 0L)
            if (!prefs.contains(downKey)) editor.putLong(downKey, 0L)
        }

        // Preserve the historical global totals as the VMess counter on upgrade:
        // VMess is the only currently connected engine in this service.
        if (protocolId == "vmess" && !hadProtocolUpload && prefs.contains(LEGACY_TOTAL_UPLOAD)) {
            editor.putLong(uploadKey, prefs.getLong(LEGACY_TOTAL_UPLOAD, 0L).coerceAtLeast(0L))
        }
        if (protocolId == "vmess" && !hadProtocolDownload && prefs.contains(LEGACY_TOTAL_DOWNLOAD)) {
            editor.putLong(downloadKey, prefs.getLong(LEGACY_TOTAL_DOWNLOAD, 0L).coerceAtLeast(0L))
        }
        editor.apply()

        trafficBaseUpload = prefs.getLong(uploadKey, 0L).coerceAtLeast(0L)
        trafficBaseDownload = prefs.getLong(downloadKey, 0L).coerceAtLeast(0L)
        lastUploadBytes = 0L
        lastDownloadBytes = 0L
        lastStatsAt = System.currentTimeMillis()
        trafficMonitoring = true
        bridgeFailurePosted = false
        trafficHandler.removeCallbacks(trafficPoll)
        Log.i(TAG, "Compteurs XXX-CORE activés pour $protocolId")
        collectTrafficStats()
    }

    private fun collectTrafficStats() {
        if (!trafficMonitoring) return
        val bridge = tunBridge
        if (bridge == null || !bridge.isRunning()) {
            broadcastTrafficStats(trafficBaseUpload, trafficBaseDownload, 0L, 0L, false, false)
            if (bridge != null && !bridgeFailurePosted) {
                bridgeFailurePosted = true
                Log.e(TAG, "Le pont Hev s'est arrêté pendant la session VPN")
                mainHandler.post {
                    if (tunBridge === bridge && !bridge.isRunning()) {
                        failActiveTunnel("Le pont réseau Hev s'est arrêté. Consulte les diagnostics.")
                    }
                }
            }
            if (trafficMonitoring) trafficHandler.postDelayed(trafficPoll, 1000L)
            return
        }

        try {
            val stats = bridge.stats()
            val upload = stats.txBytes.coerceAtLeast(0L)
            val download = stats.rxBytes.coerceAtLeast(0L)
            val now = System.currentTimeMillis()

            // Diagnose the complete TUN -> Hev -> Xray -> VMess path without
            // exposing profile credentials or logging every polling interval.
            if (now - lastPipelineDiagnosticAt >= 3_000L) {
                lastPipelineDiagnosticAt = now
                val xrayUp = runCatching { xrayRuntime?.uplinkBytes() ?: 0L }
                    .getOrElse { -1L }
                val xrayDown = runCatching { xrayRuntime?.downlinkBytes() ?: 0L }
                    .getOrElse { -1L }
                val xrayAlive = runCatching { xrayRuntime?.isRunning() == true }
                    .getOrDefault(false)
                Log.i(
                    TAG,
                    "PIPELINE_DIAG hev_tx_packets=${stats.txPackets} hev_tx_bytes=$upload " +
                        "hev_rx_packets=${stats.rxPackets} hev_rx_bytes=$download " +
                        "xray_up_bytes=$xrayUp xray_down_bytes=$xrayDown " +
                        "xray_running=$xrayAlive hev_running=${bridge.isRunning()} " +
                        "vpn_confirmed=$connectionReady"
                )
            }
            val elapsed = (now - lastStatsAt).coerceAtLeast(1L)
            val uploadRate = ((upload - lastUploadBytes).coerceAtLeast(0L) * 1000L) / elapsed
            val downloadRate = ((download - lastDownloadBytes).coerceAtLeast(0L) * 1000L) / elapsed
            lastUploadBytes = upload
            lastDownloadBytes = download
            lastStatsAt = now

            val uploadTotal = trafficBaseUpload + upload
            val downloadTotal = trafficBaseDownload + download
            getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit()
                .putLong(trafficUploadKey(trafficProtocolId(activeProtocolType)), uploadTotal)
                .putLong(trafficDownloadKey(trafficProtocolId(activeProtocolType)), downloadTotal)
                .apply()
            broadcastTrafficStats(uploadTotal, downloadTotal, uploadRate, downloadRate, true, connectionReady)

            if (!connectionReady) onBidirectionalTrafficConfirmed()
        } catch (error: Throwable) {
            Log.w(TAG, "Lecture des statistiques Hev impossible", error)
            broadcastTrafficStats(trafficBaseUpload, trafficBaseDownload, 0L, 0L, false, connectionReady)
        }

        if (trafficMonitoring) trafficHandler.postDelayed(trafficPoll, 1000L)
    }

    private fun broadcastTrafficStats(
        uploadTotal: Long,
        downloadTotal: Long,
        uploadRate: Long,
        downloadRate: Long,
        available: Boolean,
        active: Boolean
    ) {
        val intent = Intent(ACTION_TRAFFIC_STATS).apply {
            setPackage(packageName)
            putExtra(EXTRA_UPLOAD_TOTAL, uploadTotal)
            putExtra(EXTRA_DOWNLOAD_TOTAL, downloadTotal)
            putExtra(EXTRA_UPLOAD_RATE, uploadRate)
            putExtra(EXTRA_DOWNLOAD_RATE, downloadRate)
            putExtra(EXTRA_TRAFFIC_AVAILABLE, available)
            putExtra(EXTRA_VPN_ACTIVE, active)
        }
        sendBroadcast(intent)
    }

    private fun stopTrafficMonitoring() {
        if (!trafficMonitoring) return
        trafficHandler.removeCallbacks(trafficPoll)
        val bridge = tunBridge
        val stats = runCatching { bridge?.stats() }.getOrNull()
        if (stats != null) {
            val uploadTotal = trafficBaseUpload + stats.txBytes.coerceAtLeast(0L)
            val downloadTotal = trafficBaseDownload + stats.rxBytes.coerceAtLeast(0L)
            getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit()
                .putLong(trafficUploadKey(trafficProtocolId(activeProtocolType)), uploadTotal)
                .putLong(trafficDownloadKey(trafficProtocolId(activeProtocolType)), downloadTotal)
                .apply()
            broadcastTrafficStats(uploadTotal, downloadTotal, 0L, 0L, true, false)
        } else {
            broadcastTrafficStats(trafficBaseUpload, trafficBaseDownload, 0L, 0L, false, false)
        }
        trafficMonitoring = false
        Log.i(TAG, "Compteurs XXX-CORE arrêtés")
    }

    private fun scheduleSignedConfigExpiry() {
        expiryHandler.removeCallbacks(configExpiryTask)
        val expiry = signedConfigExpiresAt
        if (expiry <= 0L) return

        val remainingSeconds = expiry - System.currentTimeMillis() / 1000L
        if (remainingSeconds <= 0L) {
            expiryHandler.post(configExpiryTask)
            return
        }

        val delayMillis = if (remainingSeconds > Long.MAX_VALUE / 1000L) {
            Long.MAX_VALUE
        } else {
            remainingSeconds * 1000L
        }
        expiryHandler.postDelayed(configExpiryTask, delayMillis)
    }

    private fun stopTunnel() {
        expiryHandler.removeCallbacks(configExpiryTask)
        signedConfigExpiresAt = 0L
        activeNotificationDetails?.let { NotificationCenter.record(this, false, it) }
        activeNotificationDetails = null

        ClientPresenceHeartbeat.stop()
        if (activeFreeVpnSession) {
            FreeVpnTelemetry.stop(this)
            activeFreeVpnSession = false
        }

        Log.i(TAG, "Arrêt du moteur XXX-CORE")
        activeLogSession = 0L
        connectionReady = false
        broadcastVpnState("", false)
        stopTrafficMonitoring()

        try {
            tunBridge?.close()
        } catch (error: Throwable) {
            Log.e(TAG, "Erreur fermeture pont Hev", error)
        }
        tunBridge = null

        try {
            xrayRuntime?.close()
        } catch (error: Throwable) {
            Log.e(TAG, "Erreur fermeture Xray", error)
        }
        xrayRuntime = null
        closeTun()
        pendingOutboundJson = ""
        activeProtocolType = ""
        Log.i(TAG, "Moteur XXX-CORE arrêté")
    }

    private fun createNotification(
        message: String,
        ongoing: Boolean = true
    ): Notification {

        val manager =
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "XXX-CORE VPN",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("XXX-CORE VPN")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setOngoing(ongoing)
            .build()
    }

    private fun showForegroundNotification(message: String) {

        val notification = createNotification(message)

        startForeground(NOTIFICATION_ID, notification)

        Log.i(TAG, "Notification : $message")
    }

    private fun showErrorNotification(message: String) {

        val manager =
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        manager.notify(
            NOTIFICATION_ID,
            createNotification("Échec VPN : $message", false)
        )
    }

    private fun closeTun() {
        Log.i(TAG, "Fermeture de l'interface TUN")
        try {
            connection?.close()
        } catch (error: Throwable) {
            Log.e(TAG, "Erreur fermeture TUN", error)
        }
        connection = null
    }

    override fun onRevoke() {
        Log.w(TAG, "Autorisation VPN révoquée par Android")
        failActiveTunnel("Autorisation VPN révoquée par Android.")
        super.onRevoke()
    }

    override fun onDestroy() {
        Log.i(TAG, "Service VPN détruit")
        // Invalidate any authentication callback still waiting on the network.
        // A late response must never restart the tunnel after this service dies.
        authGeneration++
        authCheckInProgress = false
        ClientPresenceHeartbeat.stop()
        stopTunnel()
        authExecutor.shutdownNow()
        trafficThread.quitSafely()
        super.onDestroy()
    }
}

