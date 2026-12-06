package dev.ahmed.savlino.statuses.dedupe

import dev.ahmed.savlino.domain.FingerprintKey
import dev.ahmed.savlino.domain.MediaFingerprint
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FingerprintCacheTest {
    @Test fun roundTripAndInvalidation() {
        val f = File.createTempFile("fpc", ".txt").also { it.deleteOnExit() }
        val k = FingerprintKey("content://x/1", 10, 20)
        val c = FingerprintCache(f)
        c.put(k, MediaFingerprint("content://x/1", true, 10, 42L, 3000L, 7L))
        c.put(FingerprintKey("bad", 1, 1), null)
        c.retainAndSave(setOf(k.encode(), FingerprintKey("bad", 1, 1).encode()))

        val reloaded = FingerprintCache(f)
        val (hit, fp) = reloaded.get(k)
        assertTrue(hit); assertEquals(42L, fp?.hash); assertEquals(3000L, fp?.durationMs)
        assertTrue(reloaded.get(FingerprintKey("bad", 1, 1)).let { it.first && it.second == null })
        assertFalse(reloaded.get(FingerprintKey("content://x/1", 11, 20)).first)
        assertNull(reloaded.get(FingerprintKey("zzz", 1, 1)).second)

        reloaded.retainAndSave(emptySet())
        assertFalse(FingerprintCache(f).get(k).first)
    }
}
