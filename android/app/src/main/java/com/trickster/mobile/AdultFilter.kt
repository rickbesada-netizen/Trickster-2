package com.trickster.mobile

/** The same adult-site rules as the StrictBlocker add-on, read from its file so there is one list. */
class AdultFilter(private val source: String) {
    private fun list(name: String): List<String> {
        val body = Regex("const $name = (?:new Set\\()?\\[(.*?)]", RegexOption.DOT_MATCHES_ALL).find(source)?.groupValues?.get(1)
        val items = Regex("'([^']+)'").findAll(body ?: "").map { it.groupValues[1] }.toList()
        check(items.isNotEmpty()) { "StrictBlocker list $name is missing" }   // never browse unfiltered
        return items
    }

    private val hosts = list("ADULT_HOSTS")
    private val hints = list("ADULT_HINTS")
    private val safe = list("SEX_SAFE")

    fun blocks(rawHost: String?): Boolean {
        val host = rawHost?.lowercase()?.removePrefix("www.")?.trimEnd('.') ?: return false
        if (hosts.any { host == it || host.endsWith(".$it") }) return true
        val labels = host.split('.')
        return labels.any { l -> hints.any { it in l } || ("sex" in l && safe.none { it in l }) }
    }
}
