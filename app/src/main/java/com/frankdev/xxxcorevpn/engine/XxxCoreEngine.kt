package com.frankdev.xxxcorevpn.engine

import android.net.VpnService
import android.util.Log
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference

/**
 * First isolated XXX-CORE Engine component.
 *
 * Current milestone: validated Android TUN interface ownership only.
 * No VMess handshake, packet forwarding, DNS proxy, or connected-state
 * reporting is implemented by this scaffold.
 */
class XxxCoreEngine(
    private val vpnService: VpnService,
    private val config: XxxCoreEngineConfig = XxxCoreEngineConfig()
) : Closeable {

    enum class State {
        IDLE,
        TUN_ESTABLISHED,
        CLOSED
    }

    private val state = AtomicReference(State.IDLE)
    @Volatile
    private var tunInterface: XxxTunInterface? = null

    fun currentState(): State = state.get()

    @Synchronized
    fun establishTun(): XxxTunInterface {
        check(state.get() == State.IDLE) {
            "XXX-CORE Engine ne peut établir le TUN que depuis l'état IDLE"
        }
        config.validate()
        val tun = XxxTunInterface.establish(vpnService, config)
        tunInterface = tun
        state.set(State.TUN_ESTABLISHED)
        Log.i(TAG, "Interface TUN XXX-CORE créée; datapath non encore attaché")
        return tun
    }

    @Synchronized
    override fun close() {
        if (state.getAndSet(State.CLOSED) == State.CLOSED) return
        try {
            tunInterface?.close()
        } finally {
            tunInterface = null
            Log.i(TAG, "Ressources TUN XXX-CORE libérées")
        }
    }

    companion object {
        private const val TAG = "XXX-CORE-ENGINE"
    }
}
