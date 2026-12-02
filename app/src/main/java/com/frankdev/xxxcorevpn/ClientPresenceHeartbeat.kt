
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

    @Volatile
    private var running = false

    fun start(context: Context) {
        synchronized(lock) {
            if (running) {
                Log.d(TAG, "Heartbeat déjà actif")
                return
            }

            val appContext = context.applicationContext

            val executor = Executors.newSingleThreadScheduledExecutor()

            scheduler = executor
            running = true

            heartbeatTask = executor.scheduleWithFixedDelay(
                {
                    if (!running) return@scheduleWithFixedDelay

                    try {
                        val account =
                            ClientAuthManager.verifySession(appContext)

                        if (account != null) {
                            Log.d(
                                TAG,
                                "Présence client actualisée"
                            )
                        } else {
                            Log.w(
                                TAG,
                                "Aucune session client disponible"
                            )
                        }

                    } catch (error: Exception) {
                        Log.w(
                            TAG,
                            "Échec de mise à jour de présence",
                            error
                        )
                    }
                },
                0L,
                INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )

            Log.i(TAG, "Heartbeat démarré")
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false

            heartbeatTask?.cancel(true)
            heartbeatTask = null

            scheduler?.shutdownNow()
            scheduler = null

            Log.i(TAG, "Heartbeat arrêté")
        }
    }

    fun isRunning(): Boolean {
        return running
    }
}
