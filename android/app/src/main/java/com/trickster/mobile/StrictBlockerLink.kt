package com.trickster.mobile

import android.content.Context
import android.net.Uri
import android.text.TextUtils

/**
 * Asks the StrictBlocker app whether a page may open, so its lists, schedules and adult filter work in here.
 * If StrictBlocker is installed but doesn't answer, the page is blocked. Without StrictBlocker, the
 * built-in adult-site filter still applies.
 */
class StrictBlockerLink(private val context: Context) {
    class Block(val title: String, val detail: String)

    private fun installed() = context.packageManager.resolveContentProvider(AUTHORITY, 0) != null

    /** Waits for another app, so never call this on the main thread. Null means the page may open. */
    fun check(url: String): Block? {
        if (!installed()) return null
        val answer = try { context.contentResolver.call(Uri.parse("content://$AUTHORITY"), "check", url, null) } catch (e: Exception) { null }
            ?: return Block("StrictBlocker isn't connected", "Open Trickster once while Strict Mode is off to connect it.")
        if (!answer.getBoolean("blocked", true)) return null
        return Block(answer.getString("title") ?: "This page is blocked", answer.getString("detail") ?: "")
    }

    companion object {
        private const val AUTHORITY = "com.example.appblocker.filter"

        fun page(block: Block): String = "data:text/html;charset=utf-8," + Uri.encode(
            "<!doctype html><meta name=viewport content='width=device-width'><title>Blocked</title>" +
            "<body style='margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;text-align:center;" +
            "background:#0d0d14;color:#eef0f8;font-family:sans-serif'><div style='padding:24px'><h2>" +
            TextUtils.htmlEncode(block.title) + "</h2><p>" + TextUtils.htmlEncode(block.detail) + "</p><p>StrictBlocker</p></div>")
    }
}
