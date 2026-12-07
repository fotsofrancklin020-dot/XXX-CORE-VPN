
package com.frankdev.xxxcorevpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import android.system.OsConstants
import io.throneproj.mobile.ConnectionOwner
import io.throneproj.mobile.InterfaceUpdateListener
import io.throneproj.mobile.LocalDNSTransport
import io.throneproj.mobile.NetworkInterface as CoreNetworkInterface
import io.throneproj.mobile.NetworkInterfaceIterator
import io.throneproj.mobile.Notification
import io.throneproj.mobile.PlatformInterface
import io.throneproj.mobile.StringIterator
import io.throneproj.mobile.TunOptions
import io.throneproj.mobile.WIFIState
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.NetworkInterface as JavaNetworkInterface

class AndroidPlatform(
    private val vpnService: FrankVpnService
) : PlatformInterface {

    private val connectivity =
        vpnService.getSystemService(Context.CONNECTIVITY_SERVICE)
            as ConnectivityManager

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun localDNSTransport(): LocalDNSTransport? = null

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!vpnService.protect(fd)) {
            Log.e(TAG, "Socket moteur non protégé · risque de boucle de routage")
            error("Impossible de protéger le socket réseau du moteur VPN")
        }
        Log.d(TAG, "Socket réseau du moteur protégé contre le retour dans le TUN")
    }

    override fun openTun(options: TunOptions): Int {
        return vpnService.openTun(options)
    }

    override fun useProcFS(): Boolean = true

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): ConnectionOwner {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            error("Connection owner lookup requires Android 10 or newer")
        }

        val uid = connectivity.getConnectionOwnerUid(
            ipProtocol,
            InetSocketAddress(sourceAddress, sourcePort),
            InetSocketAddress(destinationAddress, destinationPort)
        )

        if (uid == Process.INVALID_UID) {
            error("Connection owner not found")
        }

        val packages =
            vpnService.packageManager.getPackagesForUid(uid)?.toList()
                ?: emptyList()

        return ConnectionOwner().apply {
            userId = uid
            userName = packages.firstOrNull() ?: ""
            setAndroidPackageNames(ArrayStringIterator(packages))
        }
    }

    override fun packageNamesByUid(uid: Int): StringIterator {
        val packages =
            vpnService.packageManager.getPackagesForUid(uid)?.toList()
                ?: emptyList()

        return ArrayStringIterator(packages)
    }

    override fun startDefaultInterfaceMonitor(
        listener: InterfaceUpdateListener
    ) {
        closeDefaultInterfaceMonitor(listener)

        val callback = object : ConnectivityManager.NetworkCallback() {

            override fun onAvailable(network: Network) {
                Log.i(TAG, "Réseau Android disponible")
                updateDefaultInterface(listener, network)
            }

            override fun onLost(network: Network) {
                Log.w(TAG, "Réseau Android perdu")
                val activeNetwork = connectivity.activeNetwork
                if (activeNetwork != null) updateDefaultInterface(listener, activeNetwork)
                else {
                    Log.w(TAG, "Aucun réseau par défaut disponible")
                    listener.updateDefaultInterface("", -1, false, false)
                }
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: android.net.LinkProperties
            ) {
                updateDefaultInterface(listener, network)
            }
        }

        networkCallback = callback

        try {
            connectivity.registerDefaultNetworkCallback(callback)

            val activeNetwork = connectivity.activeNetwork
            if (activeNetwork != null) {
                updateDefaultInterface(listener, activeNetwork)
            } else {
                listener.updateDefaultInterface("", -1, false, false)
            }
        } catch (e: Exception) {
            networkCallback = null
            listener.updateDefaultInterface("", -1, false, false)
            throw e
        }
    }

    override fun closeDefaultInterfaceMonitor(
        listener: InterfaceUpdateListener
    ) {
        val callback = networkCallback ?: return

        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
        }

        networkCallback = null
    }

    private fun updateDefaultInterface(
        listener: InterfaceUpdateListener,
        network: Network
    ) {
        try {
            val properties = connectivity.getLinkProperties(network)
                ?: run {
                    Log.w(TAG, "Propriétés du réseau indisponibles")
                    listener.updateDefaultInterface("", -1, false, false)
                    return
                }

            val name = properties.interfaceName
                ?: run {
                    Log.w(TAG, "Interface réseau sans nom")
                    listener.updateDefaultInterface("", -1, false, false)
                    return
                }
            val javaInterface = JavaNetworkInterface.getByName(name)
                ?: run {
                    Log.w(TAG, "Interface réseau Android introuvable")
                    listener.updateDefaultInterface("", -1, false, false)
                    return
                }

            val capabilities =
                connectivity.getNetworkCapabilities(network)

            // Treat a temporarily unavailable capability snapshot as metered.
            // This avoids incorrectly classifying an unknown network as unmetered.
            val metered = capabilities?.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_NOT_METERED
            ) != true

            val defaultRouteCount = properties.routes.count { it.destination.prefixLength == 0 }
            Log.i(
                TAG,
                "Interface réseau mise à jour · $name · DNS=${properties.dnsServers.size}" +
                    " · routes par défaut=$defaultRouteCount · metered=$metered"
            )
            listener.updateDefaultInterface(name, javaInterface.index, metered, false)
        } catch (error: Exception) {
            Log.w(TAG, "Impossible d'actualiser l'interface réseau par défaut", error)
            listener.updateDefaultInterface("", -1, false, false)
        }
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val result = mutableListOf<CoreNetworkInterface>()

        val javaInterfaces = mutableMapOf<String, JavaNetworkInterface>()

        try {
            val enumeration = JavaNetworkInterface.getNetworkInterfaces()

            while (enumeration != null && enumeration.hasMoreElements()) {
                val item = enumeration.nextElement()
                javaInterfaces[item.name] = item
            }
        } catch (_: Exception) {
        }

        try {
            for (network in connectivity.allNetworks) {
                try {
                    val properties =
                        connectivity.getLinkProperties(network) ?: continue

                    val capabilities =
                        connectivity.getNetworkCapabilities(network) ?: continue

                    val name = properties.interfaceName ?: continue
                    val javaInterface = javaInterfaces[name] ?: continue

                    val item = CoreNetworkInterface()

                    item.name = name
                    item.index = javaInterface.index
                    item.mtu = try {
                        javaInterface.mtu
                    } catch (_: Exception) {
                        1500
                    }

                    item.addresses = ArrayStringIterator(
                        javaInterface.interfaceAddresses.mapNotNull {
                            val address = it.address
                                ?: return@mapNotNull null

                            // Correction du plantage IPv6 :
                            // Android peut retourner une adresse avec une zone
                            // comme fe80::1234%tun0.
                            // ThroneCore refuse cette zone dans un préfixe CIDR.
                            val host = if (address is Inet6Address) {
                                address.hostAddress.substringBefore('%')
                            } else {
                                address.hostAddress
                            }

                            "$host/${it.networkPrefixLength}"
                        }
                    )

                    item.dnsServer = ArrayStringIterator(
                        properties.dnsServers.mapNotNull {
                            it.hostAddress
                        }
                    )

                    item.gateway = ArrayStringIterator(
                        properties.routes
                            .filter { it.destination.prefixLength == 0 }
                            .mapNotNull { it.gateway }
                            .filterNot { it.isAnyLocalAddress }
                            .mapNotNull { it.hostAddress }
                    )

                    item.type = when {
                        capabilities.hasTransport(
                            NetworkCapabilities.TRANSPORT_WIFI
                        ) -> 0

                        capabilities.hasTransport(
                            NetworkCapabilities.TRANSPORT_CELLULAR
                        ) -> 1

                        capabilities.hasTransport(
                            NetworkCapabilities.TRANSPORT_ETHERNET
                        ) -> 2

                        else -> 3
                    }

                    // IFF_UP / IFF_RUNNING describe the OS interface state,
                    // not whether Android currently advertises Internet capability.
                    // A captive-portal or restricted network can still be a live
                    // transport for the VPN engine and must not be marked DOWN.
                    var flags = 0

                    val interfaceUp = try {
                        javaInterface.isUp
                    } catch (_: Exception) {
                        false
                    }
                    // java.net.NetworkInterface exposes isUp(), but no isRunning().
                    // Use the supported OS state for both flags; never infer link state
                    // from NET_CAPABILITY_INTERNET.
                    if (interfaceUp) {
                        flags = flags or OsConstants.IFF_UP
                        flags = flags or OsConstants.IFF_RUNNING
                    }

                    Log.d(
                        TAG,
                        "État interface · $name · up=$interfaceUp" +
                            " · internetCapability=${capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)}"
                    )

                    if (javaInterface.isLoopback) {
                        flags = flags or OsConstants.IFF_LOOPBACK
                    }

                    if (javaInterface.isPointToPoint) {
                        flags = flags or OsConstants.IFF_POINTOPOINT
                    }

                    if (javaInterface.supportsMulticast()) {
                        flags = flags or OsConstants.IFF_MULTICAST
                    }

                    item.flags = flags

                    item.metered = !capabilities.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                    )

                    result.add(item)

                } catch (_: Exception) {
                    continue
                }
            }
        } catch (_: Exception) {
        }

        return CoreNetworkInterfaceArray(result)
    }

    override fun readWIFIState(): WIFIState? {
        // SSID/BSSID access is permission- and platform-restricted. Return no
        // network identity rather than requesting location access implicitly.
        return null
    }

    override fun clearDNSCache() {
        // Android exposes no supported app-wide DNS cache flush API.
        // Do not use hidden APIs or shell commands that fail on production devices.
    }

    override fun sendNotification(notification: Notification) {
        val manager = vpnService.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        val channelId = ENGINE_NOTIFICATION_CHANNEL_ID

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        channelId,
                        "XXX-CORE VPN — événements",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }

            val title = notification.getTitle().orEmpty()
                .ifBlank { notification.getTypeName().orEmpty().ifBlank { "XXX-CORE VPN" } }
            val body = listOf(
                notification.getSubtitle().orEmpty(),
                notification.getBody().orEmpty()
            ).filter { it.isNotBlank() }.joinToString("\n")
                .ifBlank { "Un événement du moteur VPN est survenu." }

            val builder = NotificationCompat.Builder(vpnService, channelId)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title.take(120))
                .setContentText(body.take(240))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(2000)))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)

            val openUrl = notification.getOpenURL().orEmpty()
            val uri = runCatching { Uri.parse(openUrl) }.getOrNull()
            if (uri != null && (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()) {
                val openIntent = Intent(Intent.ACTION_VIEW, uri)
                val pendingIntent = PendingIntent.getActivity(
                    vpnService,
                    engineNotificationId(notification.getIdentifier(), notification.getTypeID()),
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.setContentIntent(pendingIntent)
            }

            manager.notify(
                engineNotificationId(notification.getIdentifier(), notification.getTypeID()),
                builder.build()
            )
        } catch (error: SecurityException) {
            // Android 13+ may block notifications until the user grants consent.
            Log.w(TAG, "Permission de notification absente ; événement ignoré", error)
        } catch (error: Exception) {
            Log.e(TAG, "Impossible d'afficher la notification du moteur VPN", error)
        }
    }

    override fun cancelNotification(
        identifier: String,
        typeID: Int
    ) {
        try {
            val manager = vpnService.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            manager.cancel(engineNotificationId(identifier, typeID))
        } catch (error: Exception) {
            Log.w(TAG, "Impossible d'annuler la notification du moteur VPN", error)
        }
    }

    private fun engineNotificationId(identifier: String, typeID: Int): Int {
        // Keep engine notifications separate from the VPN foreground ID (1001).
        val hash = "$identifier:$typeID".hashCode() and 0x3fffffff
        return ENGINE_NOTIFICATION_ID_BASE + hash
    }

    private companion object {
        const val TAG = "XXXCORE-Platform"
        const val ENGINE_NOTIFICATION_CHANNEL_ID = "xxxcore_engine_events"
        const val ENGINE_NOTIFICATION_ID_BASE = 2000
    }
}

private class ArrayStringIterator(
    private val values: List<String>
) : StringIterator {

    private var position = 0

    override fun hasNext(): Boolean {
        return position < values.size
    }

    override fun next(): String {
        if (!hasNext()) {
            return ""
        }

        return values[position++]
    }

    override fun len(): Int {
        return values.size
    }
}

private class CoreNetworkInterfaceArray(
    private val values: List<CoreNetworkInterface>
) : NetworkInterfaceIterator {

    private var position = 0

    override fun hasNext(): Boolean {
        return position < values.size
    }

    override fun next(): CoreNetworkInterface {
        if (!hasNext()) {
            error("No more network interfaces")
        }

        return values[position++]
    }
}
