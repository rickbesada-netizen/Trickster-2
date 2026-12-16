package com.trickster.mobile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Android-only bookmark and visit history store. Separate from Gecko profile data and cloud logins. */
class BrowserLibrary(context: Context, profileId: String) {
    private val prefs = context.getSharedPreferences(
        "trickster_browser_library_" + profileId.replace(Regex("[^A-Za-z0-9_]"), "_"),
        Context.MODE_PRIVATE
    )

    @Synchronized fun addHistory(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val rows = JSONArray(prefs.getString("history", "[]") ?: "[]")
        val item = JSONObject().put("url", url).put("visitedAt", System.currentTimeMillis())
        val next = JSONArray()
        next.put(item)
        for (i in 0 until rows.length()) {
            val old = rows.optJSONObject(i) ?: continue
            if (old.optString("url") != url && next.length() < 499) next.put(old)
        }
        prefs.edit().putString("history", next.toString()).apply()
    }

    @Synchronized fun bookmarks(): JSONArray = JSONArray(prefs.getString("bookmarks", "[]") ?: "[]")
    @Synchronized fun history(): JSONArray = JSONArray(prefs.getString("history", "[]") ?: "[]")

    @Synchronized fun addBookmark(url: String, title: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val rows = bookmarks()
        for (i in 0 until rows.length()) if (rows.optJSONObject(i)?.optString("url") == url) return
        rows.put(JSONObject().put("url", url).put("title", title.ifBlank { url }).put("savedAt", System.currentTimeMillis()))
        prefs.edit().putString("bookmarks", rows.toString()).apply()
    }

    @Synchronized fun updateBookmarkTitle(url: String, title: String) {
        val rows = bookmarks()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            if (item.optString("url") == url) item.put("title", title.ifBlank { url })
        }
        prefs.edit().putString("bookmarks", rows.toString()).apply()
    }

    @Synchronized fun removeBookmark(url: String) {
        val rows = bookmarks()
        val next = JSONArray()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            if (item.optString("url") != url) next.put(item)
        }
        prefs.edit().putString("bookmarks", next.toString()).apply()
    }

    @Synchronized fun clearHistory() { prefs.edit().remove("history").apply() }

    /** Named sets of tabs. Only addresses and titles are kept, never logins. */
    @Synchronized fun tabSets(): JSONArray = JSONArray(prefs.getString("tab_sets", "[]") ?: "[]")

    @Synchronized fun saveTabSet(name: String, tabs: JSONArray, active: Int) {
        val next = JSONArray().put(JSONObject().put("name", name).put("tabs", tabs).put("active", active)
            .put("savedAt", System.currentTimeMillis()))
        val rows = tabSets()
        for (i in 0 until rows.length()) {
            val old = rows.optJSONObject(i) ?: continue
            if (old.optString("name") != name && next.length() < 30) next.put(old)
        }
        prefs.edit().putString("tab_sets", next.toString()).apply()
    }

    @Synchronized fun removeTabSet(name: String) {
        val next = JSONArray(); val rows = tabSets()
        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { if (it.optString("name") != name) next.put(it) }
        prefs.edit().putString("tab_sets", next.toString()).apply()
    }

    var blockTrackers: Boolean
        get() = prefs.getBoolean("block_trackers", true)
        set(v) { prefs.edit().putBoolean("block_trackers", v).apply() }
    var httpsOnly: Boolean
        get() = prefs.getBoolean("https_only", false)
        set(v) { prefs.edit().putBoolean("https_only", v).apply() }
    var blockedTotal: Int
        get() = prefs.getInt("blocked_total", 0)
        set(v) { prefs.edit().putInt("blocked_total", v).apply() }

    /** Never includes passwords, website logins, history, proxies or fingerprint settings. */
    fun exportText(): String = JSONObject().put("bookmarks", bookmarks()).put("tab_sets", tabSets())
        .put("block_trackers", blockTrackers).put("https_only", httpsOnly).toString()

    /** Adds what's missing and keeps everything already here. */
    @Synchronized fun importText(text: String) {
        val o = JSONObject(text)
        o.optJSONArray("bookmarks")?.let { rows ->
            for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { addBookmark(it.optString("url"), it.optString("title")) }
        }
        o.optJSONArray("tab_sets")?.let { rows ->
            val have = tabSets().let { t -> (0 until t.length()).mapNotNull { t.optJSONObject(it)?.optString("name") } }
            for (i in rows.length() - 1 downTo 0) rows.optJSONObject(i)?.let {
                val tabs = it.optJSONArray("tabs")
                if (tabs != null && it.optString("name") !in have) saveTabSet(it.optString("name"), tabs, it.optInt("active"))
            }
        }
        blockTrackers = o.optBoolean("block_trackers", blockTrackers)
        httpsOnly = o.optBoolean("https_only", httpsOnly)
    }
}
