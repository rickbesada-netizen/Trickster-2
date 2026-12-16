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
    private var opening = false
    // The browser closes with a result when a website belongs to another profile.
    private val browser = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val id = r.data?.getStringExtra("profile")
        if (r.resultCode == RESULT_OK && id != null && AppLock.isOpen(this)) openProfile(id, r.data?.getStringExtra("url"))
    }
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
        for ((label, key) in listOf("Profiles" to "profiles", "Computers" to "computers", "Clients" to "clients",
                                    "Team" to "team", "PC jobs" to "jobs", "Sync" to "")) {
            tabs.addView(Ui.button(this, label, key == "profiles") { if (key.isNotEmpty()) tab = key; reload() },
                LinearLayout.LayoutParams(-2, -2).apply { rightMargin = 12 })
        }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }, Ui.lp(this, 14))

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
        root.addView(Ui.button(this, "Check for updates", false) {
            VersionGate.checkForUpdates(this)
        }, Ui.lp(this, 8))
        val lockBtn = Ui.button(this, "", false) {}
        fun lockLabel() { lockBtn.text = if (AppLock.enabled(this)) "App lock: on" else "App lock: off" }
        lockLabel()
        lockBtn.setOnClickListener {
            val on = !AppLock.enabled(this)
            if (on && !AppLock.available(this)) {
                Toast.makeText(this, "Set up a screen lock on this phone first.", Toast.LENGTH_LONG).show()
            } else { AppLock.setEnabled(this, on); lockLabel() }
        }
        root.addView(lockBtn, Ui.lp(this, 8))
        root.addView(Ui.button(this, "Sign out", false) {
            Cloud.signOut(); startActivity(Intent(this, LoginActivity::class.java)); finish()
        }, Ui.lp(this, 8).apply { bottomMargin = Ui.dp(this@MainActivity, 16) })
        setContentView(root)

        showProfiles(Cloud.cachedProfiles(), "Showing the last synced list...")
        reload()
    }

    /**
     * The last profile needs a few seconds to save its logins and stop. Opening another one before
     * that would put both in the same engine, so wait until the old one has gone.
     */
    private fun openProfile(id: String, url: String?, chromium: Boolean = false, triesLeft: Int = 40) {
        if (triesLeft == 40) { if (opening) return; opening = true }
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val busy = am.runningAppProcesses?.any { it.processName == "$packageName:browser" || it.processName == "$packageName:chromium" } == true
        if (busy && triesLeft > 0) {
            status.text = "Saving and closing the last profile..."
            status.postDelayed({ openProfile(id, url, chromium, triesLeft - 1) }, 250)
            return
        }
        opening = false
        if (isFinishing || isDestroyed) return
        status.text = ""
        // If you left the app while waiting, don't open a profile behind your back.
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) || !AppLock.isOpen(this)) return
        AppLock.stayingInside()
        browser.launch(Intent(this, if (chromium) ChromiumActivity::class.java else BrowserActivity::class.java).putExtra("profile", id)
            .putExtra("url", url).putExtra(AppLock.EXTRA_UNLOCKED, true))
    }

    override fun onStart() { super.onStart(); AppLock.onStart(this, LockActivity::class.java) }
    override fun onStop() { AppLock.onStop(); super.onStop() }

    private fun reload() {
        Ui.show(search, tab == "profiles"); Ui.show(attentionBtn.parent as android.view.View, tab == "profiles")
        status.text = "Syncing with your Trickster account..."
        thread {
            try {
                if (tab == "profiles") {
                    val p = Cloud.profiles()
                    runOnUiThread { showProfiles(p, "${p.size} profile(s) synced.") }
                } else if (tab == "clients") {
                    Cloud.ensureIdentity()
                    val c = Cloud.clients()
                    val act = try { Cloud.clientActivity() } catch (e: Exception) { emptyList() }
                    runOnUiThread { showClients(c, act) }
                } else if (tab == "team") {
                    Cloud.ensureIdentity()
                    val m = Cloud.members()
                    runOnUiThread { showTeam(m) }
                } else if (tab == "computers") {
                    val c = Cloud.computers()
                    val recent = try { Cloud.recentCommands() } catch (e: Exception) { emptyList() }
                    runOnUiThread { showComputers(c, recent) }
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

    private var computers: List<Cloud.Computer> = emptyList()

    private fun showComputers(c: List<Cloud.Computer>, recent: List<Cloud.Command>) {
        computers = c
        if (tab != "computers") return
        val online = c.count { it.online }
        status.text = if (c.isEmpty()) "No computers yet. Sign in to Trickster on Windows and open My Computers."
            else "$online of ${c.size} computer(s) online. Tap one to control it."
        list.removeAllViews()
        for (pc in c) {
            val card = Ui.card(this)
            card.addView(Ui.text(this, "🖥  ${pc.name}", 15f, Ui.TEXT, true))
            val openN = pc.openProfiles.length()
            card.addView(Ui.text(this, (if (pc.online) "Online" else "Offline") + if (openN > 0) "  ·  $openN profile(s) open" else "",
                13f, if (pc.online) Ui.ACCENT else Ui.MUTED))
            card.setOnClickListener { if (pc.online) computerActions(pc) else Toast.makeText(this, "${pc.name} is offline.", Toast.LENGTH_SHORT).show() }
            list.addView(card, Ui.lp(this, 8))
        }
        if (recent.isNotEmpty()) {
            list.addView(Ui.text(this, "Recent", 15f, Ui.TEXT, true), Ui.lp(this, 16))
            val names = c.associate { it.deviceId to it.name }
            for (r in recent) {
                val line = "${names[r.deviceId] ?: r.deviceId}: ${r.action}  ·  ${r.status}" + if (r.message.isNotBlank()) " - ${r.message}" else ""
                list.addView(Ui.text(this, line, 13f, if (r.status == "failed") Ui.BAD else Ui.MUTED), Ui.lp(this, 6))
            }
        }
    }

    private fun send(pc: Cloud.Computer, command: String, profileId: String? = null, args: org.json.JSONObject? = null) {
        thread {
            try {
                Cloud.sendCommand(pc.deviceId, command, profileId, args)
                runOnUiThread { Toast.makeText(this, "Sent to ${pc.name}. It does it within a few seconds.", Toast.LENGTH_LONG).show() }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, e.message ?: "Couldn't send", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun ask(title: String, hint: String, value: String = "", multiLine: Boolean = false, number: Boolean = false, done: (String) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val input = EditText(this).apply {
            this.hint = hint; setText(value)
            if (multiLine) { minLines = 4; isSingleLine = false }
            if (number) inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        box.addView(input)
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> done(input.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun computerActions(pc: Cloud.Computer) {
        AlertDialog.Builder(this).setTitle(pc.name)
            .setItems(arrayOf("Open by NO. (e.g. 14 or 3-8 or 1,5,20-25)", "Close all profiles", "Make new profiles", "Bulk assign proxies",
                "Health check: start", "Health check: results", "Back up all profiles")) { _, which ->
                when (which) {
                    0 -> ask("Open by NO.", "14  or  3-8  or  1,5,20-25") { v ->
                        if (v.isNotBlank()) send(pc, "manage", args = org.json.JSONObject().put("action", "open_many").put("numbers", v.trim())) }
                    1 -> AlertDialog.Builder(this).setMessage("Close every open profile on ${pc.name}?")
                        .setPositiveButton("Close all") { _, _ -> send(pc, "close_all") }.setNegativeButton("Cancel", null).show()
                    2 -> ask("Make new profiles", "How many", "10", number = true) { v ->
                        val n = v.toIntOrNull() ?: 0
                        if (n > 0) send(pc, "manage", args = org.json.JSONObject().put("action", "generate").put("count", n)) }
                    4 -> send(pc, "manage", args = org.json.JSONObject().put("action", "health_start"))
                    5 -> send(pc, "manage", args = org.json.JSONObject().put("action", "health_report"))
                    6 -> send(pc, "manage", args = org.json.JSONObject().put("action", "backup_all"))
                    else -> ask("Bulk assign proxies", "One per line: host:port:user:pass\nor 14,host:port:user:pass", multiLine = true) { v ->
                        if (v.isNotBlank()) send(pc, "manage", args = org.json.JSONObject().put("action", "bulk_proxy").put("text", v)) }
                }
            }.show()
    }

    // ---------- Clients ----------
    private var clientsCache: List<Cloud.Client> = emptyList()

    private fun bg(work: () -> Unit, ok: String? = null) {
        thread {
            try {
                work()
                runOnUiThread { if (ok != null) Toast.makeText(this, ok, Toast.LENGTH_LONG).show(); reload() }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, e.message ?: "Something went wrong", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun showClients(c: List<Cloud.Client>, activity: List<Cloud.AuditLine>) {
        clientsCache = c
        if (tab != "clients") return
        status.text = if (c.isEmpty()) "No clients yet. Add one, then send them their link." else "${c.size} client(s). Tap one for options."
        list.removeAllViews()
        list.addView(Ui.button(this, "+ Add client") { addClientDialog() }, Ui.lp(this, 0))
        for (cl in c) {
            val card = Ui.card(this)
            card.addView(Ui.text(this, "👤 ${cl.name}", 15f, Ui.TEXT, true))
            val bits = mutableListOf(when (cl.status) { "active" -> "Agreed"; "invited" -> "Link sent, not agreed yet"; else -> "Switched off" })
            if (cl.hasPhone) bits.add("phone set")
            if (cl.accessUntil.isNotBlank()) bits.add("until ${cl.accessUntil.take(10)}")
            if (cl.profiles.isNotEmpty()) bits.add("${cl.profiles.size} profile(s)")
            card.addView(Ui.text(this, bits.joinToString("  ·  "), 13f, if (cl.status == "active") Ui.ACCENT else Ui.MUTED))
            for (r in cl.requests) {
                card.addView(Ui.text(this, "${r.platform}: " + if (r.status == "received") "code arrived - tap to show" else "waiting for code",
                    13f, if (r.status == "received") Ui.WARN else Ui.MUTED))
            }
            card.setOnClickListener { clientActions(cl) }
            list.addView(card, Ui.lp(this, 8))
        }
        if (activity.isNotEmpty()) {
            list.addView(Ui.text(this, "Activity", 15f, Ui.TEXT, true), Ui.lp(this, 16))
            for (a in activity) list.addView(Ui.text(this, a.text, 13f, Ui.MUTED), Ui.lp(this, 4))
        }
    }

    private fun shareLink(name: String, link: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Hi $name, here's your private Trickster link: $link"), "Send ${name}'s link"))
    }

    private fun addClientDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val name = EditText(this).apply { hint = "Client's name" }
        val email = EditText(this).apply { hint = "Email (optional)" }
        box.addView(name); box.addView(email)
        AlertDialog.Builder(this).setTitle("Add client").setView(box)
            .setPositiveButton("Add") { _, _ ->
                val n = name.text.toString().trim()
                if (n.length < 2) { Toast.makeText(this, "Type the client's name first.", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                thread {
                    try {
                        val link = Cloud.addClient(n, email.text.toString())
                        runOnUiThread { reload(); shareLink(n, link) }
                    } catch (e: Exception) {
                        runOnUiThread { Toast.makeText(this, e.message ?: "Couldn't add", Toast.LENGTH_LONG).show() }
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun clientActions(cl: Cloud.Client) {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        for (r in cl.requests.filter { it.status == "received" }) items.add(act("Show ${r.platform} code") { showCode(r) })
        if (cl.status == "active") items.add(act("Get a code") { getCode(cl) })
        for (r in cl.requests) items.add(act("Cancel ${r.platform} request") { bg({ Cloud.cancelRequest(r.id) }, "Cancelled.") })
        items.add(act("Send their link") { shareLink(cl.name, cl.link) })
        items.add(act("Linked profiles") { linkProfiles(cl) })
        items.add(act("Access end date") {
            ask("Access for how many days?", "Days from today (empty = no end date)", number = true) { v ->
                bg({ Cloud.setClientAccess(cl.id, v.toIntOrNull() ?: 0) }, "Saved.") } })
        if (cl.status != "revoked") items.add(act("Switch off (erases their number and codes)") {
            AlertDialog.Builder(this).setMessage("Switch off ${cl.name}? Their phone number and any waiting codes are erased.")
                .setPositiveButton("Switch off") { _, _ -> bg({ Cloud.revokeClient(cl.id) }, "Switched off.") }
                .setNegativeButton("Cancel", null).show() })
        if (Cloud.isAdmin) items.add(act("Delete client") {
            AlertDialog.Builder(this).setMessage("Delete ${cl.name} for good, with their history?")
                .setPositiveButton("Delete") { _, _ -> bg({ Cloud.deleteClient(cl.id) }, "Deleted.") }
                .setNegativeButton("Cancel", null).show() })
        AlertDialog.Builder(this).setTitle(cl.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    private fun act(label: String, f: () -> Unit): Pair<String, () -> Unit> = label to f

    private fun getCode(cl: Cloud.Client) {
        val apps = cl.allowedApps
        AlertDialog.Builder(this).setTitle("Code for which app?")
            .setItems(apps.map { it.replaceFirstChar { c -> c.uppercase() } }.toTypedArray()) { _, i ->
                bg({ Cloud.requestCode(cl.id, apps[i]) },
                    "Asked. Have the ${apps[i]} code sent to ${cl.name}'s phone now; it shows here when it arrives.")
            }.show()
    }

    private fun showCode(r: Cloud.ClientReq) {
        thread {
            try {
                val code = Cloud.takeCode(r.id)
                runOnUiThread {
                    AlertDialog.Builder(this).setTitle("${r.platform} code")
                        .setMessage(code?.let { "$it\n\nThis is shown once and has now been erased." } ?: "No code yet, or it was already shown.")
                        .setPositiveButton("Done") { _, _ -> reload() }.show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, e.message ?: "Couldn't get the code", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun linkProfiles(cl: Cloud.Client) {
        val ids = all.map { it.id }
        if (ids.isEmpty()) { Toast.makeText(this, "Sync your profiles first (Profiles tab).", Toast.LENGTH_LONG).show(); return }
        val checked = ids.map { it in cl.profiles }.toBooleanArray()
        val start = checked.copyOf()
        AlertDialog.Builder(this).setTitle("${cl.name}'s profiles")
            .setMultiChoiceItems(all.map { "${it.number}. ${it.id}" }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("Save") { _, _ ->
                bg({ for (i in ids.indices) if (checked[i] != start[i]) Cloud.linkProfile(cl.id, ids[i], checked[i]) }, "Saved.")
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------- Team ----------
    private fun showTeam(m: List<Cloud.Member>) {
        if (tab != "team") return
        status.text = "${m.size} member(s). You're ${Cloud.role}."
        list.removeAllViews()
        if (Cloud.isAdmin) {
            list.addView(Ui.button(this, "+ Invite someone") {
                AlertDialog.Builder(this).setTitle("Invite as").setItems(arrayOf("Staff", "Admin")) { _, i ->
                    val role = if (i == 0) "staff" else "admin"
                    thread {
                        try {
                            val code = Cloud.createInvite(role)
                            runOnUiThread {
                                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,
                                    "Join my Trickster team: sign in to Trickster, open Members & Invites and enter this code: $code"), "Send invite code $code"))
                            }
                        } catch (e: Exception) {
                            runOnUiThread { Toast.makeText(this, e.message ?: "Couldn't create an invite", Toast.LENGTH_LONG).show() }
                        }
                    }
                }.show()
            }, Ui.lp(this, 0))
        }
        for (mem in m) {
            val card = Ui.card(this)
            card.addView(Ui.text(this, mem.email + if (mem.isYou) "  (you)" else "", 15f, Ui.TEXT, true))
            card.addView(Ui.text(this, mem.role.replaceFirstChar { it.uppercase() }, 13f, Ui.MUTED))
            if (Cloud.isAdmin && !mem.isYou && mem.role != "owner") card.setOnClickListener {
                AlertDialog.Builder(this).setTitle(mem.email).setItems(arrayOf("Make staff", "Make admin", "Remove from team")) { _, i ->
                    when (i) {
                        0 -> bg({ Cloud.setMemberRole(mem.userId, "staff") }, "Updated.")
                        1 -> bg({ Cloud.setMemberRole(mem.userId, "admin") }, "Updated.")
                        else -> AlertDialog.Builder(this).setMessage("Remove ${mem.email} from your team?")
                            .setPositiveButton("Remove") { _, _ -> bg({ Cloud.removeMember(mem.userId) }, "Removed.") }
                            .setNegativeButton("Cancel", null).show()
                    }
                }.show()
            }
            list.addView(card, Ui.lp(this, 8))
        }
    }

    /** Picks which computer does a profile change: its home computer if online, else asks. */
    private fun withComputer(p: Cloud.Profile, then: (Cloud.Computer) -> Unit) {
        thread {
            val list = try { Cloud.computers() } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, e.message ?: "Couldn't reach your computers", Toast.LENGTH_LONG).show() }; return@thread
            }
            val online = list.filter { it.online }
            runOnUiThread {
                val home = online.firstOrNull { it.name == p.homeComputer }
                when {
                    home != null -> then(home)
                    online.isEmpty() -> Toast.makeText(this, "None of your computers are online. Open Trickster on one first.", Toast.LENGTH_LONG).show()
                    online.size == 1 -> then(online[0])
                    else -> AlertDialog.Builder(this).setTitle("Which computer?")
                        .setItems(online.map { it.name }.toTypedArray()) { _, i -> then(online[i]) }.show()
                }
            }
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
            .setItems(arrayOf("Open on this phone", "Open on a computer", "Close on a computer", "Fingerprint details",
                "Client details", "Rename", "Group", "Proxy", "Run on my PC (a job)",
                "Open on this phone in Chromium (trial)")) { _, which ->
                when (which) {
                    0 -> {
                        openProfile(p.id, null)
                    }
                    9 -> openProfile(p.id, null, chromium = true)
                    3 -> fingerprintDialog(p)
                    1 -> withComputer(p) { pc -> send(pc, "open", p.id) }
                    2 -> withComputer(p) { pc -> send(pc, "close", p.id) }
                    4 -> clientDialog(p)
                    5 -> ask("Rename ${p.id}", "New name", p.id) { v ->
                        if (v.isNotBlank() && v != p.id) withComputer(p) { pc ->
                            send(pc, "manage", args = org.json.JSONObject().put("action", "rename").put("profile_id", p.id).put("new_name", v.trim())) } }
                    6 -> ask("Group for ${p.id}", "Group name (empty = no group)", p.group) { v ->
                        withComputer(p) { pc ->
                            send(pc, "manage", args = org.json.JSONObject().put("action", "group").put("profile_id", p.id).put("group", v.trim())) } }
                    7 -> proxyDialog(p)
                    else -> queueDialog(p)
                }
            }.show()
    }

    /**
     * Read-only view of the saved fingerprint configuration. Android browsing uses
     * GeckoView, so this screen explicitly distinguishes the saved Chromium profile
     * settings from properties the Android engine can apply on-device.
     */
    private fun fingerprintDialog(p: Cloud.Profile) {
        val cfg = p.config
        val viewport = cfg.optJSONObject("viewport") ?: org.json.JSONObject()
        val platform = cfg.optString("platform", "Not set")
        val ua = cfg.optString("user_agent", "Not set")
        val locale = cfg.optString("locale", "Not set")
        val timezone = cfg.optString("timezone_id", "Not set")
        val gpu = cfg.optString("webgl_renderer", "Not set")
        val cores = cfg.optInt("hardware_concurrency", 0).let { if (it > 0) it.toString() else "Not set" }
        val memory = cfg.optInt("device_memory", 0).let { if (it > 0) "$it GB" else "Not set" }
        val width = viewport.optInt("width", 0)
        val height = viewport.optInt("height", 0)
        val screen = if (width > 0 && height > 0) "$width × $height" else "Not set"
        val scale = cfg.optDouble("device_scale_factor", 0.0).let { if (it > 0) it.toString() else "Not set" }
        val details = listOf(
            "Saved profile fingerprint",
            "Platform: $platform",
            "User agent: $ua",
            "Viewport: $screen",
            "Device scale factor: $scale",
            "CPU cores: $cores",
            "Device memory: $memory",
            "WebGL renderer: $gpu",
            "Language: $locale",
            "Timezone: $timezone",
            "",
            "Engine compatibility",
            "Windows: uses the saved Chromium fingerprint settings.",
            "Android: this phone opens the profile in Firefox GeckoView. The saved Chromium user-agent and WebGL values are not forced onto GeckoView, so the browser identifies its actual engine."
        ).joinToString("\n")
        val body = TextView(this).apply {
            text = details
            textSize = 13f
            setTextColor(Ui.TEXT)
            setPadding(48, 24, 48, 24)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this).setTitle("Fingerprint · ${p.id}").setView(scroll)
            .setPositiveButton("Done", null).show()
    }

    private fun proxyDialog(p: Cloud.Profile) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val server = EditText(this).apply { hint = "Server, e.g. host:port"; setText(p.proxy.optString("server", "")) }
        val user = EditText(this).apply { hint = "Username"; setText(p.proxy.optString("username", "")) }
        val pass = EditText(this).apply { hint = "Password"; setText(p.proxy.optString("password", ""))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        box.addView(server); box.addView(user); box.addView(pass)
        AlertDialog.Builder(this).setTitle("Proxy for ${p.id}").setView(box)
            .setPositiveButton("Save") { _, _ ->
                withComputer(p) { pc ->
                    send(pc, "manage", args = org.json.JSONObject().put("action", "proxy").put("profile_id", p.id)
                        .put("server", server.text.toString().trim()).put("username", user.text.toString().trim())
                        .put("password", pass.text.toString()))
                }
            }.setNegativeButton("Cancel", null).show()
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
