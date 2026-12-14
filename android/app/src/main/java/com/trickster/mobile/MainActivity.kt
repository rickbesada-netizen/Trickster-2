package com.trickster.mobile

import android.widget.Button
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
    private var all: List<Cloud.Profile> = emptyList()
    private var attentionOnly = false
    private lateinit var search: EditText
    private lateinit var attentionBtn: Button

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

        search = Ui.input(this, "Search NO., name, client or account")
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { render() }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        root.addView(search, Ui.lp(this, 12))
        val filters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filters.addView(Ui.button(this, "All profiles", false) { attentionOnly = false; render() }, LinearLayout.LayoutParams(0, -2, 1f))
        attentionBtn = Ui.button(this, "Needs attention", false) { attentionOnly = true; render() }
        filters.addView(attentionBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 12 })
        root.addView(filters, Ui.lp(this, 8))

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
        all = p
        val n = p.count { it.needsAttention }
        attentionBtn.text = if (n > 0) "Needs attention ($n)" else "Needs attention"
        if (tab != "profiles") return
        status.text = if (p.isEmpty()) "No profiles yet. Create or sync them in the Windows app first."
            else if (n > 0) "$msg  $n signed-in profile(s) need opening soon to stay signed in." else msg
        render()
    }

    private fun lastUsedText(ts: Double): String {
        if (ts <= 0) return ""
        val days = ((System.currentTimeMillis() / 1000.0 - ts) / 86400).toInt()
        return when {
            days <= 0 -> "used today"
            days == 1 -> "used yesterday"
            days < 14 -> "used $days days ago"
            else -> "used ${days / 7} weeks ago"
        }
    }

    private fun render() {
        if (tab != "profiles") return
        val q = search.text.toString().trim().lowercase()
        val shown = all.filter { prof ->
            (!attentionOnly || prof.needsAttention) && (q.isEmpty() ||
                (if (q.all { it.isDigit() }) prof.number.toString() == q
                 else "${prof.id} ${prof.client} ${prof.account}".lowercase().contains(q)))
        }
        list.removeAllViews()
        for (prof in shown.take(300)) {
            val c = Ui.card(this)
            c.addView(Ui.text(this, "${prof.number}.  ${prof.id}", 15f, Ui.TEXT, true))
            if (prof.client.isNotBlank() || prof.account.isNotBlank())
                c.addView(Ui.text(this, "👤 " + listOf(prof.client.ifBlank { "No client" }, prof.account).filter { it.isNotBlank() }.joinToString("  ·  "), 13f, Ui.ACCENT))
            val bits = mutableListOf<String>()
            if (prof.group.isNotBlank()) bits.add(prof.group)
            bits.add(if (prof.hasProxy) "proxy set" else "no proxy")
            if (prof.homeComputer.isNotBlank()) bits.add("🖥 ${prof.homeComputer}")
            c.addView(Ui.text(this, bits.joinToString("  -  "), 13f, if (prof.hasProxy) Ui.MUTED else Ui.BAD))
            val (label, color) = when (prof.googleState) {
                "signed_in" -> "Google: signed in" to Ui.ACCENT
                "getting_old" -> "Google: open soon" to Ui.WARN
                "expired" -> "Google: signed out" to Ui.BAD
                else -> "" to Ui.MUTED
            }
            val used = lastUsedText(prof.lastUsed)
            val line = listOf(label, used).filter { it.isNotBlank() }.joinToString("  ·  ")
            if (line.isNotBlank()) c.addView(Ui.text(this, line, 13f, color))
            c.setOnClickListener { chooseAction(prof) }
            list.addView(c, Ui.lp(this, 8))
        }
        if (shown.size > 300) list.addView(Ui.text(this, "Showing the first 300 of ${shown.size}. Search to narrow it down.", 13f, Ui.MUTED), Ui.lp(this, 8))
        if (shown.isEmpty() && all.isNotEmpty()) list.addView(Ui.text(this, "No profiles match.", 13f, Ui.MUTED), Ui.lp(this, 8))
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
            .setItems(arrayOf("Open on this phone", "Client details", "Run on my PC (a job)")) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, BrowserActivity::class.java).putExtra("profile", p.id))
                    1 -> clientDialog(p)
                    else -> queueDialog(p)
                }
            }.show()
    }

    private fun clientDialog(p: Cloud.Profile) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val name = EditText(this).apply { hint = "Client name"; setText(p.client) }
        val account = EditText(this).apply { hint = "Account (email or username)"; setText(p.account) }
        box.addView(name); box.addView(account)
        box.addView(TextView(this).apply { text = "Don't put passwords here."; textSize = 12f })
        AlertDialog.Builder(this).setTitle("Profile ${p.number} · ${p.id}").setView(box)
            .setPositiveButton("Save") { _, _ ->
                thread {
                    try {
                        Cloud.updateClient(p.id, name.text.toString(), account.text.toString())
                        runOnUiThread {
                            Toast.makeText(this, "Saved. Your PC picks it up within a couple of minutes.", Toast.LENGTH_LONG).show()
                            showProfiles(Cloud.cachedProfiles(), status.text.toString())
                        }
                    } catch (e: Exception) {
                        runOnUiThread { Toast.makeText(this, e.message ?: "Couldn't save", Toast.LENGTH_LONG).show() }
                    }
                }
            }.setNegativeButton("Cancel", null).show()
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
