package dev.ahmed.savlino.domain

/**
 * Adult sites are refused before any network (owner 2026-12-06, same list and rules as the desktop app):
 * a host matches when it, or any parent domain down to two labels, is on the list. The list holds registrable
 * domains and their hosts, never a bare public suffix, so a parent like `co.uk` never matches.
 */
class AdultSites(private val domains: Set<String>) {
    fun blocks(host: String?): Boolean {
        val clean = host?.trim()?.trimEnd('.')?.lowercase()?.removePrefix("www.").orEmpty()
        if (clean.isEmpty() || NUMERIC.matches(clean) || '.' !in clean) return false
        var candidate = clean
        while (candidate.count { it == '.' } >= 1) {
            if (candidate in domains) return true
            candidate = candidate.substringAfter('.')
        }
        return false
    }

    companion object {
        /** Extractors of the platforms Nezzel knows: they age-gate non-adult videos too (YouTube), so their 18+ flag never blocks. */
        private val KNOWN = listOf("youtube", "facebook", "instagram", "tiktok", "twitter", "reddit", "vimeo", "dailymotion",
            "threads", "linkedin", "pinterest", "bluesky", "bsky", "twitch", "soundcloud", "spotify", "telegram")

        /** yt-dlp marked the video 18+ on a site that is not a known platform (Generic or any other extractor). Missing data is never a block. */
        fun blockedByAge(extractorKey: String?, ageLimit: Int?): Boolean {
            val key = extractorKey?.trim()?.lowercase().orEmpty()
            return key.isNotEmpty() && (ageLimit ?: 0) >= 18 && KNOWN.none { key.startsWith(it) }
        }

        /** IPv4 (or a numeric last label): an address, never a site name. IPv6 hosts carry ':' and match nothing. */
        private val NUMERIC = Regex(".*\\.[0-9]+$")
        val None = AdultSites(emptySet())
        /** One domain per line, lower case, as scripts/update-adult-domains.sh writes it. */
        fun parse(lines: Sequence<String>) = AdultSites(lines.map(String::trim).filter(String::isNotEmpty).toHashSet())
    }
}
