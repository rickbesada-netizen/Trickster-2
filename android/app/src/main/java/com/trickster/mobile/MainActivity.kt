package com.trickster.mobile

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private var tab = "profiles"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cloud.init(this)
        // Force the newest version - block an old build (e.g. one without the
        // adult-content filter) from being used to get around it.
        VersionGate.check(this)
        if (!Cloud.signedIn) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG)
            setPadding(Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 40), Ui.dp(this@MainActivity, 16), 0)
        }
        root.addView(Ui.text(this, "Trickster", 24f, Ui.TEXT, true))
        root.addView(Ui.text(this, Cloud.email ?: "", 13f, Ui.MUTED))

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabs.addView(Ui.button(this, "Profiles") { tab = "profiles"; reload() }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(Ui.button(this, "PC jobs", false) { tab = "jobs"; reload() }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 12 })
        tabs.addView(Ui.button(this, "Sync", false) { reload() }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 12 })
        root.addView(tabs, Ui.lp(this, 14))

        status = Ui.text(this, "", 13f, Ui.MUTED)
        root.addView(status, Ui.lp(this, 10))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Ui.button(this, "Sign out", false) {
            Cloud.signOut(); startActivity(Intent(this, LoginActivity::class.java)); finish()
        }, Ui.lp(this, 8).apply { bottomMargin = Ui.dp(this@MainActivity, 16) })
        setContentView(root)

        showProfiles(Cloud.cachedProfiles(), "Showing the last synced list...")
        reload()
    }

    private fun reload() {
        status.text = "Syncing with your Trickster account..."
        thread {
            try {
                if (tab == "profiles") {
                    val p = Cloud.profiles()
                    runOnUiThread { showProfiles(p, "${p.size} profile(s) synced.") }
                } else {
                    val j = Cloud.jobs()
                    runOnUiThread { showJobs(j) }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = e.message ?: "Sync failed." }
            }
        }
    }

    private fun showProfiles(p: List<Cloud.Profile>, msg: String) {
        if (tab != "profiles") return
        status.text = if (p.isEmpty()) "No profiles yet. Create or sync them in the Windows app first." else msg
        list.removeAllViews()
        for ((i, prof) in p.withIndex()) {
            val c = Ui.card(this)
            c.addView(Ui.text(this, "${i + 1}.  ${prof.id}", 15f, Ui.TEXT, true))
            val bits = mutableListOf<String>()
            if (prof.group.isNotBlank()) bits.add(prof.group)
            bits.add(if (prof.hasProxy) "proxy set" else "no proxy")
            c.addView(Ui.text(this, bits.joinToString("  -  "), 13f, if (prof.hasProxy) Ui.MUTED else Ui.BAD))
            c.setOnClickListener { chooseAction(prof) }
            list.addView(c, Ui.lp(this, 8))
        }
    }

    private fun showJobs(j: List<Cloud.Job>) {
        if (tab != "jobs") return
        status.text = if (j.isEmpty()) "No jobs yet. Open a profile and choose 'Run on my PC'." else "Latest ${j.size} job(s). A PC or server running Trickster's worker does them."
        list.removeAllViews()
        for (job in j) {
            val c = Ui.card(this)
            c.addView(Ui.text(this, job.profileId, 15f, Ui.TEXT, true))
            val first = job.pages.optJSONObject(0)
            val what = first?.optString("url", "") ?: ""
            c.addView(Ui.text(this, "${job.status.uppercase()}  -  $what", 13f, if (job.status == "failed") Ui.BAD else Ui.MUTED))
            list.addView(c, Ui.lp(this, 8))
        }
    }

    private fun chooseAction(p: Cloud.Profile) {
        AlertDialog.Builder(this).setTitle(p.id)
            .setItems(arrayOf("Open on this phone", "Run on my PC (a job)")) { _, which ->
                if (which == 0) startActivity(Intent(this, BrowserActivity::class.java).putExtra("profile", p.id))
                else queueDialog(p)
            }.show()
    }

    private fun queueDialog(p: Cloud.Profile) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val url = EditText(this).apply { hint = "https://..."; setText(p.startUrl.ifBlank { "https://www.youtube.com/" }) }
        val secs = EditText(this).apply { hint = "Seconds to stay"; setText("60"); inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        box.addView(url); box.addView(secs)
        AlertDialog.Builder(this).setTitle("Run on my PC").setView(box)
            .setPositiveButton("Queue it") { _, _ ->
                val s = secs.text.toString().toIntOrNull() ?: 60
                thread {
                    try {
                        Cloud.queueJob(p.id, url.text.toString().trim(), s, true)
                        runOnUiThread { Toast.makeText(this, "Queued. Your PC picks it up when its worker is running.", Toast.LENGTH_LONG).show() }
                    } catch (e: Exception) {
                        runOnUiThread { Toast.makeText(this, e.message ?: "Couldn't queue it", Toast.LENGTH_LONG).show() }
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }
}
