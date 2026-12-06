package dev.ahmed.savlino.usage

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.ahmed.savlino.jobs.NezzelApplication

/** Sends only the reports the person tapped for (no update check, no usage counts), when the phone is online. */
class ConsentedReportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val usage = (applicationContext as NezzelApplication).usageStore
        usage.sendConsentedOnly()
        return if (usage.hasConsented()) Result.retry() else Result.success()
    }
}
