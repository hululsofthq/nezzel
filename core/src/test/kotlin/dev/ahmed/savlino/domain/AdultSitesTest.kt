package dev.ahmed.savlino.domain

import kotlin.test.Test
import kotlin.test.assertEquals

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

    @Test fun ageFlagBlocksOnlyOutsideTheKnownPlatforms() {
        listOf(
            // known platforms age-gate non-adult videos too: never blocked by the flag
            Triple("Youtube", 18, false), Triple("Facebook", 18, false), Triple("Instagram", 18, false), Triple("TikTok", 18, false),
            Triple("Twitter", 18, false), Triple("Reddit", 18, false), Triple("Vimeo", 18, false), Triple("Dailymotion", 18, false),
            Triple("Generic", 18, true), Triple("SomeTube", 21, true),
            Triple("Generic", 17, false), Triple("Generic", 0, false), Triple("Generic", null, false),
            Triple(null, 18, false), Triple("", 18, false),
        ).forEach { (key, age, blocked) -> assertEquals(blocked, AdultSites.blockedByAge(key, age), "$key $age") }
    }
}
