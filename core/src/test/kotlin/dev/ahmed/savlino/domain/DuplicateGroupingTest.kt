package dev.ahmed.savlino.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DuplicateGroupingTest {
    private fun img(id: String, hash: Long, size: Long? = null, head: Long? = null) = MediaFingerprint(id, false, size, hash, null, head)
    private fun vid(id: String, hash: Long, dur: Long) = MediaFingerprint(id, true, null, hash, dur)
    private fun groups(vararg f: MediaFingerprint) = DuplicateGrouping.group(f.toList()).map { it.memberIds }

    @Test fun hammingTable() {
        assertEquals(0, DuplicateGrouping.hamming(0, 0))
        assertEquals(64, DuplicateGrouping.hamming(0, -1L))
        assertEquals(3, DuplicateGrouping.hamming(0b1011, 0))
    }

    @Test fun thresholdBoundary() {
        val six = (1L shl 6) - 1
        val seven = (1L shl 7) - 1
        assertEquals(listOf(listOf("a", "b")), groups(img("a", 0), img("b", six)))
        assertTrue(groups(img("a", 0), img("b", seven)).isEmpty())
    }

    @Test fun identicalAndNear() {
        assertEquals(listOf(listOf("a", "b", "c")), groups(img("a", 5), img("b", 5), img("c", 4)))
    }

    @Test fun differentStaySingletonsAndAreOmitted() {
        assertTrue(groups(img("a", 0), img("b", -1L)).isEmpty())
    }

    @Test fun imageNeverGroupsWithVideo() {
        assertTrue(groups(img("a", 7), vid("b", 7, 5000)).isEmpty())
    }

    @Test fun videoDurationMustMatchWithinOneSecond() {
        assertEquals(listOf(listOf("a", "b")), groups(vid("a", 1, 5000), vid("b", 1, 5900)))
        assertTrue(groups(vid("a", 1, 5000), vid("b", 1, 6100)).isEmpty())
    }

    @Test fun noChaining() {
        // a-b 5 bits, b-c 5 bits (on other bits), a-c 10 bits: c must not join a's group via b
        val a = 0L
        val b = 0b11111L
        val c = 0b11111L or (0b11111L shl 5)
        assertEquals(listOf(listOf("a", "b")), groups(img("a", a), img("b", b), img("c", c)))
    }

    @Test fun exactFastPathIgnoresPictureHash() {
        assertEquals(listOf(listOf("a", "b")), groups(img("a", 0, 100, 9), img("b", -1L, 100, 9)))
        assertTrue(groups(img("a", 0, 100, 9), img("b", -1L, 101, 9)).isEmpty())
    }

    @Test fun dHashOrdersBrightness() {
        val flatDescending = IntArray(72) { 100 - it % 9 }
        assertEquals(-1L, DuplicateGrouping.dHash(flatDescending))
        assertEquals(0L, DuplicateGrouping.dHash(IntArray(72) { it % 9 }))
    }

    @Test fun cacheKeyInvalidatesOnChange() {
        val base = FingerprintKey("u", 10, 20).encode()
        assertEquals(base, FingerprintKey("u", 10, 20).encode())
        assertTrue(base != FingerprintKey("u", 11, 20).encode())
        assertTrue(base != FingerprintKey("u", 10, 21).encode())
        assertTrue(base != FingerprintKey("v", 10, 20).encode())
    }
}
