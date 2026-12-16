package com.trickster.mobile

import android.app.Activity
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.URLUtil
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Saves files that a page sends. The browser engine has already fetched them, so a download uses
 * the same login and proxy as the page itself.
 */
class Downloads(private val activity: Activity) {
    private val running = AtomicInteger(0)
    val active: Int get() = running.get()

    fun offer(response: WebResponse) {
        val body = response.body ?: return
        fun header(name: String) = response.headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        val mime = header("Content-Type")?.substringBefore(";")?.trim()?.ifBlank { null }
        val name = URLUtil.guessFileName(response.uri, header("Content-Disposition"), mime)
        val size = header("Content-Length")?.toLongOrNull()?.let { " (${android.text.format.Formatter.formatFileSize(activity, it)})" } ?: ""
        if (activity.isFinishing) { discard(body); return }
        var accepted = false
        AlertDialog.Builder(activity).setTitle("Download this file?").setMessage(name + size)
            .setPositiveButton("Download") { _, _ -> accepted = true; save(name, mime, body) }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { if (!accepted) discard(body) }.show()
    }

    private fun discard(body: InputStream) { thread { try { body.close() } catch (e: Exception) { } } }

    private fun toast(s: String) = activity.runOnUiThread { Toast.makeText(activity.applicationContext, s, Toast.LENGTH_LONG).show() }

    private fun save(name: String, mime: String?, body: InputStream) {
        running.incrementAndGet()
        toast("Downloading $name")
        thread {
            try {
                val where = body.use { if (Build.VERSION.SDK_INT >= 29) toDownloads(name, mime, it) else toAppFolder(name, it) }
                toast("Saved $name to $where")
            } catch (e: Exception) {
                toast("Couldn't download $name: ${e.message ?: "connection lost"}")
            } finally { running.decrementAndGet() }
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun toDownloads(name: String, mime: String?, input: InputStream): String {
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            if (mime != null) put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Trickster")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no storage available")
        try {
            (resolver.openOutputStream(uri) ?: error("no storage available")).use { input.copyTo(it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null) // never leave half a file behind
            throw e
        }
        return "Downloads/Trickster"
    }

    private fun toAppFolder(name: String, input: InputStream): String {
        val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: error("no storage available")
        var file = File(dir, name); var n = 1
        while (file.exists()) file = File(dir, "${name.substringBeforeLast(".")} (${n++}).${name.substringAfterLast(".", "bin")}")
        try { file.outputStream().use { input.copyTo(it) } } catch (e: Exception) { file.delete(); throw e }
        return file.path
    }
}
