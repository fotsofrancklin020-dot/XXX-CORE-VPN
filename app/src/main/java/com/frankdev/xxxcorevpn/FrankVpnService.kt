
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
import java.net.Inet4Address
import java.net.Inet6Address
import java.math.BigInteger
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
            instance != null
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

                if (instance != null || starting || authCheckInProgress) {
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
                                if (instance != null || starting) return@post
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

        if (starting || instance != null) return

        starting = true

        try {

            Log.i(TAG, "Étape 1 : vérification de l'autorisation VPN")

            if (VpnService.prepare(this) != null) {
                error("Autorisation VPN non accordée")
            }

            Log.i(TAG, "Étape 1 terminée")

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
            else -> protocolType.uppercase().ifBlank { "Inconnu" }
        }
        sendBroadcast(Intent(ACTION_VPN_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_PROTOCOL_NAME, protocolName)
            putExtra(EXTRA_VPN_CONNECTED, connected)
        })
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
        Log.i(TAG, "Création TUN · Android ${Build.VERSION.SDK_INT}")
        if (prepare(this) != null) error("Autorisation VPN non accordée")
        showForegroundNotification("Création de l'interface VPN...")

        val interfaceIpv4 = options.getInet4Address().toTunRoutes()
        val interfaceIpv6 = options.getInet6Address().toTunRoutes()
        require(interfaceIpv4.isNotEmpty() || interfaceIpv6.isNotEmpty()) {
            "Aucune adresse IPv4 ou IPv6 disponible pour l'interface TUN"
        }

        val builder = Builder().setSession("XXX-CORE VPN").setMtu(options.getMTU())
        var addedIpv4Addresses = 0
        var addedIpv6Addresses = 0
        interfaceIpv4.forEach { builder.addAddress(it.address, it.prefix); addedIpv4Addresses++ }
        interfaceIpv6.forEach { builder.addAddress(it.address, it.prefix); addedIpv6Addresses++ }
        Log.i(TAG, "Adresses TUN ajoutées · IPv4=$addedIpv4Addresses · IPv6=$addedIpv6Addresses")

        val dnsMode = options.getDNSMode().value
        val dnsServers = if (dnsMode != Mobile.DNSModeDisabled) {
            options.getDNSServerAddress().toList()
        } else emptyList()

        if (dnsMode == Mobile.DNSModeHijack && dnsServers.isEmpty()) {
            error("DNS hijack activé mais aucun serveur DNS n'est configuré")
        }
        val validatedDnsServers = dnsServers.map { server ->
            parseIpLiteral(server)
                ?: error("Adresse DNS invalide ou non IP : ${server.take(64)}")
        }
        validatedDnsServers.forEach { builder.addDnsServer(it) }
        Log.i(TAG, "DNS TUN · mode=$dnsMode · reçus=${dnsServers.size} · validés/ajoutés=${validatedDnsServers.size}")

        val autoRoute = options.getAutoRoute()
        var receivedIpv4Routes = 0
        var receivedIpv6Routes = 0
        var fallbackIpv4Routes = 0
        var fallbackIpv6Routes = 0
        var addedIpv4Routes = 0
        var addedIpv6Routes = 0
        var usableRoutes = 0
        val exclusionsIpv4: List<TunRoute>
        val exclusionsIpv6: List<TunRoute>

        if (autoRoute) {
            val routesIpv4: List<TunRoute>
            val routesIpv6: List<TunRoute>
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val platformIpv4 = options.getInet4RouteAddress().toTunRoutes()
                val platformIpv6 = options.getInet6RouteAddress().toTunRoutes()
                receivedIpv4Routes = platformIpv4.size
                receivedIpv6Routes = platformIpv6.size

                routesIpv4 = if (platformIpv4.isNotEmpty()) platformIpv4
                else if (interfaceIpv4.isNotEmpty()) {
                    fallbackIpv4Routes = 1
                    Log.w(TAG, "Aucune route IPv4 fournie · fallback 0.0.0.0/0")
                    listOf(TunRoute("0.0.0.0", 0))
                } else emptyList()

                routesIpv6 = if (platformIpv6.isNotEmpty()) platformIpv6
                else if (interfaceIpv6.isNotEmpty()) {
                    fallbackIpv6Routes = 1
                    Log.w(TAG, "Aucune route IPv6 fournie · fallback ::/0")
                    listOf(TunRoute("::", 0))
                } else emptyList()

                exclusionsIpv4 = options.getInet4RouteExcludeAddress().toTunRoutes()
                exclusionsIpv6 = options.getInet6RouteExcludeAddress().toTunRoutes()
            } else {
                // Android 7–12 : utiliser exclusivement les plages calculées par ThroneCore.
                // Ne pas inventer une route par défaut si ces plages sont absentes.
                routesIpv4 = options.getInet4RouteRange().toTunRoutes()
                routesIpv6 = options.getInet6RouteRange().toTunRoutes()
                receivedIpv4Routes = routesIpv4.size
                receivedIpv6Routes = routesIpv6.size
                exclusionsIpv4 = emptyList()
                exclusionsIpv6 = emptyList()
                if (routesIpv4.isEmpty() && routesIpv6.isEmpty()) {
                    Log.e(TAG, "Android < 13 · aucune plage de route reçue de ThroneCore")
                }
            }

            routesIpv4.forEach { route ->
                validateTunRoute(route, 32)
                builder.addRoute(route.address, route.prefix)
                addedIpv4Routes++
                if (!isRouteFullyExcluded(route, exclusionsIpv4)) usableRoutes++
            }
            routesIpv6.forEach { route ->
                validateTunRoute(route, 128)
                builder.addRoute(route.address, route.prefix)
                addedIpv6Routes++
                if (!isRouteFullyExcluded(route, exclusionsIpv6)) usableRoutes++
            }

            exclusionsIpv4.forEach { route ->
                validateTunRoute(route, 32)
                val address = InetAddress.getByName(route.address)
                if (!address.isLoopbackAddress) builder.excludeRoute(IpPrefix(address, route.prefix))
            }
            exclusionsIpv6.forEach { route ->
                validateTunRoute(route, 128)
                val address = InetAddress.getByName(route.address)
                if (!address.isLoopbackAddress) builder.excludeRoute(IpPrefix(address, route.prefix))
            }
        }

        Log.i(
            TAG,
            "Routes TUN · reçues IPv4=$receivedIpv4Routes IPv6=$receivedIpv6Routes" +
                " · fallback IPv4=$fallbackIpv4Routes IPv6=$fallbackIpv6Routes" +
                " · ajoutées au Builder IPv4=$addedIpv4Routes IPv6=$addedIpv6Routes" +
                " · exploitables=$usableRoutes · autoRoute=$autoRoute"
        )
        if (usableRoutes == 0) {
            error("Aucune route TUN exploitable ajoutée (IPv4 reçues=$receivedIpv4Routes, IPv6 reçues=$receivedIpv6Routes)")
        }

        val includePackages = options.getIncludePackage()
        if (includePackages.hasNext()) {
            val added = includePackages.toList().count {
                try { builder.addAllowedApplication(it); true }
                catch (_: PackageManager.NameNotFoundException) { false }
            }
            if (added == 0) {
                builder.addAllowedApplication(packageName)
                Log.w(TAG, "Aucun package autorisé valide · application VPN limitée à elle-même")
            }
        }

        options.getExcludePackage().toList().forEach {
            try { builder.addDisallowedApplication(it) }
            catch (_: PackageManager.NameNotFoundException) { Log.w(TAG, "Package exclu introuvable") }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && options.isHTTPProxyEnabled()) {
            builder.setHttpProxy(
                ProxyInfo.buildDirectProxy(
                    options.getHTTPProxyServer(),
                    options.getHTTPProxyServerPort(),
                    options.getHTTPProxyBypassDomain().toList().filter { it.isNotBlank() }
                )
            )
        }

        Log.i(TAG, "Établissement TUN · routes exploitables=$usableRoutes")
        val tun = builder.establish() ?: error("Impossible d'établir l'interface VPN Android")
        connection?.close()
        connection = tun
        Log.i(
            TAG,
            "TUN établi · routes ajoutées IPv4=$addedIpv4Routes · IPv6=$addedIpv6Routes · DNS=${dnsServers.size}"
        )
        return tun.fd
    }

    /**
     * Accepte uniquement des adresses IP littérales. Ne jamais appeler getByName
     * sur un nom d'hôte ici : cela pourrait déclencher une résolution DNS avant
     * que le tunnel soit établi et créer une dépendance/boucle DNS.
     */
    private fun parseIpLiteral(value: String): String? {
        val candidate = value.trim()
        if (candidate.isEmpty() || candidate != value || candidate.contains('%') ||
            candidate.startsWith("[") || candidate.endsWith("]")
        ) return null

        return try {
            if (candidate.contains(':')) {
                if (!candidate.matches(Regex("[0-9a-fA-F:.]+"))) return null
                val parsed = InetAddress.getByName(candidate)
                if (parsed !is Inet6Address) return null
                parsed.hostAddress.substringBefore('%')
            } else {
                val parts = candidate.split('.')
                if (parts.size != 4 || parts.any {
                    it.isEmpty() || it.length > 3 || !it.all(Char::isDigit) ||
                        (it.length > 1 && it.startsWith('0')) || it.toIntOrNull() !in 0..255
                }) return null
                val parsed = InetAddress.getByName(candidate)
                if (parsed !is Inet4Address) return null
                parsed.hostAddress
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun validateTunRoute(route: TunRoute, maxPrefix: Int) {
        require(route.prefix in 0..maxPrefix) { "Préfixe de route invalide" }
        val parsedAddress = parseIpLiteral(route.address)
            ?: error("Adresse de route non IP ou invalide")
        val addressBits = if (parsedAddress.contains(':')) 128 else 32
        require(addressBits == maxPrefix) { "Famille IPv4/IPv6 incompatible avec la route" }
    }

    private fun isRouteFullyExcluded(route: TunRoute, exclusions: List<TunRoute>): Boolean {
        val routeAddress = InetAddress.getByName(route.address).address
        val totalBits = routeAddress.size * 8
        if (route.prefix !in 0..totalBits) return false

        fun range(addressBytes: ByteArray, prefix: Int): Pair<BigInteger, BigInteger> {
            val value = BigInteger(1, addressBytes)
            val hostBits = addressBytes.size * 8 - prefix
            val start = value.shiftRight(hostBits).shiftLeft(hostBits)
            val end = start.add(BigInteger.ONE.shiftLeft(hostBits)).subtract(BigInteger.ONE)
            return start to end
        }

        val (routeStart, routeEnd) = range(routeAddress, route.prefix)
        val coveredRanges = exclusions.mapNotNull { exclusion ->
            val bytes = InetAddress.getByName(exclusion.address).address
            if (bytes.size != routeAddress.size || exclusion.prefix !in 0..totalBits) {
                null
            } else {
                val (start, end) = range(bytes, exclusion.prefix)
                val clippedStart = start.max(routeStart)
                val clippedEnd = end.min(routeEnd)
                if (clippedStart <= clippedEnd) clippedStart to clippedEnd else null
            }
        }.sortedBy { it.first }

        var cursor = routeStart
        for ((start, end) in coveredRanges) {
            if (start > cursor) return false
            if (end >= cursor) cursor = end.add(BigInteger.ONE)
            if (cursor > routeEnd) return true
        }
        return cursor > routeEnd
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

private data class TunRoute(val address: String, val prefix: Int)

private fun RoutePrefixIterator.toTunRoutes(): List<TunRoute> {
    val routes = ArrayList<TunRoute>()
    while (hasNext()) {
        val route = next()
        routes.add(TunRoute(route.address(), route.prefix().toInt()))
    }
    return routes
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
