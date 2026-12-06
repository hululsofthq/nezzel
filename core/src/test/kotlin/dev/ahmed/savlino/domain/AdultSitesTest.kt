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
}
