package com.frankdev.xxxcorevpn

import android.content.Context
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

object ClientPresenceHeartbeat {

    private const val TAG = "XXXCORE-PRESENCE"
    private const val INTERVAL_SECONDS = 20L
    private val lock = Any()
    private var scheduler: ScheduledExecutorService? = null
    private var heartbeatTask: ScheduledFuture<*>? = null
    @Volatile private var running = false
    // Invalidates callbacks from an earlier tunnel session, including a network
    // request that was already running when stop() was called.
    private var generation = 0L

    fun start(context: Context, onSessionInvalid: () -> Unit) {
        synchronized(lock) {
            if (running) return

            val appContext = context.applicationContext
            val sessionGeneration = ++generation
            val executor = Executors.newSingleThreadScheduledExecutor()
            scheduler = executor
            running = true

            heartbeatTask = executor.scheduleWithFixedDelay({
                if (!isCurrentSession(sessionGeneration)) {
                    return@scheduleWithFixedDelay
                }

                try {
                    val account = ClientAuthManager.verifySession(appContext)
                    if (account == null) {
                        Log.e(TAG, "Session client absente : arrêt de sécurité")
                        notifyInvalid(sessionGeneration, onSessionInvalid)
                    } else {
                        Log.d(TAG, "Présence client vérifiée")
                    }
                } catch (error: ClientAuthException) {
                    if (error.httpCode == 401 || error.httpCode == 403) {
                        Log.e(TAG, "Session client révoquée ou abonnement invalide")
                        notifyInvalid(sessionGeneration, onSessionInvalid)
                    } else {
                        // A 5xx response is not proof that the session was revoked.
                        Log.w(TAG, "Serveur temporairement indisponible", error)
                    }
                } catch (error: Exception) {
                    // Network loss must not be mistaken for server-side revocation.
                    Log.w(TAG, "Vérification de présence impossible (réseau)", error)
                }
            }, 0L, INTERVAL_SECONDS, TimeUnit.SECONDS)

            Log.i(TAG, "Heartbeat de session démarré")
        }
    }

    private fun isCurrentSession(expectedGeneration: Long): Boolean =
        synchronized(lock) {
            running && generation == expectedGeneration
        }

    private fun notifyInvalid(
        expectedGeneration: Long,
        callback: () -> Unit
    ) {
        val shouldNotify = synchronized(lock) {
            if (!running || generation != expectedGeneration) {
                false
            } else {
                running = false
                generation++
                heartbeatTask?.cancel(true)
                heartbeatTask = null
                scheduler?.shutdownNow()
                scheduler = null
                true
            }
        }

        if (shouldNotify) callback()
    }

    fun stop() {
        synchronized(lock) {
            running = false
            generation++
            heartbeatTask?.cancel(true)
            heartbeatTask = null
            scheduler?.shutdownNow()
            scheduler = null
        }
    }

    fun isRunning(): Boolean = running
}
