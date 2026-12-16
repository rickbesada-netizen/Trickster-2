package com.trickster.mobile

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

// Forces Trickster to run the newest version. On startup it checks the latest
// published build number; if this install is older, it shows a blocking,
// non-dismissable "update required" screen - so an old build (e.g. one without
// the adult-content filter) can't be used to get around it. It fails OPEN only
// when the check can't reach the network (so the app isn't bricked offline),
// and any build new enough to run this check already carries the filter.
object VersionGate {
    private const val VERSION_URL =
        "https://github.com/rickbesada-netizen/trickster-2/releases/download/android/version.json"
    private const val DOWNLOAD_URL =
        "https://github.com/rickbesada-netizen/trickster-2/releases/download/android/Trickster-Android.apk"

    @Volatile
    var outdated = false
        private set

    fun check(activity: Activity) {
        thread {
            try {
                val conn = (URL(VERSION_URL).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "Trickster")
                }
                val txt = conn.inputStream.bufferedReader().use { it.readText() }
                val latest = JSONObject(txt).optInt("build", 0)
                if (latest > currentBuild(activity)) {
                    outdated = true
                    activity.runOnUiThread { if (!activity.isFinishing) blockScreen(activity) }
                }
            } catch (e: Exception) {
                // Offline / unreachable: allow, don't brick the app.
            }
        }
    }

    // User-triggered update check. Unlike the startup version gate, this never
    // blocks the app: it reports the result and lets the user choose whether to update.
    fun checkForUpdates(activity: Activity) {
        val checking = AlertDialog.Builder(activity)
            .setTitle("Checking for updates")
            .setMessage("Looking for the latest Android version of Trickster...")
            .setCancelable(false)
            .create()
        checking.show()
        thread {
            try {
                val conn = (URL(VERSION_URL).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "Trickster")
                }
                val latest = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optInt("build", 0)
                val current = currentBuild(activity)
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    checking.dismiss()
                    if (latest <= 0) {
                        AlertDialog.Builder(activity).setTitle("Couldn't check for updates")
                            .setMessage("The update server did not return a valid version number. Try again later.")
                            .setPositiveButton("OK", null).show()
                    } else if (latest > current) {
                        AlertDialog.Builder(activity).setTitle("Update available")
                            .setMessage("A newer version of Trickster is available.\n\nInstalled build: $current\nLatest build: $latest")
                            .setPositiveButton("Update now") { _, _ ->
                                try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))) }
                                catch (_: Exception) {
                                    android.widget.Toast.makeText(activity, "Couldn't open the download page.", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                            .setNegativeButton("Later", null).show()
                    } else {
                        AlertDialog.Builder(activity).setTitle("You're up to date")
                            .setMessage("You're using the latest available Android build (build $current).")
                            .setPositiveButton("OK", null).show()
                    }
                }
            } catch (_: Exception) {
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    checking.dismiss()
                    AlertDialog.Builder(activity).setTitle("Couldn't check for updates")
                        .setMessage("Check your internet connection and try again.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }
    }

    private fun currentBuild(activity: Activity): Int = try {
        val pi = activity.packageManager.getPackageInfo(activity.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt()
        else @Suppress("DEPRECATION") pi.versionCode
    } catch (e: Exception) {
        Int.MAX_VALUE
    }

    fun blockScreen(activity: Activity) {
        AlertDialog.Builder(activity)
            .setCancelable(false)
            .setTitle("Update required")
            .setMessage("A newer version of Trickster is required. Please update to continue.")
            .setPositiveButton("Update") { _, _ ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL)))
                } catch (e: Exception) {
                }
                activity.finishAffinity()
            }
            .show()
    }
}
