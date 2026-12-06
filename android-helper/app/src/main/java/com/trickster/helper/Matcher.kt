package com.trickster.helper

/**
 * Decides whether a text message is a TikTok or Instagram verification code.
 * Anything else (bank codes, personal messages, other apps) returns null and is never looked at again.
 */
object Matcher {
    data class Hit(val platform: String, val code: String)

    private val codePatterns = listOf(
        Regex("""(?<!\d)(\d{3}[ -]?\d{3})(?!\d)\s+is your""", RegexOption.IGNORE_CASE),
        Regex("""code[^0-9]{0,25}(\d{3}[ -]?\d{3}|\d{4,8})(?!\d)""", RegexOption.IGNORE_CASE),
        Regex("""(?:use|enter)\s+(\d{3}[ -]?\d{3}|\d{4,8})(?!\d)""", RegexOption.IGNORE_CASE),
        Regex("""(?<![\d.])(\d{4,8})(?![\d.])"""),
    )

    fun parse(body: String): Hit? {
        val lower = body.lowercase()
        val platform = when {
            "tiktok" in lower -> "tiktok"
            "instagram" in lower -> "instagram"
            else -> return null
        }
        for (p in codePatterns) {
            val m = p.find(body) ?: continue
            val code = m.groupValues[1].replace(Regex("[ -]"), "")
            if (code.length in 4..8) return Hit(platform, code)
        }
        return null
    }
}
