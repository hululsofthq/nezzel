package dev.ahmed.savlino.statuses

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.ahmed.savlino.usage.UsageKeys

/** An installed WhatsApp-family app; the label and icon come from PackageManager. */
data class StatusApp(val packageName: String, val label: String)

/** One account folder of one app ("Account 1/2" by folder order; no names exist on disk). */
data class StatusSource(val packageName: String, val accountIndex: Int)

/**
 * A status file as listed through the folder grant. Unknown size/time stay null, never guessed. [done]: opened in the
 * viewer on this phone (saved ones count as done on screen).
 */
data class StatusItem(val uri: Uri, val source: StatusSource, val isVideo: Boolean, val mimeType: String,
    val sizeBytes: Long?, val lastModifiedMillis: Long?, val saved: Boolean, val isNew: Boolean, val done: Boolean = false,
    /** A private copy kept by [StatusArchive]; its uri is a file in app storage. */
    val archived: Boolean = false)

sealed interface StatusAccess {
    /** No WhatsApp-family app is installed. */
    data object NotInstalled : StatusAccess
    /** Apps are installed but no folder grant exists yet. */
    data class NeedsGrant(val apps: List<StatusApp>) : StatusAccess
    /** A grant existed but no longer works (revoked, folder moved). */
    data class AccessLost(val apps: List<StatusApp>) : StatusAccess
    /** Granted; [items] newest first, may be empty. [sources] lists only non-empty account folders. */
    data class Ready(val apps: List<StatusApp>, val sources: List<StatusSource>, val items: List<StatusItem>) : StatusAccess
}

/** What came back from the system folder picker. */
sealed interface StatusGrantResult {
    data object Granted : StatusGrantResult
    /** The user picked a folder that holds no WhatsApp statuses; reopen the picker. */
    data object WrongFolder : StatusGrantResult
    data object Cancelled : StatusGrantResult
}

/**
 * Seam between the statuses screen and storage. One READ-only grant (owner 2026-10-24: `Android/media`,
 * covering every app and account; per-app tree as fallback). Never logs names, URIs or counts.
 */
interface StatusLibrary {
    /** OPEN_DOCUMENT_TREE intent, pre-pointed at the widest grantable folder. */
    fun grantIntent(): Intent
    suspend fun onPicked(tree: Uri?): StatusGrantResult
    suspend fun load(): StatusAccess
    /**
     * Copies one status; cancelling the caller stops provider and MediaStore work. A committed copy stays [StatusSaveResult.Saved]
     * even when the cancel came late, and is marked for later loads; otherwise a cancelled caller gets the cancellation.
     */
    suspend fun saveOne(item: StatusItem): StatusSaveResult
    /** The saved copy of an already-saved [item] (null if unknown, e.g. a legacy mark without its file). */
    suspend fun savedUri(item: StatusItem): Uri? = null
    /** Hydrates saved marks onto archived items from the local mark store. */
    suspend fun applySavedMarks(items: List<StatusItem>): List<StatusItem> = items
    /** Carries a live status's valid saved mark onto its archived twin (hashed keys only). */
    suspend fun carrySavedMark(liveItem: StatusItem) {}
    /** The status was opened in the viewer: it stays done (dimmed) on later loads while its file exists. */
    fun markDone(item: StatusItem) {}
    /** The tab showed at least one unsaved status in this visit (counts only). */
    fun readyShown() {}
    /** Releases the grant. */
    suspend fun forget()
}

/** Saves serially; results keep the input order. */
suspend fun StatusLibrary.save(items: List<StatusItem>): List<StatusSaveResult> =
    StatusSaver.whileSaving { items.map { saveOne(it) } }

/** Help-improve counts per file, the moment each copy ends: saved, or not saved (failed, gone, no space). Cancelling counts nothing. */
fun StatusLibrary.counted(count: (String) -> Unit): StatusLibrary = object : StatusLibrary by this {
    override suspend fun saveOne(item: StatusItem) = this@counted.saveOne(item).also { result ->
        when (result) {
            is StatusSaveResult.Saved -> count(UsageKeys.STATUSES_SAVED)
            StatusSaveResult.Failed, StatusSaveResult.Gone, StatusSaveResult.NoSpace -> count(UsageKeys.STATUSES_SAVE_FAILED)
            StatusSaveResult.Cancelled -> Unit
        }
    }
    override fun readyShown() = count(UsageKeys.STATUSES_READY)
}

/** What adding statuses to a collection did. */
data class CollectionAdd(val added: Int, val alreadyThere: Int, val failed: Int)

/**
 * Adding to a collection saves first: an unsaved status is copied by the normal save path ([StatusLibrary.saveOne]); a saved
 * one reuses its copy. Membership is recorded only for files that exist; no extra copy is made.
 */
suspend fun StatusCollections.addStatuses(id: String, items: List<StatusItem>, library: StatusLibrary): CollectionAdd {
    val have = withContext(Dispatchers.IO) { get(id) } ?: return CollectionAdd(0, 0, items.distinctBy { it.uri }.size)
    val known = have.entries.map { it.statusKey }.toSet()
    var there = 0; var failed = 0
    val fresh = ArrayList<CollectionEntry>()
    for (item in items.distinctBy { it.uri }) {
        val key = item.uri.toString()
        if (key in known) { there++; continue }
        // A copy Nezzel already saved is reused: saving again would duplicate the file.
        val uri = library.savedUri(item) ?: (library.saveOne(item) as? StatusSaveResult.Saved)?.uri
        if (uri == null) { failed++; continue }
        fresh += CollectionEntry(key, uri, item.isVideo, item.mimeType)
    }
    val added = if (fresh.isEmpty()) 0 else withContext(Dispatchers.IO) { add(id, fresh) }
    return CollectionAdd(added, there + fresh.size - added, failed)
}
