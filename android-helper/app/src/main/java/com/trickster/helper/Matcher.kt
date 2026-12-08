package com.trickster.helper

/**
 * Decides whether a text message is a verification code from one of the supported apps
 * (TikTok, Instagram, Facebook, YouTube). Which of those a client has allowed is enforced by the server.
 * Anything else (bank codes, personal messages, other apps) returns null and is never looked at again.
 */
object Matcher {
    data class Hit(val platform: String, val code: String)

    val apps = listOf("tiktok", "instagram", "facebook", "youtube")
    fun label(platform: String) = when (platform) {
        "tiktok" -> "TikTok"; "instagram" -> "Instagram"; "facebook" -> "Facebook"; "youtube" -> "YouTube"
        else -> "App"
    }

    private val codePatterns = listOf(
        Regex("""(?<!\d)(\d{3}[ -]?\d{3})(?!\d)\s+is your""", RegexOption.IGNORE_CASE),
        Regex("""code[^0-9]{0,25}(\d{3}[ -]?\d{3}|\d{4,8})(?!\d)""", RegexOption.IGNORE_CASE),
        Regex("""(?:use|enter)\s+(\d{3}[ -]?\d{3}|\d{4,8})(?!\d)""", RegexOption.IGNORE_CASE),
        Regex("""(?<![\d.])(\d{4,8})(?![\d.])"""),
    )

    fun parse(body: String): Hit? {
        val lower = body.lowercase()
        val platform = apps.firstOrNull { it in lower } ?: return null
        for (p in codePatterns) {
            val m = p.find(body) ?: continue
            val code = m.groupValues[1].replace(Regex("[ -]"), "")
            if (code.length in 4..8) return Hit(platform, code)
        }
        return null
    }
}
