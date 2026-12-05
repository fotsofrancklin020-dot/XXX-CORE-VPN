package com.frankdev.xxxcorevpn

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * Retries a previously queued client-session revocation when a network is available.
 * The token remains encrypted in Android Keystore-backed preferences and is never
 * copied into WorkManager input data or logs.
 */
class PendingLogoutWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        return try {
            if (!ClientAuthManager.hasPendingLogout(applicationContext)) {
                Result.success()
            } else if (ClientAuthManager.retryPendingLogout(applicationContext)) {
                Result.success()
            } else {
                Result.retry()
            }
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
