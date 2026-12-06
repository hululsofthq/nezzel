package dev.ahmed.savlino.statuses

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * One saved file in a collection. [uri] is the copy Nezzel saved (the status itself vanishes from WhatsApp after about a
 * day); [statusKey] is the original status document, so adding the same status twice stays one entry.
 */
data class CollectionEntry(val statusKey: String, val uri: Uri, val isVideo: Boolean, val mimeType: String, val addedMillis: Long = 0)

data class StatusCollection(val id: String, val name: String, val entries: List<CollectionEntry>)

/** A list row: the first saved file is the cover. */
data class CollectionSummary(val id: String, val name: String, val count: Int, val cover: CollectionEntry?)

/**
 * User-named groups of saved statuses ("Mom", "Ahmed's wedding"). The name is the user's own: Nezzel never says who posted.
 * Membership only; the files are the normal saves and no extra copy is made. Prefs, no new dependency, no schema.
 * [present] answers which of the given saved files still exist (a failed lookup must report them present: unknown is not deleted).
 */
class StatusCollections(private val prefs: SharedPreferences,
    private val present: (List<Uri>) -> Set<Uri> = { it.toSet() },
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() }) {

    fun collections(): List<StatusCollection> = synchronized(lock) { read() }

    fun summaries(): List<CollectionSummary> = synchronized(lock) { read() }.map { CollectionSummary(it.id, it.name, it.entries.size, it.entries.firstOrNull()) }

    fun get(id: String): StatusCollection? = synchronized(lock) { read() }.firstOrNull { it.id == id }

    /** Blank names are refused (null). A name that already exists (ignoring case) returns that collection instead of a twin. */
    fun create(name: String): StatusCollection? = synchronized(lock) {
        val clean = clean(name) ?: return@synchronized null
        val all = read()
        all.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return@synchronized it }
        val made = StatusCollection(newId(), clean, emptyList())
        write(all + made)
        return made
    }

    /** False for a blank name, an unknown id, or a name another collection already has. */
    fun rename(id: String, name: String): Boolean = synchronized(lock) {
        val clean = clean(name) ?: return@synchronized false
        val all = read()
        if (all.none { it.id == id } || all.any { it.id != id && it.name.equals(clean, ignoreCase = true) }) return@synchronized false
        write(all.map { if (it.id == id) it.copy(name = clean) else it })
        true
    }

    /** Forgets the group only; the saved files stay in Downloads. */
    fun delete(id: String) = synchronized(lock) { write(read().filter { it.id != id }) }

    /** Adds saved files; one already there (same status or same saved file) is not added again. Returns how many were new. */
    fun add(id: String, entries: List<CollectionEntry>): Int = synchronized(lock) {
        val all = read()
        val target = all.firstOrNull { it.id == id } ?: return@synchronized 0
        val known = target.entries.toMutableList()
        var added = 0
        for (entry in entries) {
            if (known.any { it.statusKey == entry.statusKey || it.uri == entry.uri }) continue
            known += entry.copy(addedMillis = entry.addedMillis.takeIf { it > 0 } ?: now())
            added++
        }
        if (added > 0) write(all.map { if (it.id == id) it.copy(entries = known) else it })
        added
    }

    fun remove(id: String, savedUri: Uri) = synchronized(lock) {
        write(read().map { c -> if (c.id == id) c.copy(entries = c.entries.filter { it.uri != savedUri }) else c })
    }

    /** Drops entries whose saved file was deleted. One batch lookup over every entry; call off the main thread. Returns how many left. */
    fun prune(): Int = synchronized(lock) {
        val all = read()
        val uris = all.flatMap { c -> c.entries.map { it.uri } }.distinct()
        if (uris.isEmpty()) return@synchronized 0
        val alive = present(uris)
        val kept = all.map { c -> c.copy(entries = c.entries.filter { it.uri in alive }) }
        val dropped = all.sumOf { it.entries.size } - kept.sumOf { it.entries.size }
        if (dropped > 0) write(kept)
        dropped
    }

    private fun clean(name: String): String? = name.trim().replace(Regex("\\s+"), " ").take(MAX_NAME).takeIf { it.isNotEmpty() }

    private fun read(): List<StatusCollection> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val array = try { JSONArray(raw) } catch (_: org.json.JSONException) {
            // Unreadable as a whole: keep the raw text aside so the next write can't destroy it.
            if (!prefs.contains(BACKUP)) prefs.edit().putString(BACKUP, raw).commit()
            return emptyList()
        }
        return (0 until array.length()).mapNotNull { i ->
            try {
                val c = array.getJSONObject(i)
                val items = c.getJSONArray("items")
                StatusCollection(c.getString("id"), c.getString("name"), (0 until items.length()).mapNotNull { j ->
                    try {
                        val e = items.getJSONObject(j)
                        CollectionEntry(e.getString("key"), Uri.parse(e.getString("uri")), e.getBoolean("video"), e.getString("mime"), e.optLong("at"))
                    } catch (_: org.json.JSONException) { null }
                })
            } catch (_: org.json.JSONException) { null }
        }
    }

    private fun write(all: List<StatusCollection>) {
        val array = JSONArray()
        for (c in all) array.put(JSONObject().put("id", c.id).put("name", c.name).put("items", JSONArray().also { items ->
            for (e in c.entries) items.put(JSONObject().put("key", e.statusKey).put("uri", e.uri.toString())
                .put("video", e.isVideo).put("mime", e.mimeType).put("at", e.addedMillis))
        }))
        prefs.edit().putString(KEY, array.toString()).commit()
    }

    companion object {
        private const val KEY = "collections"
        private const val BACKUP = "collections-unreadable"
        /** One lock for every instance over the same prefs file: create(context) hands out a new object per caller. */
        private val lock = Any()
        const val MAX_NAME = 40

        fun create(context: Context): StatusCollections {
            val app = context.applicationContext
            return StatusCollections(app.getSharedPreferences("status-collections", Context.MODE_PRIVATE),
                present = { existing(app.contentResolver, it) })
        }

        /**
         * Only a clean "no row" proves a deletion. Downloads rows (primary volume) go in one query by numeric id; saves in a chosen
         * folder (tree documents) mirror StatusMarks.saved, including the folder-root check, so an unplugged card is never "deleted".
         * Anything else, and every error, keeps the entry.
         */
        internal fun existing(resolver: ContentResolver, uris: List<Uri>): Set<Uri> {
            val rows = uris.mapNotNull { uri ->
                if (uri.authority == MediaStore.AUTHORITY && uri.pathSegments.size == 3 && uri.pathSegments[0] == MediaStore.VOLUME_EXTERNAL_PRIMARY &&
                    uri.pathSegments[1] == "downloads") uri.lastPathSegment?.toLongOrNull()?.let { uri to it } else null
            }.toMap()
            val found = if (rows.isEmpty()) null else try {
                resolver.query(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns._ID} IN (${rows.values.distinct().joinToString(",")})", null, null)
                    ?.use { c -> buildSet<Long> { while (c.moveToNext()) add(c.getLong(0)) } }
            } catch (_: Exception) { null }
            return uris.filterTo(HashSet()) { uri ->
                val id = rows[uri]
                when {
                    id != null -> found == null || id in found
                    DocumentsContract.isTreeUri(uri) -> !treeDocumentMissing(resolver, uri)
                    else -> true
                }
            }
        }

        private fun treeDocumentMissing(resolver: ContentResolver, uri: Uri): Boolean {
            val missing = try {
                // DocumentsProvider.query turns FileNotFoundException into a null cursor.
                resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), android.os.Bundle.EMPTY, null)?.use { !it.moveToFirst() } ?: true
            } catch (_: java.io.FileNotFoundException) { true } catch (_: Exception) { false }
            if (!missing) return false
            // An offline volume can look the same: only a live folder root proves the file itself is gone.
            val root = try { DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) } catch (_: Exception) { return false }
            return try {
                resolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), android.os.Bundle.EMPTY, null)?.use { it.moveToFirst() } == true
            } catch (_: Exception) { false }
        }
    }
}
