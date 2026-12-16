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
}
