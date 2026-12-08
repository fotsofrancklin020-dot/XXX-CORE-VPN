package com.frankdev.xxxcorevpn.engine

import android.net.VpnService
import java.io.Closeable
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Small reflection boundary around gomobile-generated Java bindings.
 * Reflection keeps the app source independent from generated Java class names,
 * while CI still packages the exact Xray AAR produced from native/xraymobile.
 */
class XxxXrayRuntime(
    private val vpnService: VpnService
) : Closeable {
    private var engine: Any? = null

    @Synchronized
    fun start(configJson: String) {
        check(engine == null) { "XXX-CORE Xray est déjà démarré" }
        require(configJson.isNotBlank()) { "Configuration Xray vide" }

        val apiClass = loadApiClass()
        val factory = apiClass.methods.firstOrNull {
            it.name.equals("newEngine", ignoreCase = true) && it.parameterTypes.size == 1
        } ?: error("API gomobile Xray: NewEngine introuvable")

        val protectorType = factory.parameterTypes[0]
        require(protectorType.isInterface) {
            "API gomobile Xray: SocketProtector n'est pas une interface"
        }
        val protector = Proxy.newProxyInstance(
            protectorType.classLoader,
            arrayOf(protectorType)
        ) { proxy, method, args ->
            when (method.name.lowercase()) {
                "protect" -> {
                    val fd = (args?.firstOrNull() as? Number)?.toInt()
                        ?: return@newProxyInstance false
                    vpnService.protect(fd)
                }
                "tostring" -> "XXX-CORE Android socket protector"
                "hashcode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> null
            }
        }

        val instance = factory.invoke(null, protector)
            ?: error("Xray NewEngine a retourné une instance vide")
        engine = instance
        try {
            invoke(instance, "start", configJson)
            check(invoke(instance, "isRunning") as? Boolean == true) {
                "Le moteur Xray n'a pas confirmé son démarrage"
            }
            awaitSocksInboundReady(10_000L)
        } catch (error: Throwable) {
            runCatching { invoke(instance, "stop") }
            engine = null
            throw error
        }
    }

    /**
     * Confirms that Xray's loopback SOCKS5 listener accepts a local TCP connection.
     * This checks the inbound independently from the TUN bridge.
     */
    private fun awaitSocksInboundReady(timeoutMs: Long) {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        var lastError: Throwable? = null
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try {
                Socket().use { socket ->
                    // The VPN default route is already installed. Protect this
                    // local probe so it cannot be captured by the TUN itself.
                    check(vpnService.protect(socket)) {
                        "Impossible de protéger le socket de diagnostic Xray contre la boucle VPN"
                    }
                    socket.connect(
                        InetSocketAddress(XxxXrayConfigBuilder.SOCKS_HOST, XxxXrayConfigBuilder.SOCKS_PORT),
                        500
                    )
                }
                return
            } catch (error: Throwable) {
                lastError = error
                android.os.SystemClock.sleep(100L)
            }
        }
        throw IllegalStateException(
            "Le SOCKS5 local Xray ne répond pas sur ${XxxXrayConfigBuilder.SOCKS_HOST}:${XxxXrayConfigBuilder.SOCKS_PORT} après ${timeoutMs} ms" +
                (lastError?.message?.let { " : $it" } ?: ""),
            lastError
        )
    }

    fun isRunning(): Boolean {
        val current = engine ?: return false
        return runCatching { invoke(current, "isRunning") as? Boolean == true }
            .getOrDefault(false)
    }

    fun uplinkBytes(): Long = readCounter("uplinkBytes")
    fun downlinkBytes(): Long = readCounter("downlinkBytes")

    private fun readCounter(name: String): Long {
        val current = engine ?: return 0L
        return (invoke(current, name) as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
    }

    private fun loadApiClass(): Class<*> {
        val candidates = listOf(
            "go.xraymobile.Xraymobile",
            "xraymobile.Xraymobile"
        )
        candidates.forEach { name ->
            try {
                return Class.forName(name)
            } catch (_: ClassNotFoundException) {
                // Try the next known gomobile package prefix.
            }
        }
        error("Bindings gomobile XXX-CORE Xray introuvables dans l'APK")
    }

    private fun invoke(target: Any, name: String, vararg args: Any?): Any? {
        val method = target.javaClass.methods.firstOrNull {
            it.name.equals(name, ignoreCase = true) &&
                it.parameterTypes.size == args.size
        } ?: error("API Xray: méthode $name introuvable")
        return method.invoke(target, *args)
    }

    @Synchronized
    override fun close() {
        val current = engine ?: return
        try {
            invoke(current, "stop")
        } finally {
            engine = null
        }
    }
}
