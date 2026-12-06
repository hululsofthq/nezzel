package dev.ahmed.savlino.domain

/** What the dedupe engine knows about one status file. [hash] null = could not be decoded (never grouped). */
data class MediaFingerprint(
    val id: String,
    val isVideo: Boolean,
    val sizeBytes: Long?,
    /** 64-bit dHash of the picture, or of a video frame at ~1 s. */
    val hash: Long?,
    val durationMs: Long? = null,
    /** Hash of the first 64 KB; with equal size it marks an exact duplicate without comparing pictures. */
    val headHash: Long? = null,
)

/** Member ids, newest first as given by the caller. Size-1 groups are never returned. */
data class DuplicateGroup(val memberIds: List<String>)

object DuplicateGrouping {
    /** Max Hamming distance (of 64 bits) for two pictures to count as the same one. */
    const val HAMMING_THRESHOLD = 6
    /** Videos only group when their durations differ by at most this. */
    const val DURATION_TOLERANCE_MS = 1000L

    /** dHash from a 9 wide x 8 high grayscale grid (row-major, 72 values): bit set when a pixel is brighter than its right neighbour. */
    fun dHash(gray9x8: IntArray): Long {
        require(gray9x8.size == 72) { "need 9x8 grid" }
        var h = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            h = (h shl 1) or (if (gray9x8[y * 9 + x] > gray9x8[y * 9 + x + 1]) 1L else 0L)
        }
        return h
    }

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    private fun similar(a: MediaFingerprint, b: MediaFingerprint, threshold: Int): Boolean {
        if (a.isVideo != b.isVideo) return false
        if (a.isVideo) {
            val da = a.durationMs
            val db = b.durationMs
            if (da == null || db == null || kotlin.math.abs(da - db) > DURATION_TOLERANCE_MS) return false
        }
        val exact = a.sizeBytes != null && a.sizeBytes == b.sizeBytes && a.headHash != null && a.headHash == b.headHash
        if (exact) return true
        val ha = a.hash ?: return false
        val hb = b.hash ?: return false
        return hamming(ha, hb) <= threshold
    }

    /**
     * Each item joins the first group whose FIRST member it matches (no chaining through later members),
     * else starts a group. Input order (newest first) is kept inside groups and across them.
     */
    fun group(items: List<MediaFingerprint>, threshold: Int = HAMMING_THRESHOLD): List<DuplicateGroup> {
        val groups = ArrayList<MutableList<MediaFingerprint>>()
        for (item in items) {
            val home = groups.firstOrNull { similar(it.first(), item, threshold) }
            if (home != null) home += item else groups += mutableListOf(item)
        }
        return groups.filter { it.size > 1 }.map { g -> DuplicateGroup(g.map { it.id }) }
    }
}

/** Cache identity of a file: any change of name/size/time makes the old hash unusable. */
data class FingerprintKey(val id: String, val sizeBytes: Long?, val lastModifiedMillis: Long?) {
    fun encode(): String = "$id|${sizeBytes ?: -1}|${lastModifiedMillis ?: -1}"
}
