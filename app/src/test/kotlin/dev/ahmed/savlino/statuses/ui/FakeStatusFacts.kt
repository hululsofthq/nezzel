package dev.ahmed.savlino.statuses.ui

import android.net.Uri
import dev.ahmed.savlino.statuses.StatusItem

/** Synthetic lengths and sound by status number; [unknown] numbers can't be read. Counts how many reads overlap. */
class FakeStatusFacts(private val cache: Map<Int, VideoFacts> = emptyMap(), private val unknown: Set<Int> = emptySet(),
                      private val gate: (suspend () -> Unit)? = null) : StatusFactsReader {
    val reads = mutableListOf<Int>()
    var running = 0; private set
    var mostAtOnce = 0; private set
    var flushes = 0; private set

    private fun n(item: StatusItem) = item.uri.lastPathSegment!!.substringAfterLast('-').toInt()

    /** Odd numbers are short, even ones long; every third has no sound. */
    fun facts(n: Int) = VideoFacts(if (n % 2 == 1) 8_000L + n * 1_000 else 30_000L + n * 1_000, n % 3 != 0)

    override suspend fun cached(items: List<StatusItem>): Map<Uri, VideoFacts> =
        items.mapNotNull { item -> cache[n(item)]?.let { item.uri to it } }.toMap()

    override suspend fun read(item: StatusItem): VideoFacts? {
        running++
        mostAtOnce = maxOf(mostAtOnce, running)
        try {
            gate?.invoke()
            reads += n(item)
            return if (n(item) in unknown) null else facts(n(item))
        } finally { running-- }
    }

    override suspend fun flush(live: List<StatusItem>) { flushes++ }
}
