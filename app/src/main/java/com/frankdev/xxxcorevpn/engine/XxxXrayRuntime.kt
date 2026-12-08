package com.frankdev.xxxcorevpn.engine

import android.net.VpnService
import java.io.Closeable
import java.lang.reflect.Proxy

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
        invoke(instance, "start", configJson)
        check(invoke(instance, "isRunning") as? Boolean == true) {
            "Le moteur Xray n'a pas confirmé son démarrage"
        }
        engine = instance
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
