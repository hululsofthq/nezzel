package dev.ahmed.savlino.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The decode-size math behind list and grid thumbnails: tiles that crop must never be fed a picture smaller than themselves. */
class ThumbnailSizeTest {
    @Test fun coverKeepsBothSidesAtLeastTheTile() {
        // (source w, h, tile w, h) -> decode size
        val table = listOf(
            listOf(1080, 1920, 323, 428, 323, 575), // portrait photo in a 3:4 tile: was 180x320, upscaled 1.8x
            listOf(1080, 1920, 320, 320, 320, 569),
            listOf(1920, 1080, 320, 320, 569, 320),
            listOf(1000, 1000, 320, 180, 320, 320),
            listOf(100, 100, 320, 320, 100, 100),   // tiny stays tiny, never upscaled
            listOf(300, 2000, 320, 320, 150, 1000), // narrow strip: full size would pass 4x the tile area, so halve it
            listOf(200, 400, 320, 320, 200, 400),   // small strip within the cap: untouched
            listOf(4000, 3001, 321, 321, 428, 321), // odd sizes round up so no side drops below the tile
        )
        for (r in table) {
            val sw = r[0]; val sh = r[1]; val tw = r[2]; val th = r[3]; val ew = r[4]; val eh = r[5]

            val (w, h) = coverSize(sw, sh, tw, th)
            assertEquals("$sw x $sh into $tw x $th", ew to eh, w to h)
            if (w < sw && sw >= tw && sh >= th) assertTrue(w >= tw && h >= th)
        }
    }

    @Test fun extremeShapesNeverDecodeFarPastTheTile() {
        // A long screenshot and a wide panorama would need ~15,000 px on one side to cover the tile.
        for ((sw, sh) in listOf(1080 to 50000, 50000 to 1080, 100 to 20000)) {
            val (w, h) = coverSize(sw, sh, 323, 428)
            assertTrue("$sw x $sh -> $w x $h", w.toLong() * h <= 4L * 323 * 428)
        }
    }

    @Test fun fitKeepsTheIntegerBehaviourOfLists() {
        assertEquals(108 to 192, fitSize(1080, 1920, 320, 180))
        assertEquals(1000 to 1000, fitSize(1000, 1000, 1000, 1000))
        assertEquals(50 to 20, fitSize(50, 20, 320, 180))
    }

    @Test fun rotatedVideosSwapSides() {
        assertEquals(1080 to 1920, orientedSize(1920, 1080, 90))
        assertEquals(1080 to 1920, orientedSize(1920, 1080, 270))
        assertEquals(1920 to 1080, orientedSize(1920, 1080, 180))
        assertEquals(1920 to 1080, orientedSize(1920, 1080, 0))
    }
}
