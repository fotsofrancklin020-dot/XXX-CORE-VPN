
package com.frankdev.xxxcorevpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.IpPrefix
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import java.util.concurrent.Executors
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.net.InetAddress
import org.json.JSONArray
import org.json.JSONObject

import io.throneproj.mobile.Mobile
import io.throneproj.mobile.SetupOptions
import io.throneproj.mobile.StartOptions
import io.throneproj.mobile.Instance
import io.throneproj.mobile.LogSink
import io.throneproj.mobile.RoutePrefix
import io.throneproj.mobile.RoutePrefixIterator
import io.throneproj.mobile.StringIterator
import io.throneproj.mobile.TunOptions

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

    private var throneWorkingDir: File? = null
    private var throneTempDir: File? = null
    private var connection: ParcelFileDescriptor? = null
    private var instance: Instance? = null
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
            (instance != null || nativeUdpEngine != null)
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
    private var trafficInstance: Instance? = null
    private var trafficBaseUpload = 0L
    private var trafficBaseDownload = 0L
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

                if (instance != null || nativeUdpEngine != null || starting || authCheckInProgress) {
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
                                if (instance != null || nativeUdpEngine != null || starting) return@post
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
                            if (instance != null || starting) return@post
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

        if (starting || instance != null || nativeUdpEngine != null) return

        starting = true

        try {

            Log.i(TAG, "Étape 1 : vérification de l'autorisation VPN")

            if (VpnService.prepare(this) != null) {
                error("Autorisation VPN non accordée")
            }

            Log.i(TAG, "Étape 1 terminée")

            val nativeConfig = JSONObject(outboundJson)
            if (nativeConfig.optString("type").equals("xxx-core-udp", ignoreCase = true)) {
                Log.i(TAG, "Démarrage du moteur XXX-CORE UDP natif")
                showForegroundNotification("Connexion XXX-CORE UDP...")
                val native = NativeUdpEngine(this)
                nativeUdpEngine = native
                try {
                    native.start(nativeConfig)
                    if (!native.isRunning()) throw IllegalStateException(native.lastError().ifBlank { "Le tunnel natif ne fonctionne pas." })
                    scheduleSignedConfigExpiry()
                    if (isFreeAccess) {
                        activeFreeVpnSession = true
                        FreeVpnTelemetry.start(this, nativeConfig.toString(), profileName)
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
                    val details = NotificationCenter.createSessionDetails(nativeConfig.toString(), profileName, isFreeAccess, accessModeOverride)
                    activeNotificationDetails = details
                    NotificationCenter.record(this, true, details)
                    broadcastVpnState("xxx-core-udp", true)
                    Log.i(TAG, "Handshake terminé ; tunnel TUN/QUIC actif")
                    return
                } catch (error: Throwable) {
                    nativeUdpEngine = null
                    try { native.stop() } catch (_: Throwable) {}
                    throw error
                }
            }

            Log.i(TAG, "Étape 2 : préparation des répertoires")

            throneWorkingDir = File(filesDir, "throne")
            throneTempDir = File(cacheDir, "throne")

            throneWorkingDir!!.mkdirs()
            throneTempDir!!.mkdirs()

            Log.i(TAG, "Étape 2 terminée")

            Log.i(TAG, "Étape 3 : initialisation de ThroneCore")

            val setup = SetupOptions().apply {
                basePath = filesDir.absolutePath
                workingPath = throneWorkingDir!!.absolutePath
                tempPath = throneTempDir!!.absolutePath
                logMaxLines = 300
                debug = false
            }

            Mobile.setup(setup)

            installEngineLogSink()

            Log.i(TAG, "Étape 3 terminée")

            Log.i(TAG, "Étape 4 : construction de la configuration")

            val coreConfig = buildCoreConfig(outboundJson)

            Log.i(TAG, "Étape 4 terminée")

            Log.i(TAG, "Étape 5 : création des options du moteur")

            val startOptions = StartOptions()
            startOptions.setCoreConfig(coreConfig)

            Log.i(TAG, "Étape 5 terminée")

            Log.i(TAG, "Étape 6 : création de l'instance ThroneCore")

            val engine = Mobile.newInstance(
                AndroidPlatform(this),
                startOptions
            )

            Log.i(TAG, "Étape 6 terminée")

            try {

                Log.i(TAG, "Étape 7 : lancement du moteur VPN")
                showForegroundNotification("Démarrage du moteur VPN...")

                engine.start()

                Log.i(TAG, "Étape 7 terminée : moteur démarré")

                instance = engine
                scheduleSignedConfigExpiry()
                val activeOutbound = JSONObject(coreConfig)
                    .getJSONArray("outbounds").getJSONObject(0)
                val protocolType = activeOutbound.optString("type", "unknown")

                if (isFreeAccess) {
                    activeFreeVpnSession = true
                    FreeVpnTelemetry.start(this, activeOutbound.toString(), profileName)
                } else if (accessModeOverride == "ADMIN") {
                    // ADMIN sessions are validated by AdminAuthManager before the tunnel starts.
                    // Never run the paid-client heartbeat for an administrator session.
                    activeFreeVpnSession = false
                    ClientPresenceHeartbeat.stop()
                } else {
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
                showForegroundNotification("Moteur VPN démarré · ${accessModeOverride ?: if (isFreeAccess) "FREE" else "PAID"}")
                startTrafficMonitoring(engine)

                // Record only after engine.start() and foreground setup succeeded.
                val notificationDetails = NotificationCenter.createSessionDetails(
                    activeOutbound.toString(), profileName, isFreeAccess, accessModeOverride
                )
                activeNotificationDetails = notificationDetails
                NotificationCenter.record(this, true, notificationDetails)
                broadcastVpnState(protocolType, true)

            } catch (e: Throwable) {

                Log.e(TAG, "Erreur pendant engine.start()", e)

                try {
                    engine.close()
                } catch (closeError: Throwable) {
                    Log.e(TAG, "Erreur fermeture moteur", closeError)
                }

                throw e
            }

        } finally {
            starting = false
            Log.i(TAG, "Fin de la procédure de démarrage")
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
        trafficInstance = null
        trafficMonitoring = true
        trafficHandler.removeCallbacks(trafficPoll)
        Log.i(TAG, "Compteurs XXX-CORE UDP natifs activés")
        collectTrafficStats()
    }
    private fun startTrafficMonitoring(engine: Instance) {
        val prefs = getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE)
        trafficBaseUpload = prefs.getLong(PREF_TOTAL_UPLOAD, 0L).coerceAtLeast(0L)
        trafficBaseDownload = prefs.getLong(PREF_TOTAL_DOWNLOAD, 0L).coerceAtLeast(0L)
        trafficInstance = engine
        trafficMonitoring = true
        trafficHandler.removeCallbacks(trafficPoll)
        Log.i(TAG, "Compteurs de trafic VPN activés")
        collectTrafficStats()
    }

    private fun collectTrafficStats() {
        if (!trafficMonitoring) return
        val native = nativeTrafficEngine
        if (native != null) {
            val upload = native.uploadBytes().coerceAtLeast(0L)
            val download = native.downloadBytes().coerceAtLeast(0L)
            val uploadTotal = trafficBaseUpload + upload
            val downloadTotal = trafficBaseDownload + download
            getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit().putLong(PREF_TOTAL_UPLOAD, uploadTotal).putLong(PREF_TOTAL_DOWNLOAD, downloadTotal).apply()
            broadcastTrafficStats(uploadTotal, downloadTotal, upload, download, true, true)
            if (!native.isRunning()) {
                Log.e(TAG, "Moteur XXX-CORE UDP arrêté : " + native.lastError())
                stopTunnel()
                return
            }
            if (trafficMonitoring) trafficHandler.postDelayed(trafficPoll, 1000L)
            return
        }
        val engine = trafficInstance ?: return

        try {
            val snapshot = engine.status()
            if (snapshot.getTrafficAvailable()) {
                val uploadTotal = (trafficBaseUpload + snapshot.getUplinkTotal()).coerceAtLeast(0L)
                val downloadTotal = (trafficBaseDownload + snapshot.getDownlinkTotal()).coerceAtLeast(0L)
                getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit()
                    .putLong(PREF_TOTAL_UPLOAD, uploadTotal)
                    .putLong(PREF_TOTAL_DOWNLOAD, downloadTotal)
                    .apply()
                broadcastTrafficStats(uploadTotal, downloadTotal,
                    snapshot.getUplink().coerceAtLeast(0L),
                    snapshot.getDownlink().coerceAtLeast(0L), true, true)
            } else {
                broadcastTrafficStats(trafficBaseUpload, trafficBaseDownload, 0L, 0L, false, true)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Lecture des statistiques ThroneCore impossible", e)
            broadcastTrafficStats(trafficBaseUpload, trafficBaseDownload, 0L, 0L, false, true)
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

        val native = nativeTrafficEngine
        if (native != null) {
            val up = trafficBaseUpload + native.uploadBytes().coerceAtLeast(0L)
            val down = trafficBaseDownload + native.downloadBytes().coerceAtLeast(0L)
            getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit().putLong(PREF_TOTAL_UPLOAD, up).putLong(PREF_TOTAL_DOWNLOAD, down).apply()
            broadcastTrafficStats(up, down, 0L, 0L, true, false)
            nativeTrafficEngine = null
        }
        val engine = trafficInstance
        if (engine != null) {
            try {
                val snapshot = engine.status()
                if (snapshot.getTrafficAvailable()) {
                    val uploadTotal = (trafficBaseUpload + snapshot.getUplinkTotal()).coerceAtLeast(0L)
                    val downloadTotal = (trafficBaseDownload + snapshot.getDownlinkTotal()).coerceAtLeast(0L)
                    getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE).edit()
                        .putLong(PREF_TOTAL_UPLOAD, uploadTotal)
                        .putLong(PREF_TOTAL_DOWNLOAD, downloadTotal)
                        .apply()
                    broadcastTrafficStats(uploadTotal, downloadTotal,
                        snapshot.getUplink().coerceAtLeast(0L),
                        snapshot.getDownlink().coerceAtLeast(0L), true, false)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Dernier relevé du trafic impossible", e)
            }
        }

        trafficMonitoring = false
        trafficInstance = null
        val prefs = getSharedPreferences(TRAFFIC_PREFS, MODE_PRIVATE)
        broadcastTrafficStats(
            prefs.getLong(PREF_TOTAL_UPLOAD, trafficBaseUpload),
            prefs.getLong(PREF_TOTAL_DOWNLOAD, trafficBaseDownload),
            0L, 0L, true, false
        )
        Log.i(TAG, "Compteurs de trafic VPN arrêtés")
    }

    /**
     * Connecte les journaux réels de ThroneCore
     * à l'application XXX-CORE VPN.
     */
    private fun installEngineLogSink() {

        val session = ++logSessionCounter
        activeLogSession = session

        Mobile.setLogSink(object : LogSink {

            override fun write(level: Int, message: String) {

                if (activeLogSession != session) return

                val safeMessage = sanitizeEngineLog(message)

                if (safeMessage.isBlank()) return

                val intent = Intent(ACTION_ENGINE_LOG).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_LOG_LEVEL, level)
                    putExtra(EXTRA_LOG_MESSAGE, safeMessage)
                }

                sendBroadcast(intent)
            }
        })

        Log.i(TAG, "Collecteur de journaux VPN activé")
    }

    /**
     * Masque les données sensibles avant transmission
     * des événements vers l'interface de l'application.
     */
    private fun sanitizeEngineLog(raw: String): String {

        val line = raw.trim()

        if (line.isEmpty()) return ""

        val sensitivePattern = Regex(
            """(?i)(uuid|password|passwd|token|secret|private[_-]?key|authorization|\busername\b)"""
        )

        if (
            sensitivePattern.containsMatchIn(line) ||
            (line.startsWith("{") && line.contains(":"))
        ) {
            return "Détail technique masqué pour protéger la configuration"
        }

        val withoutEngineName = line
            .replace(Regex("(?i)Throne\\s*Core"), "service VPN")
            .replace(Regex("(?i)ThroneCore"), "service VPN")

        val withoutUuid = withoutEngineName.replace(
            Regex(
                """(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b"""
            ),
            "[identifiant masqué]"
        )

        return withoutUuid.take(240)
    }

    private fun buildCoreConfig(outboundJson: String): String {

        Log.i(TAG, "Analyse de la configuration proxy")

        val proxy = JSONObject(outboundJson)

        require(proxy.has("type")) {
            "Type de protocole absent"
        }

        require(proxy.has("server") && proxy.has("server_port")) {
            "Adresse ou port du serveur absent"
        }

        proxy.put("tag", "proxy")

        val tun = JSONObject().apply {
            put("type", "tun")
            put("tag", "tun-in")
            put("interface_name", "xxxcore")
            put("address", JSONArray().apply {
                put("172.19.0.1/30")
                put("fdfe:dcba:9876::1/126")
            })
            put("mtu", 1500)
            put("auto_route", true)
            put("strict_route", false)
            put("dns_mode", "hijack")
            put("dns_address", JSONArray().apply {
                put("1.1.1.1")
                put("8.8.8.8")
            })
        }

        val direct = JSONObject().apply {
            put("type", "direct")
            put("tag", "direct")
        }

        val dns = JSONObject().apply {
            put("servers", JSONArray().put(
                JSONObject().apply {
                    put("type", "udp")
                    put("tag", "dns")
                    put("server", "1.1.1.1")
                }
            ))
            put("final", "dns")
        }

        val route = JSONObject().apply {
            put("final", "proxy")
        }

        return JSONObject().apply {
            put("log", JSONObject().put("level", "info"))
            put("dns", dns)
            put("inbounds", JSONArray().put(tun))
            put("outbounds", JSONArray().apply {
                put(proxy)
                put(direct)
            })
            put("route", route)
        }.toString()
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

        // Keep local connection history independent from the current login preference.
        activeNotificationDetails?.let { NotificationCenter.record(this, false, it) }
        activeNotificationDetails = null

        // Stop presence without mixing FREE sessions into paid subscription state.
        ClientPresenceHeartbeat.stop()
        if (activeFreeVpnSession) {
            FreeVpnTelemetry.stop(this)
            activeFreeVpnSession = false
        }

        Log.i(TAG, "Arrêt du tunnel VPN")

        activeLogSession = 0L
        broadcastVpnState("", false)
        stopTrafficMonitoring()

        try {
            nativeUdpEngine?.stop()
        } catch (e: Throwable) {
            Log.e(TAG, "Erreur fermeture XXX-CORE UDP natif", e)
        }
        nativeUdpEngine = null
        nativeTrafficEngine = null

        try {
            Mobile.setLogSink(null)
        } catch (e: Throwable) {
            Log.w(TAG, "Impossible de désactiver le collecteur de journaux", e)
        }

        try {
            instance?.close()
        } catch (e: Throwable) {
            Log.e(TAG, "Erreur pendant la fermeture du moteur", e)
        }

        instance = null
        closeTun()

        Log.i(TAG, "Tunnel VPN arrêté")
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

    fun openTun(options: TunOptions): Int {

        Log.i(TAG, "Création de l'interface TUN demandée")

        if (prepare(this) != null) {
            error("VPN permission not granted")
        }

        showForegroundNotification("Création de l'interface VPN...")

        val builder = Builder()
            .setSession("XXX-CORE VPN")
            .setMtu(options.getMTU())

        options.getInet4Address().forEach {
            builder.addAddress(it.address(), it.prefix())
        }

        options.getInet6Address().forEach {
            builder.addAddress(it.address(), it.prefix())
        }

        if (options.getAutoRoute()) {

            if (options.getDNSMode().value != Mobile.DNSModeDisabled) {
                options.getDNSServerAddress().toList().forEach {
                    builder.addDnsServer(it)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {

                val ipv4 = options.getInet4RouteAddress()

                if (ipv4.hasNext()) {
                    ipv4.forEach {
                        builder.addRoute(it.address(), it.prefix())
                    }
                } else if (options.getInet4Address().hasNext()) {
                    builder.addRoute("0.0.0.0", 0)
                }

                val ipv6 = options.getInet6RouteAddress()

                if (ipv6.hasNext()) {
                    ipv6.forEach {
                        builder.addRoute(it.address(), it.prefix())
                    }
                } else if (options.getInet6Address().hasNext()) {
                    builder.addRoute("::", 0)
                }

                options.getInet4RouteExcludeAddress().forEach {
                    val address = InetAddress.getByName(it.address())
                    if (!address.isLoopbackAddress) {
                        builder.excludeRoute(
                            IpPrefix(address, it.prefix())
                        )
                    }
                }

                options.getInet6RouteExcludeAddress().forEach {
                    val address = InetAddress.getByName(it.address())
                    if (!address.isLoopbackAddress) {
                        builder.excludeRoute(
                            IpPrefix(address, it.prefix())
                        )
                    }
                }

            } else {

                options.getInet4RouteRange().forEach {
                    builder.addRoute(it.address(), it.prefix())
                }

                options.getInet6RouteRange().forEach {
                    builder.addRoute(it.address(), it.prefix())
                }
            }
        }

        val includePackages = options.getIncludePackage()

        if (includePackages.hasNext()) {

            val added = includePackages.toList().count {
                try {
                    builder.addAllowedApplication(it)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                }
            }

            if (added == 0) {
                builder.addAllowedApplication(packageName)
            }
        }

        options.getExcludePackage().toList().forEach {
            try {
                builder.addDisallowedApplication(it)
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(TAG, "Package exclu introuvable : $it")
            }
        }

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            options.isHTTPProxyEnabled()
        ) {
            builder.setHttpProxy(
                ProxyInfo.buildDirectProxy(
                    options.getHTTPProxyServer(),
                    options.getHTTPProxyServerPort(),
                    options.getHTTPProxyBypassDomain().toList()
                        .filter { it.isNotBlank() }
                )
            )
        }

        Log.i(TAG, "Établissement de l'interface TUN")

        val tun = builder.establish()
            ?: error("Unable to establish VPN interface")

        connection?.close()
        connection = tun

        Log.i(TAG, "Interface TUN établie avec succès")

        return tun.fd
    }

    fun closeTun() {

        Log.i(TAG, "Fermeture de l'interface TUN")

        try {
            connection?.close()
        } catch (e: Throwable) {
            Log.e(TAG, "Erreur fermeture TUN", e)
        }

        connection = null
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

private inline fun RoutePrefixIterator.forEach(
    block: (RoutePrefix) -> Unit
) {
    while (hasNext()) {
        block(next())
    }
}

private fun StringIterator.toList(): List<String> {
    val values = ArrayList<String>()

    while (hasNext()) {
        values.add(next())
    }

    return values
}
