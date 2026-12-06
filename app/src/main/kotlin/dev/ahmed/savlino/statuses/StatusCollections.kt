package dev.ahmed.savlino.statuses

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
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

    @Synchronized fun collections(): List<StatusCollection> = read()

    @Synchronized fun summaries(): List<CollectionSummary> = read().map { CollectionSummary(it.id, it.name, it.entries.size, it.entries.firstOrNull()) }

    @Synchronized fun get(id: String): StatusCollection? = read().firstOrNull { it.id == id }

    /** Blank names are refused (null). A name that already exists (ignoring case) returns that collection instead of a twin. */
    @Synchronized fun create(name: String): StatusCollection? {
        val clean = clean(name) ?: return null
        val all = read()
        all.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it }
        val made = StatusCollection(newId(), clean, emptyList())
        write(all + made)
        return made
    }

    /** False for a blank name, an unknown id, or a name another collection already has. */
    @Synchronized fun rename(id: String, name: String): Boolean {
        val clean = clean(name) ?: return false
        val all = read()
        if (all.none { it.id == id } || all.any { it.id != id && it.name.equals(clean, ignoreCase = true) }) return false
        write(all.map { if (it.id == id) it.copy(name = clean) else it })
        return true
    }

    /** Forgets the group only; the saved files stay in Downloads. */
    @Synchronized fun delete(id: String) { write(read().filter { it.id != id }) }

    /** Adds saved files; one already there (same status or same saved file) is not added again. Returns how many were new. */
    @Synchronized fun add(id: String, entries: List<CollectionEntry>): Int {
        val all = read()
        val target = all.firstOrNull { it.id == id } ?: return 0
        val known = target.entries.toMutableList()
        var added = 0
        for (entry in entries) {
            if (known.any { it.statusKey == entry.statusKey || it.uri == entry.uri }) continue
            known += entry.copy(addedMillis = entry.addedMillis.takeIf { it > 0 } ?: now())
            added++
        }
        if (added > 0) write(all.map { if (it.id == id) it.copy(entries = known) else it })
        return added
    }

    @Synchronized fun remove(id: String, savedUri: Uri) {
        write(read().map { c -> if (c.id == id) c.copy(entries = c.entries.filter { it.uri != savedUri }) else c })
    }

    /** Drops entries whose saved file was deleted. One batch lookup over every entry; call off the main thread. Returns how many left. */
    @Synchronized fun prune(): Int {
        val all = read()
        val uris = all.flatMap { c -> c.entries.map { it.uri } }.distinct()
        if (uris.isEmpty()) return 0
        val alive = present(uris)
        val kept = all.map { c -> c.copy(entries = c.entries.filter { it.uri in alive }) }
        val dropped = all.sumOf { it.entries.size } - kept.sumOf { it.entries.size }
        if (dropped > 0) write(kept)
        return dropped
    }

    private fun clean(name: String): String? = name.trim().replace(Regex("\\s+"), " ").take(MAX_NAME).takeIf { it.isNotEmpty() }

    private fun read(): List<StatusCollection> = try {
        val array = JSONArray(prefs.getString(KEY, null) ?: "[]")
        (0 until array.length()).map { i ->
            val c = array.getJSONObject(i)
            val items = c.getJSONArray("items")
            StatusCollection(c.getString("id"), c.getString("name"), (0 until items.length()).map { j ->
                val e = items.getJSONObject(j)
                CollectionEntry(e.getString("key"), Uri.parse(e.getString("uri")), e.getBoolean("video"), e.getString("mime"), e.optLong("at"))
            })
        }
    } catch (_: org.json.JSONException) { emptyList() }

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
        const val MAX_NAME = 40

        fun create(context: Context): StatusCollections {
            val app = context.applicationContext
            return StatusCollections(app.getSharedPreferences("status-collections", Context.MODE_PRIVATE),
                present = { existing(app.contentResolver, it) })
        }

        /**
         * Downloads rows go in one query by numeric id; other providers one cheap query each. Only a clean "no row" proves a
         * deletion: a thrown error (permission, provider away) keeps the entry.
         */
        internal fun existing(resolver: ContentResolver, uris: List<Uri>): Set<Uri> {
            val rows = uris.mapNotNull { uri ->
                if (uri.authority == MediaStore.AUTHORITY && uri.pathSegments.size == 3 && uri.pathSegments[1] == "downloads")
                    uri.lastPathSegment?.toLongOrNull()?.let { uri to it } else null
            }
            val batched = rows.map { it.first }.toSet()
            val found = if (rows.isEmpty()) null else try {
                resolver.query(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns._ID} IN (${rows.map { it.second }.distinct().joinToString(",")})", null, null)
                    ?.use { c -> buildSet<Long> { while (c.moveToNext()) add(c.getLong(0)) } }
            } catch (_: Exception) { null }
            val alive = HashSet<Uri>()
            for (uri in uris) {
                val id = rows.firstOrNull { it.first == uri }?.second
                alive += uri.takeIf {
                    if (uri in batched) found == null || id in found
                    else try { resolver.query(uri, arrayOf("_id"), null, null, null)?.use { c -> c.moveToFirst() } ?: false }
                        catch (_: SecurityException) { true } catch (_: java.io.FileNotFoundException) { false } catch (_: Exception) { true }
                } ?: continue
            }
            return alive
        }
    }
}
