package dev.ahmed.savlino.jobs

import android.app.Application
import androidx.work.Configuration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.withLock

/** On-demand WorkManager initialization; workers cannot pass the coordinator's startup barrier. */
open class NezzelApplication : Application(), Configuration.Provider {
    val preferences by lazy { dev.ahmed.savlino.locale.AppPreferences(this) }
    internal val tips by lazy { dev.ahmed.savlino.tips.Tips(this) }
    internal val visibility by lazy { AppVisibility {
        tips.onOpen()
        scope.launch { downloads.resumeRefusedForeground() }
    } }
    private val thermalStatus = MutableStateFlow(android.os.PowerManager.THERMAL_STATUS_NONE)
    private val thermalListener = android.os.PowerManager.OnThermalStatusChangedListener { thermalStatus.value = it }
    open val downloads by lazy { DownloadCoordinator(this, parallelDownloads = preferences.parallelDownloadsFlow,
        thermalStatus = thermalStatus, usage = usage, adultSites = { adultSites }).also { it.maintenance.onResult = { key -> usage.count(key) } } }
    // A failed background step (job store, widget, update schedule) must not close the app; the next launch retries it.
    private val contained = CoroutineExceptionHandler { _, _ -> }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + contained)
    /** Process-lifetime collectors stay out of [scope], so its startup jobs can be joined. */
    private val collectors = CoroutineScope(SupervisorJob() + Dispatchers.IO + contained)
    /** UI and notifications share a single SQLite poller. */
    val playlistBatches by lazy { downloads.playlistBatches.stateIn(collectors, SharingStarted.WhileSubscribed(5_000), emptyList()) }
    val appUpdates by lazy { dev.ahmed.savlino.update.AppUpdates(this, scope) }
    /** Private inbox for failure/crash reports and the daily usage counts, all only while Help improve Nezzel is on. */
    open val reports by lazy { dev.ahmed.savlino.report.InboxClient() }
    open val usage: dev.ahmed.savlino.usage.UsageEvents by lazy { usageStore }
    internal val usageStore by lazy {
        val crashes = dev.ahmed.savlino.diagnostics.CrashReports.store(this)
        dev.ahmed.savlino.usage.Usage(getSharedPreferences("usage", MODE_PRIVATE), { preferences.helpImprove && dev.ahmed.savlino.update.UpdatePolicy.enabled(packageName) },
            { path, json -> reports.post(path, json) }, scope, dev.ahmed.savlino.BuildConfig.VERSION_NAME,
            dev.ahmed.savlino.BuildConfig.VERSION_CODE, android.os.Build.VERSION.SDK_INT,
            dev.ahmed.savlino.usage.PhoneSnapshot(this, preferences), object : dev.ahmed.savlino.usage.Usage.Crashes {
                override fun pending() = crashes.pending()
                override fun delete() = crashes.deleteReports()
                override fun engineVersion() = downloads.maintenance.state.value.version
            }, onConsentedQueued = ::scheduleConsentedSend)
    }
    /** A tapped wrong-block report that could not go out is sent once the phone is online, even with updates and Help improve off. */
    private fun scheduleConsentedSend() {
        androidx.work.WorkManager.getInstance(this).enqueueUniqueWork("consented-report", androidx.work.ExistingWorkPolicy.REPLACE,
            androidx.work.OneTimeWorkRequestBuilder<dev.ahmed.savlino.usage.ConsentedReportWorker>()
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build())
    }
    /** Off clears every counter, queued report and the crash file at once; the daily work stays only for what is on. */
    fun chooseHelpImprove(on: Boolean) {
        preferences.helpImprove = on
        // Off: drop counters, queued reports and the crash file. On again: a crash recorded while off is never sent.
        scope.launch { if (on) usageStore.dropCrash() else usageStore.clear() }
        dev.ahmed.savlino.diagnostics.SentryReports.apply(this, on && dev.ahmed.savlino.update.UpdatePolicy.enabled(packageName))
        appUpdates.reschedule()
    }
    /** Opt-in private copy of statuses (app storage only); off until the person turns it on in Settings. */
    val statusArchive by lazy {
        dev.ahmed.savlino.statuses.StatusArchive(java.io.File(filesDir, dev.ahmed.savlino.statuses.StatusArchive.DIRECTORY), { contentResolver.openInputStream(it) }, {
            dev.ahmed.savlino.statuses.ArchiveSettings(preferences.statusArchive, preferences.statusArchiveDays,
                preferences.statusArchiveCapMb * 1_000_000L)
        })
    }
    private val archiveSchedule = kotlinx.coroutines.sync.Mutex()
    /**
     * On starts the daily trim; off with [deleteArchive] removes the copies, off without it keeps them (they still expire). Never starts
     * copying by itself. Delete is only for an answered question: a copy may have landed since Settings last looked. The job ends when
     * the files and the schedule are settled.
     */
    fun chooseStatusArchive(on: Boolean, deleteArchive: Boolean = false): Job {
        preferences.statusArchive = on
        return scope.launch {
            if (!on && deleteArchive) statusArchive.clear()
            scheduleArchiveTrim()
        }
    }
    /** Clear from Settings: the files go, then the daily trim is dropped if the archive is also off. */
    suspend fun clearStatusArchive() {
        withContext(Dispatchers.IO) { statusArchive.clear() }
        scheduleArchiveTrim()
    }
    /** A smaller window or cap applies at once, not at the next daily run. */
    fun statusArchiveChanged(): Job = scope.launch { statusArchive.trim() }
    /** The daily trim runs while the archive is on or any copy is left; it cancels itself once an off archive is empty. Reads the latest state under a lock, so toggles in a row end consistent. */
    internal suspend fun scheduleArchiveTrim() = archiveSchedule.withLock {
        val work = androidx.work.WorkManager.getInstance(this)
        if (!preferences.statusArchive && statusArchive.usedBytes() == 0L) { work.cancelUniqueWork(dev.ahmed.savlino.statuses.StatusArchiveTrimWorker.WORK); return@withLock }
        work.enqueueUniquePeriodicWork(dev.ahmed.savlino.statuses.StatusArchiveTrimWorker.WORK, androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            androidx.work.PeriodicWorkRequestBuilder<dev.ahmed.savlino.statuses.StatusArchiveTrimWorker>(1, java.util.concurrent.TimeUnit.DAYS)
                .setConstraints(androidx.work.Constraints.Builder().setRequiresBatteryNotLow(true).build()).build())
    }
    val widgets by lazy { dev.ahmed.savlino.shortcuts.WidgetUpdater(this, downloads.progress, playlistBatches, artwork = { downloads.artwork.load(it) }) }
    /** One-shot image Save: no journal or worker; leftovers of a killed Save are swept at start. */
    open val media by lazy { dev.ahmed.savlino.media.MediaServices(this, { downloads.engine }, scope, usage) }
    /** Built-in adult-site list (assets/adult, scripts/update-adult-domains.sh): read once, on first use. */
    val adultSites: dev.ahmed.savlino.domain.AdultSites by lazy {
        runCatching { assets.open("adult/domains.txt").bufferedReader().useLines { dev.ahmed.savlino.domain.AdultSites.parse(it) } }
            .getOrDefault(dev.ahmed.savlino.domain.AdultSites.None)
    }
    /** What the link screens use from [media]; tests swap in fakes here. */
    internal open val imageInspect: dev.ahmed.savlino.media.ImageInspect get() = media.inspect
    internal open val imageSaver: dev.ahmed.savlino.media.ImageSaver get() = media.saver
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(DownloadWorker.Factory(downloads)).build()
    private var startupMaintenance: Job? = null
    /** Activity opens this gate after the tour; restored replays also start without network work. */
    @Synchronized open fun startMaintenanceAfterOnboarding() {
        if (startupMaintenance != null) return
        startupMaintenance = scope.launch { downloads.start(scope).join(); downloads.maintenance.checkWhenInspectionIdle() }
    }
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(visibility)
        scope.launch { tips.schedule() }
        scope.launch { adultSites } // Off the main thread, so the first link's check does not read the list.
        // Before anything writes settings: the first start of an install decides the old-downloads offer.
        dev.ahmed.savlino.storage.OldDownloads.markFirstStart(this)
        // The heat guard is optional: a missing thermal service ("Listener failed to set") must not stop startup.
        runCatching {
            getSystemService(android.os.PowerManager::class.java)?.let { power ->
                thermalStatus.value = power.currentThermalStatus
                power.addThermalStatusListener(mainExecutor, thermalListener)
            }
        }
        dev.ahmed.savlino.diagnostics.CrashReports.install(this)
        // After our own handler, so Sentry's wraps it and both see a crash.
        dev.ahmed.savlino.diagnostics.SentryReports.apply(this, preferences.helpImprove && dev.ahmed.savlino.update.UpdatePolicy.enabled(packageName))
        dev.ahmed.savlino.DebugStrictMode.install()
        collectors.launch { widgets.start(this) }
        collectors.launch {
            downloads.initialize()
            downloads.batchFeeder.start(this,
                downloads.progress.map { rows -> rows.map { Triple(it.jobId, it.phase, it.paused) } }.distinctUntilChanged(),
                batchConnectivity())
        }
        collectors.launch {
            downloads.initialize()
            val notifications = DownloadNotifications(this@NezzelApplication)
            playlistBatches.collect { batches -> batches.forEach(notifications::playlist) }
        }
        scope.launch { downloads.maintenance.onLaunch(); downloads.start(scope).join() }
        scope.launch {
            try {
                if (downloads.engine.isAvailable && downloads.engine.warmUp()) downloads.maintenance.refreshVersion()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Inspection owns the localized failure/retry; no raw diagnostics. */ }
        }
        scope.launch { media.saver.sweep() }
        scope.launch { statusArchive.trim(); scheduleArchiveTrim() }
    }
    private fun batchConnectivity() = Connectivity.get(this).state.map { it.validated }.distinctUntilChanged()

}
