package dev.ahmed.savlino.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdultSitesTest {
    private val sites = AdultSites.parse(sequenceOf("example-adult.com", "cdn.mixed.net", ""))

    @Test fun hostOrAnyParentOnTheListIsBlockedAndNothingElse() {
        mapOf(
            "example-adult.com" to true, "www.example-adult.com" to true, "ara.example-adult.com" to true,
            "EXAMPLE-ADULT.COM." to true, "cdn.mixed.net" to true, "a.cdn.mixed.net" to true,
            // A sibling or the shared parent of a listed host is not the listed site.
            "mixed.net" to false, "img.mixed.net" to false, "notexample-adult.com" to false,
            "youtube.com" to false, "com" to false, "" to false, null to false, "192.168.1.10" to false,
        ).forEach { (host, blocked) -> assertEquals(blocked, sites.blocks(host), host.toString()) }
    }

    @Test fun theBundledListNeverBlocksGeneralSitesAndStillBlocksRealAdultOnes() {
        val file = java.io.File("../app/src/main/assets/adult/domains.txt")
        val real = AdultSites.parse(file.readLines().asSequence())
        val general = "youtube.com youtu.be facebook.com fb.watch instagram.com tiktok.com x.com twitter.com reddit.com imgur.com " +
            "tumblr.com pinterest.com vimeo.com dailymotion.com twitch.tv linkedin.com threads.net bsky.app t.me google.com " +
            "wikipedia.org github.com archive.org mega.nz mediafire.com drive.google.com dropbox.com filefactory.com keep2share.cc " +
            "imgbox.com imagebam.com pixhost.to igg-games.com soundcloud.com bilibili.com rumble.com 9gag.com ok.ru vk.com beder.mr"
        general.split(" ").forEach { host ->
            assertFalse(real.blocks(host), host); assertFalse(real.blocks("sub.$host"), "sub.$host")
        }
        listOf("erome.com", "redgifs.com", "xvideos.com", "pornhub.com").forEach { host ->
            assertTrue(real.blocks(host), host); assertTrue(real.blocks("sub.$host"), "sub.$host")
        }
    }

    @Test fun matchingIgnoresTheDeviceLocale() {
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr"))
        try {
            assertTrue(AdultSites.parse(sequenceOf("idle-adult.com")).blocks("IDLE-ADULT.COM"))
            assertFalse(AdultSites.blockedByAge("YOUTUBE", 18)) // Turkish lower-casing would turn the I into a dotless one
            assertTrue(AdultSites.blockedByAge("GENERIC", 18))
        } finally { java.util.Locale.setDefault(before) }
    }

    @Test fun ageFlagBlocksOnlyTheGenericExtractor() {
        listOf(
            Triple("Generic", 18, true), Triple("Generic", 21, true),
            Triple("Youtube", 18, false), Triple("Bilibili", 18, false), Triple("Niconico", 18, false), Triple("Crunchyroll", 18, false),
            Triple("SomeUnknownKey", 18, false),
            Triple("Generic", 17, false), Triple("Generic", 0, false), Triple("Generic", null, false),
            Triple(null, 18, false), Triple("", 18, false),
        ).forEach { (key, age, blocked) -> assertEquals(blocked, AdultSites.blockedByAge(key, age), "$key $age") }
    }
}
