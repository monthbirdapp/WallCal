package io.github.monthbirdapp.wallcal.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Periodic feed refresh. Offline-safe: refreshAll keeps the stale cache and the
 * UI falls back to it, showing the last sync time.
 */
class RefreshWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ok = IcsRepository.get(applicationContext).refreshAll(force = false)
        return if (ok) Result.success() else Result.retry()
    }
}
