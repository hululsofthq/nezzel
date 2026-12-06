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
        /** IPv4 (or a numeric last label): an address, never a site name. IPv6 hosts carry ':' and match nothing. */
        private val NUMERIC = Regex(".*\\.[0-9]+$")
        val None = AdultSites(emptySet())
        /** One domain per line, lower case, as scripts/update-adult-domains.sh writes it. */
        fun parse(lines: Sequence<String>) = AdultSites(lines.map(String::trim).filter(String::isNotEmpty).toHashSet())
    }
}
