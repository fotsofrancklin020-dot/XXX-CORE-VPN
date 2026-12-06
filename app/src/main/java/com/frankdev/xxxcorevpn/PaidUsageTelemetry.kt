package com.frankdev.xxxcorevpn

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Durable, idempotent paid-usage queue.
 * Only byte deltas from the current ThroneCore instance are reported.
 */
object PaidUsageTelemetry {
    private const val TAG = "PaidUsageTelemetry"
    private const val PREFS = "xxx_core_paid_usage"
    private const val QUEUE = "pending_batches"
    private const val SESSION = "active_session_id"
    private const val PROTOCOL = "active_protocol"
    private const val SUBSCRIPTION = "active_subscription_id"
    private const val SEQUENCE = "active_sequence"
    private const val LAST_UPLOAD = "last_engine_upload"
    private const val LAST_DOWNLOAD = "last_engine_download"
    private const val PENDING_SESSION = "pending_session_id"
    private const val PENDING_UPLOAD = "pending_upload"
    private const val PENDING_DOWNLOAD = "pending_download"
    private const val PENDING_PROTOCOL = "pending_protocol"
    private const val PENDING_SUBSCRIPTION = "pending_subscription"
    private const val MAX_QUEUED_BATCHES = 1000

    private val lock = Any()
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "XXXCore-PaidUsage").apply { isDaemon = true }
    }
    @Volatile private var context: Context? = null
    @Volatile private var flushTask: ScheduledFuture<*>? = null

    fun start(context: Context, protocol: String, subscriptionId: String) {
        synchronized(lock) {
            this.context = context.applicationContext
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // Preserve any final unflushed bytes from a previous tunnel before
            // assigning a fresh id to the new engine instance.
            enqueuePendingLocked(prefs)
            if (prefs.getString(PENDING_SESSION, null) != null) {
                throw IllegalStateException("Synchronisation du quota en attente. Connecte-toi à Internet avant de relancer le VPN.")
            }
            val sessionId = UUID.randomUUID().toString()
            check(prefs.edit()
                .putString(SESSION, sessionId)
                .putString(PROTOCOL, protocol.take(32).ifBlank { "unknown" })
                .putString(SUBSCRIPTION, subscriptionId)
                .putLong(SEQUENCE, 0L)
                .putLong(LAST_UPLOAD, 0L)
                .putLong(LAST_DOWNLOAD, 0L)
                .commit())
            flushTask?.cancel(false)
            flushTask = executor.scheduleAtFixedRate({ flush(context.applicationContext) }, 15, 15, TimeUnit.SECONDS)
        }
        executor.execute { flush(context.applicationContext) }
    }

    /** Receives cumulative counters for this engine instance, never lifetime totals. */
    fun record(context: Context, uploadTotal: Long, downloadTotal: Long) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val sessionId = prefs.getString(SESSION, null) ?: return
            val previousUpload = prefs.getLong(LAST_UPLOAD, 0L)
            val previousDownload = prefs.getLong(LAST_DOWNLOAD, 0L)
            val safeUpload = uploadTotal.coerceAtLeast(0L)
            val safeDownload = downloadTotal.coerceAtLeast(0L)
            // A decreasing engine counter indicates a reset; never subtract or
            // charge a negative delta. The next sample becomes the new baseline.
            val uploadDelta = if (safeUpload >= previousUpload) safeUpload - previousUpload else safeUpload
            val downloadDelta = if (safeDownload >= previousDownload) safeDownload - previousDownload else safeDownload
            val editor = prefs.edit()
                .putLong(LAST_UPLOAD, safeUpload)
                .putLong(LAST_DOWNLOAD, safeDownload)
            if (uploadDelta > 0L || downloadDelta > 0L) {
                val pendingSession = prefs.getString(PENDING_SESSION, null)
                if (pendingSession == null || pendingSession == sessionId) {
                    editor.putString(PENDING_SESSION, sessionId)
                        .putString(PENDING_PROTOCOL, prefs.getString(PROTOCOL, "unknown") ?: "unknown")
                        .putString(PENDING_SUBSCRIPTION, prefs.getString(SUBSCRIPTION, "") ?: "")
                        .putLong(PENDING_UPLOAD, safeAdd(prefs.getLong(PENDING_UPLOAD, 0L), uploadDelta))
                        .putLong(PENDING_DOWNLOAD, safeAdd(prefs.getLong(PENDING_DOWNLOAD, 0L), downloadDelta))
                }
            }
            check(editor.commit())
        }
    }

    fun stop(context: Context) {
        synchronized(lock) {
            flushTask?.cancel(false)
            flushTask = null
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            enqueuePendingLocked(prefs)
            prefs.edit().remove(SESSION).remove(PROTOCOL).remove(SUBSCRIPTION).commit()
        }
        executor.execute { flush(context.applicationContext) }
    }

    private fun enqueuePendingLocked(prefs: android.content.SharedPreferences) {
        val upload = prefs.getLong(PENDING_UPLOAD, 0L)
        val download = prefs.getLong(PENDING_DOWNLOAD, 0L)
        val sessionId = prefs.getString(PENDING_SESSION, null)
        if ((upload == 0L && download == 0L) || sessionId.isNullOrBlank()) return

        val queue = try { JSONArray(prefs.getString(QUEUE, "[]") ?: "[]") }
        catch (_: Exception) { JSONArray() }
        if (queue.length() >= MAX_QUEUED_BATCHES) return
        var remainingUpload = upload
        var remainingDownload = download
        var sequence = prefs.getLong(SEQUENCE, 0L)
        val protocol = prefs.getString(PENDING_PROTOCOL, "unknown") ?: "unknown"
        val subscriptionId = prefs.getString(PENDING_SUBSCRIPTION, null).orEmpty()
        if (subscriptionId.isBlank()) return
        // Server accepts at most 1 GiB per batch. Split larger offline backlogs
        // into immutable chunks while retaining a unique sequence per chunk.
        while ((remainingUpload > 0L || remainingDownload > 0L) && queue.length() < MAX_QUEUED_BATCHES) {
            val uploadChunk = remainingUpload.coerceAtMost(1073741824L)
            val downloadChunk = remainingDownload.coerceAtMost(1073741824L - uploadChunk)
            sequence += 1L
            queue.put(JSONObject()
                .put("session_id", sessionId)
                .put("sequence", sequence)
                .put("upload_bytes", uploadChunk)
                .put("download_bytes", downloadChunk)
                .put("protocol", protocol)
                .put("subscription_id", subscriptionId))
            remainingUpload -= uploadChunk
            remainingDownload -= downloadChunk
        }
        check(prefs.edit()
            .putString(QUEUE, queue.toString())
            .putLong(SEQUENCE, sequence)
            .remove(PENDING_SESSION)
            .remove(PENDING_PROTOCOL)
            .remove(PENDING_SUBSCRIPTION)
            .putLong(PENDING_UPLOAD, remainingUpload)
            .putLong(PENDING_DOWNLOAD, remainingDownload)
            .commit())
        if (remainingUpload > 0L || remainingDownload > 0L) {
            // Preserve the remainder under the same session and metadata. The
            // next acknowledged queue drain will make room for more chunks.
            check(prefs.edit()
                .putString(PENDING_SESSION, sessionId)
                .putString(PENDING_PROTOCOL, protocol)
                .putString(PENDING_SUBSCRIPTION, subscriptionId)
                .commit())
        }
    }

    private fun flush(context: Context) {
        synchronized(lock) {
            enqueuePendingLocked(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
        }

        // Resolve the currently authenticated subscription before draining.
        // Old-account batches remain encrypted/local and are skipped, not sent
        // with a different account's bearer token (which caused head-of-line blocking).
        val account = try {
            ClientAuthManager.verifySession(context)
        } catch (error: Exception) {
            Log.w(TAG, "Impossible de vérifier le compte pour synchroniser le quota", error)
            return
        } ?: return

        repeat(10) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val queue = try { JSONArray(prefs.getString(QUEUE, "[]") ?: "[]") }
            catch (_: Exception) {
                Log.e(TAG, "Corrupt paid usage queue; preserving local data")
                return
            }
            if (queue.length() == 0) return

            // Find the first batch belonging to this exact subscription. Batches
            // from a previous account/subscription stay queued for that account.
            var batchIndex = -1
            var batch: JSONObject? = null
            for (index in 0 until queue.length()) {
                val candidate = queue.optJSONObject(index) ?: continue
                if (candidate.optString("subscription_id") == account.subscriptionId) {
                    batchIndex = index
                    batch = candidate
                    break
                }
            }
            if (batchIndex < 0 || batch == null) return

            try {
                ClientAuthManager.reportUsage(context, batch)
                synchronized(lock) {
                    val current = try { JSONArray(prefs.getString(QUEUE, "[]") ?: "[]") }
                    catch (_: Exception) { return }
                    val acknowledged = current.optJSONObject(batchIndex) ?: return
                    // Remove only the exact batch acknowledged by the server.
                    if (acknowledged.optString("session_id") != batch.optString("session_id") ||
                        acknowledged.optLong("sequence") != batch.optLong("sequence") ||
                        acknowledged.optString("subscription_id") != batch.optString("subscription_id")) return
                    val remaining = JSONArray()
                    for (index in 0 until current.length()) {
                        if (index != batchIndex) remaining.put(current.get(index))
                    }
                    check(prefs.edit().putString(QUEUE, remaining.toString()).commit())
                }
            } catch (error: Exception) {
                Log.w(TAG, "Paid usage batch retained for retry", error)
                return
            }
        }
    }

    private fun safeAdd(a: Long, b: Long): Long =
        if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
