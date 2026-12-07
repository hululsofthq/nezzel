package dev.ahmed.savlino.statuses

import androidx.core.content.FileProvider

/**
 * FileProvider keeps its parsed roots in a static per-authority cache. Robolectric gives every test a fresh
 * filesDir but reuses the sandbox classloader, so a cached root from an earlier test no longer contains the
 * new files ("Failed to find configured root"). Clear it before and after any test that issues share URIs.
 */
internal fun resetFileProviderCache() {
    val field = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    val cache = field.get(null) as MutableMap<*, *>
    synchronized(cache) { cache.clear() }
}
