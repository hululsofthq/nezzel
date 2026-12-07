package dev.ahmed.savlino.statuses.ui

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import dev.ahmed.savlino.statuses.StatusItem
import dev.ahmed.savlino.statuses.dedupe.FingerprintCache
import dev.ahmed.savlino.statuses.dedupe.StatusDedupe
import dev.ahmed.savlino.statuses.dedupe.StatusRef
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Finds copies of the same status (one picture or video forwarded by several contacts); captures and tests swap in fakes. */
interface StatusDuplicateFinder {
    /** Groups of 2+ statuses of one account, members newest first as in [items]; statuses with no copy are left out. */
    suspend fun groups(items: List<StatusItem>): List<List<Uri>>
}

/** Fixed groups whatever the list: captures and tests. */
fun fixedDuplicates(groups: List<List<Uri>>) = object : StatusDuplicateFinder {
    override suspend fun groups(items: List<StatusItem>) = groups
}

val LocalStatusDuplicates = staticCompositionLocalOf<StatusDuplicateFinder?> { null }

/**
 * [StatusDedupe] off the main thread. The on-disk fingerprint cache holds only hashed ids (never file names) and keeps
 * nothing but the statuses listed now, so it stays about 100 bytes per status and shrinks as statuses expire.
 */
class SystemStatusDuplicates(context: Context) : StatusDuplicateFinder {
    private val dedupe = StatusDedupe(context.applicationContext,
        FingerprintCache(File(context.applicationContext.cacheDir, "status-fingerprints")))

    override suspend fun groups(items: List<StatusItem>): List<List<Uri>> = withContext(Dispatchers.Default) {
        val byId = HashMap<String, StatusItem>(items.size * 2)
        val refs = items.map { item ->
            val id = idOf(item.uri)
            byId[id] = item
            StatusRef(id, item.uri, item.isVideo, item.sizeBytes, item.lastModifiedMillis)
        }
        // One pass over every account keeps one cache for all; a copy only stacks with copies of its own account, grouped
        // per account so a near copy in another account never pulls a status away from its own twin.
        dedupe.group(refs) { id -> byId[id]?.source }.flatMap { group ->
            group.memberIds.mapNotNull(byId::get).groupBy { it.source }.values.filter { it.size > 1 }.map { members -> members.map { it.uri } }
        }
    }

    private fun idOf(uri: Uri): String = MessageDigest.getInstance("SHA-256").digest("dup\u0000$uri".toByteArray())
        .take(12).joinToString("") { "%02x".format(it) }
}
