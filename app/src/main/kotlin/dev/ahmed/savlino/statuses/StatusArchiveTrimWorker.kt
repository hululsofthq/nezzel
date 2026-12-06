package dev.ahmed.savlino.statuses

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.ahmed.savlino.jobs.NezzelApplication

/** Daily: deletes archived statuses past the keep window or over the cap. Only trims, never copies. */
class StatusArchiveTrimWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as? NezzelApplication)?.let { it.statusArchive.trim(); it.scheduleArchiveTrim() }
        return Result.success()
    }
    companion object { const val WORK = "status-archive-trim" }
}
