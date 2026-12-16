package com.trickster.mobile

import android.content.Context
import org.json.JSONObject

/** "Always open this website in that profile". Kept on this phone only. */
class SiteRoutes(context: Context) {
    private val prefs = context.getSharedPreferences("trickster_site_routes", Context.MODE_PRIVATE)

    fun all(): Map<String, String> {
        val o = JSONObject(prefs.getString("routes", "{}") ?: "{}")
        return o.keys().asSequence().associateWith { o.optString(it) }
    }

    fun set(host: String, profileId: String?) {
        val o = JSONObject(prefs.getString("routes", "{}") ?: "{}")
        if (profileId == null) o.remove(clean(host)) else o.put(clean(host), profileId)
        prefs.edit().putString("routes", o.toString()).commit()
    }

    /** The profile for this address, or null. Covers subdomains; the most exact rule wins. */
    fun profileFor(host: String): String? = match(all(), host)

    companion object {
        fun clean(host: String) = host.lowercase().removePrefix("www.").trim('.')
        fun match(rules: Map<String, String>, host: String): String? {
            val h = clean(host)
            return rules.entries.filter { h == it.key || h.endsWith("." + it.key) }.maxByOrNull { it.key.length }?.value
        }
    }
}
