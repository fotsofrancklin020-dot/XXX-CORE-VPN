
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
import android.util.Log
import org.json.JSONObject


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

        private const val TRAFFIC_PREFS = "xxx_core_traffic"
        private const val PREF_TOTAL_UPLOAD = "total_upload"
        private const val PREF_TOTAL_DOWNLOAD = "total_download"

        private const val CHANNEL_ID = "xxxcore_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "XXXCORE-VPN"
    }

    private var nativeUdpEngine: NativeUdpEngine? = null
    private var nativeTrafficEngine: NativeUdpEngine? = null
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
            (nativeUdpEngine != null)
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
    // Native counters are cumulative totals; keep the previous sample to derive real per-second rates.
    private var lastNativeUpload = 0L
    private var lastNativeDownload = 0L
    @Volatile
    private var trafficMonitoring = false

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

                if (nativeUdpEngine != null || starting || authCheckInProgress) {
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
                                if (nativeUdpEngine != null || starting) return@post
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
                            if (nativeUdpEngine != null || starting) return@post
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
    private fun startTunnel(outboundJson: String, isFreeAccess: Boolean, profileName: String, accessModeOverride: String? = null) {
        if (starting || nativeUdpEngine != null) return
        starting = true
        try {
            check(VpnService.prepare(this) == null) { "Autorisation VPN non accordée" }
            val config = JSONObject(outboundJson)
            require(config.optString("type").equals("xxx-core-udp", ignoreCase = true)) {
                "Protocole incompatible : le moteur actuel attend xxx-core-udp. " +
                    "Les profils HTTP Custom « UDP Custom » ne sont pas encore pris en charge."
            }
            showForegroundNotification("Connexion XXX-CORE UDP...")
            val native = NativeUdpEngine(this)
            nativeUdpEngine = native
            try {
                native.start(config)
                check(native.isRunning()) { native.lastError().ifBlank { "Le tunnel XXX-CORE UDP ne fonctionne pas." } }
                scheduleSignedConfigExpiry()
                if (isFreeAccess) {
                    activeFreeVpnSession = true
                    FreeVpnTelemetry.start(this, config.toString(), profileName)
                } else if (accessModeOverride == "ADMIN") {
                    activeFreeVpnSession = false
                    ClientPresenceHeartbeat.stop()
                } else {
                    activeFreeVpnSession = false
                    ClientPresenceHeartbeat.start(this) {
                        Handler(Looper.getMainLooper()).post {
                            Log.e(TAG, "Session client révoquée : arrêt du tunnel natif")
                            stopTunnel()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            showErrorNotification("Session expirée ou révoquée. Reconnecte-toi.")
                            stopSelf()
                        }
                    }
                }
                showForegroundNotification("XXX-CORE UDP démarré")
                startNativeTrafficMonitoring(native)
                val details = NotificationCenter.createSessionDetails(config.toString(), profileName, isFreeAccess, accessModeOverride)
                activeNotificationDetails = details
                NotificationCenter.record(this, true, details)
                broadcastVpnState("xxx-core-udp", true)
                Log.i(TAG, "[XXX-CORE UDP] Handshake terminé ; moteur natif actif")
            } catch (error: Throwable) {
                nativeUdpEngine = null
                runCatching { native.stop() }
                throw error
            }
        } finally {
            starting = false
            Log.i(TAG, "Fin du démarrage XXX-CORE UDP")
        }
    }

    private fun broadcastVpnState(protocolType: String, connected: Boolean) {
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
            "xxx-core-udp" -> "XXX-CORE UDP"
            else -> protocolType.uppercase().ifBlank { "Inconnu" }
        }
        sendBroadcast(Intent(ACTION_VPN_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_PROTOCOL_NAME, protocolName)
            putExtra(EXTRA_VPN_CONNECTED, connected)
        })
    }

    private fun startNativeTrafficMonitoring(engine: NativeUdpEngine) {
        val prefs = getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE)
        trafficBaseUpload = prefs.getLong(PREF_TOTAL_UPLOAD, 0L).coerceAtLeast(0L)
        trafficBaseDownload = prefs.getLong(PREF_TOTAL_DOWNLOAD, 0L).coerceAtLeast(0L)
        nativeTrafficEngine = engine
        lastNativeUpload = 0L
        lastNativeDownload = 0L
        trafficMonitoring = true
        trafficHandler.removeCallbacks(trafficPoll)
        Log.i(TAG, "Compteurs XXX-CORE UDP natifs activés")
        collectTrafficStats()
    }
    private fun collectTrafficStats() {
        if (!trafficMonitoring) return
        val native = nativeTrafficEngine ?: return
        val upload = native.uploadBytes().coerceAtLeast(0L)
        val download = native.downloadBytes().coerceAtLeast(0L)
        val uploadTotal = trafficBaseUpload + upload
        val downloadTotal = trafficBaseDownload + download
        // Convert cumulative native byte counters into deltas for this polling interval.
        // Counter rollback (e.g. engine restart) is treated as a fresh baseline, never a negative rate.
        val uploadRate = if (upload >= lastNativeUpload) upload - lastNativeUpload else upload
        val downloadRate = if (download >= lastNativeDownload) download - lastNativeDownload else download
        lastNativeUpload = upload
        lastNativeDownload = download
        getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit()
            .putLong(PREF_TOTAL_UPLOAD, uploadTotal)
            .putLong(PREF_TOTAL_DOWNLOAD, downloadTotal).apply()
        broadcastTrafficStats(uploadTotal, downloadTotal, uploadRate, downloadRate, true, true)
        if (!native.isRunning()) {
            Log.e(TAG, "Moteur XXX-CORE UDP arrêté : " + native.lastError())
            stopTunnel()
            return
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
        nativeTrafficEngine?.let { native ->
            val up = trafficBaseUpload + native.uploadBytes().coerceAtLeast(0L)
            val down = trafficBaseDownload + native.downloadBytes().coerceAtLeast(0L)
            getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit()
                .putLong(PREF_TOTAL_UPLOAD, up).putLong(PREF_TOTAL_DOWNLOAD, down).apply()
            broadcastTrafficStats(up, down, 0L, 0L, true, false)
        }
        nativeTrafficEngine = null
        trafficMonitoring = false
        val prefs = getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE)
        broadcastTrafficStats(prefs.getLong(PREF_TOTAL_UPLOAD, trafficBaseUpload),
            prefs.getLong(PREF_TOTAL_DOWNLOAD, trafficBaseDownload), 0L, 0L, true, false)
        Log.i(TAG, "Compteurs XXX-CORE UDP arrêtés")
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
        Log.i(TAG, "Arrêt du tunnel XXX-CORE UDP")
        broadcastVpnState("", false)
        stopTrafficMonitoring()
        try { nativeUdpEngine?.stop() }
        catch (error: Throwable) { Log.e(TAG, "Erreur fermeture XXX-CORE UDP", error) }
        nativeUdpEngine = null
        nativeTrafficEngine = null
        Log.i(TAG, "Tunnel XXX-CORE UDP arrêté")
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

