package com.trickster.mobile

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Downloads the new version inside the app and opens Android's installer. Android itself refuses
 * the file unless it is signed with the same key. The browser link stays as a way out if this fails.
 */
object AppUpdate {
    fun start(a: Activity, url: String, build: Int, required: Boolean) {
        if (a.isFinishing || a.isDestroyed) return
        var stop = false
        val box = AlertDialog.Builder(a).setTitle("Downloading the update").setMessage("Starting...").setCancelable(false)
            .setNegativeButton("Use my web browser") { _, _ -> stop = true; browser(a, url, required) }
        if (!required) box.setNeutralButton("Cancel") { _, _ -> stop = true }
        val dialog = box.show()
        thread {
            val file = try {
                fetch(a, url, build, { stop }) { text -> a.runOnUiThread { if (dialog.isShowing) dialog.setMessage(text) } }
            } catch (e: Exception) { null }
            a.runOnUiThread {
                if (stop || a.isFinishing || a.isDestroyed) return@runOnUiThread
                dialog.dismiss()
                if (file != null) ready(a, file, url, required) else failed(a, url, build, required)
            }
        }
    }

    private fun fetch(a: Activity, url: String, build: Int, stopped: () -> Boolean, say: (String) -> Unit): File? {
        val dir = File(a.cacheDir, "updates").apply { mkdirs() }
        val done = File(dir, "trickster-$build.apk")
        if (done.exists() && valid(a, done, build)) return done
        dir.listFiles()?.forEach { it.delete() }
        val part = File(dir, "download-${System.nanoTime()}.part")
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 30000; setRequestProperty("User-Agent", "Trickster")
        }
        try {
            if (c.responseCode != 200) return null
            val total = c.contentLengthLong; var got = 0L; var shown = -1L
            c.inputStream.use { input -> part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (stopped()) { part.delete(); return null }
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); got += n
                    val mb = got / 1_000_000
                    if (mb != shown) { shown = mb; say("$mb MB" + if (total > 0) " of ${total / 1_000_000} MB" else "") }
                }
            } }
        } finally { c.disconnect() }
        if (!valid(a, part, build) || !part.renameTo(done)) { part.delete(); return null }
        return done
    }

    private fun valid(a: Activity, f: File, build: Int): Boolean {
        val info = a.packageManager.getPackageArchiveInfo(f.path, 0) ?: return false
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
        return info.packageName == a.packageName && code >= build
    }

    private fun ready(a: Activity, f: File, url: String, required: Boolean) {
        val d = AlertDialog.Builder(a).setTitle("Update ready").setCancelable(!required)
            .setMessage("Tap Install, then confirm. The first time, Android asks you to allow installs from Trickster.")
            .setPositiveButton("Install", null)
            .setNegativeButton("Use my web browser") { _, _ -> browser(a, url, required) }.show()
        // Set here so the box stays open: you may come back from the settings screen and tap again.
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { install(a, f, url, required) }
        install(a, f, url, required)
    }

    private fun install(a: Activity, f: File, url: String, required: Boolean) {
        try {
            val uri = FileProvider.getUriForFile(a, a.packageName + ".updates", f)
            a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { browser(a, url, required) }
    }

    private fun failed(a: Activity, url: String, build: Int, required: Boolean) {
        AlertDialog.Builder(a).setTitle("The download didn't finish").setCancelable(!required)
            .setMessage("Check your connection and free space, then try again.")
            .setPositiveButton("Try again") { _, _ -> start(a, url, build, required) }
            .setNegativeButton("Use my web browser") { _, _ -> browser(a, url, required) }.show()
    }

    private fun browser(a: Activity, url: String, required: Boolean) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { }
        if (required) a.finishAffinity()
    }
}
