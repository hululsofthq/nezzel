package dev.ahmed.savlino.report

import dev.ahmed.savlino.usage.UsageKeys
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exactly what one "Suggest an idea" sends: the picked cards, a site name, the person's text and four context values.
 * No name, device model, IDs or links. Never log it.
 */
object Idea {
    enum class Kind(val key: String) { OWN_MUSIC("own_music"), SITE("site"), PLAYER("player"), OTHER("other") }

    const val TEXT_CAP = 500
    private val languages = setOf("ar", "en", "fr")
    private val bareName = Regex("[a-z0-9][a-z0-9-]{0,39}")
    private val urlLike = Regex("(?i)\\b[a-z][a-z0-9+.-]*://\\S*|\\bwww\\.\\S+")
    /** A host with a path (`example.com/watch/123`): a link without its scheme. A bare site name stays. */
    private val hostWithPath = Regex("(?i)\\b[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,63}(:[0-9]{1,5})?/\\S*")
    private val ipv4 = Regex("\\b[0-9]{1,3}(\\.[0-9]{1,3}){3}\\b(:[0-9]{1,5})?(/\\S*)?")
    /** Full form, or any form with `::`; a time such as 12:30:45 is left alone. */
    private val ipv6 = Regex("(?i)\\[?(\\b([0-9a-f]{1,4}:){7}[0-9a-f]{1,4}\\b|([0-9a-f]{1,4}(:[0-9a-f]{1,4})*)?::([0-9a-f]{1,4}(:[0-9a-f]{1,4})*)?)\\]?(:[0-9]{1,5})?(/\\S*)?")

    fun canSend(kinds: Set<Kind>, text: String) = kinds.isNotEmpty() || text.isNotBlank()

    /** A typed site or link as its registrable name (or a bare name such as "tiktok"); never a path or query. */
    fun site(typed: String): String? {
        val value = typed.trim().lowercase()
        if (value.isEmpty()) return null
        return Report.site(if ("://" in value) value else "https://$value") ?: value.takeIf(bareName::matches)
    }

    /** Capped at [TEXT_CAP]; links (with or without a scheme) and IP addresses are removed. */
    fun text(value: String) = value.take(TEXT_CAP).replace(urlLike, "").replace(hostWithPath, "").replace(ipv4, "").replace(ipv6, "").trim()

    /** Build.MANUFACTURER as the usage ping sends it: lowercased letters and digits, never the model. */
    fun brand(manufacturer: String?) = UsageKeys.brand(manufacturer).removePrefix(UsageKeys.BRAND)

    /** [site] is sent only with the site card picked. */
    fun json(kinds: Set<Kind>, site: String?, text: String, appVersion: String, language: String, sdk: Int, manufacturer: String?): String =
        JSONObject().apply {
            put("v", 1)
            put("kinds", JSONArray(Kind.entries.filter { it in kinds }.map { it.key }))
            put("site", site?.takeIf { Kind.SITE in kinds }?.let(::site) ?: JSONObject.NULL)
            put("text", text(text))
            put("app", Report.version(appVersion) ?: "?")
            put("lang", language.takeIf { it in languages } ?: "other")
            put("sdk", sdk)
            put("brand", brand(manufacturer))
        }.toString()
}
