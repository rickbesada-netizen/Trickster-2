package com.trickster.mobile

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.appcompat.app.AppCompatActivity
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.Autocomplete
import androidx.appcompat.app.AlertDialog
import org.mozilla.geckoview.WebExtension
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread
import java.io.File

/**
 * One profile in a REAL browser engine (Firefox's GeckoView), not Android's embedded WebView, so
 * sites such as Google accept sign-in. Each profile has its own storage folder, so logins stay
 * separate and are still there next time. Each profile runs in its own process; closing it
 * stops that process, so the next profile starts clean with its own proxy.
 */
class BrowserActivity : AppCompatActivity() {
    private lateinit var view: GeckoView
    private lateinit var session: GeckoSession
    private lateinit var address: EditText
    private var runtime: GeckoRuntime? = null
    private var canBack = false
    private lateinit var statusLine: android.widget.TextView
    private var port: WebExtension.Port? = null
    private var cookies: JSONArray? = null
    private var loaded = false
    private var forcing = false
    private lateinit var marker: File
    private var startUrl = ""
    private lateinit var fillBar: LinearLayout
    private lateinit var store: PasswordStore
    private lateinit var helperLine: android.widget.TextView
    private var pagePort: WebExtension.Port? = null
    private var pageOrigin = ""
    private var lastPrompt = ""
    private var proxyUser = ""
    private var proxyPass = ""
    private lateinit var browserLibrary: BrowserLibrary

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cloud.init(this)
        // Don't let an out-of-date build open a browsing session (belt-and-
        // suspenders alongside the check in MainActivity).
        VersionGate.check(this)
        if (VersionGate.outdated) { VersionGate.blockScreen(this); return }
        val pid = intent.getStringExtra("profile") ?: run { finish(); return }
        val prof = Cloud.cachedProfiles().firstOrNull { it.id == pid } ?: run { finish(); return }

        val dir = File(filesDir, "gecko/" + pid.replace(Regex("[^A-Za-z0-9_]"), "_")).apply { mkdirs() }
        marker = File(dir, ".pc_logins_imported")
        val lang = prof.config.optString("locale", "")

        val builder = GeckoRuntimeSettings.Builder()
            .arguments(arrayOf("-profile", dir.absolutePath))
            .remoteDebuggingEnabled(false)
        if (lang.isNotBlank()) builder.locales(arrayOf(lang))

        // the profile's proxy, handed to the engine through its start-up settings file
        if (prof.hasProxy) {
            val server = prof.proxy.optString("server", "").removePrefix("http://").removePrefix("https://")
            val host = server.substringBeforeLast(":"); val port = server.substringAfterLast(":").toIntOrNull() ?: 8080
            proxyUser = prof.proxy.optString("username", ""); proxyPass = prof.proxy.optString("password", "")
            val cfg = File(dir, "geckoview-config.yaml")
            cfg.writeText(
                "prefs:\n" +
                "  network.proxy.type: 1\n" +
                "  network.proxy.http: \"$host\"\n  network.proxy.http_port: $port\n" +
                "  network.proxy.ssl: \"$host\"\n  network.proxy.ssl_port: $port\n" +
                "  network.proxy.share_proxy_settings: true\n")
            builder.configFilePath(cfg.absolutePath)
        }
        runtime = GeckoRuntime.create(this, builder.build())
        store = PasswordStore(this, pid)
        browserLibrary = BrowserLibrary(this, pid)

        val settings = GeckoSessionSettings.Builder().apply {
            // No user-agent override: this engine is Firefox, and claiming to be Chrome on a Mac makes
            // Google's sign-in refuse it ("browser may not be secure"). It identifies as what it is.
            usePrivateMode(false)
        }.build()
        session = GeckoSession(settings)

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(s: GeckoSession, url: String?, perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if (url != null) {
                    address.setText(url)
                    if (url.startsWith("http://") || url.startsWith("https://")) browserLibrary.addHistory(url)
                }
            }
            override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) { canBack = canGoBack }
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(s: GeckoSession, p: Int) {
                progress.progress = p; progress.visibility = if (p in 1..99) View.VISIBLE else View.GONE
            }
        }
        // proxy sign-in
        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAuthPrompt(s: GeckoSession, prompt: GeckoSession.PromptDelegate.AuthPrompt): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                return if (proxyUser.isNotEmpty()) GeckoResult.fromValue(prompt.confirm(proxyUser, proxyPass))
                else GeckoResult.fromValue(prompt.dismiss())
            }
        }
        session.open(runtime!!)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8, 36, 8, 8) }
        address = Ui.input(this, "Search or type a link").apply {
            imeOptions = EditorInfo.IME_ACTION_GO; textSize = 14f
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        bar.addView(Ui.button(this, "Back", false) { if (canBack) session.goBack() },
            LinearLayout.LayoutParams(Ui.dp(this, 48), -2))
        bar.addView(Ui.button(this, "Forward", false) { session.goForward() },
            LinearLayout.LayoutParams(Ui.dp(this, 64), -2).apply { leftMargin = 4 })
        bar.addView(address, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 6; rightMargin = 6 })
        bar.addView(Ui.button(this, "Reload", false) { session.reload() },
            LinearLayout.LayoutParams(Ui.dp(this, 58), -2))
        bar.addView(Ui.button(this, "Close", false) { finish() }, LinearLayout.LayoutParams(-2, -2))
        view = GeckoView(this)
        view.setSession(session)
        val title = Ui.text(this, pid, 15f, Ui.TEXT, true).apply { setPadding(24, 30, 24, 0) }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        titleRow.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(Ui.button(this, "Bookmark", false) { bookmarkCurrentPage() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 24; rightMargin = 8 })
        titleRow.addView(Ui.button(this, "Library", false) { libraryDialog() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 24; rightMargin = 8 })
        titleRow.addView(Ui.button(this, "Passwords", false) { passwordsDialog() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 24; rightMargin = 8 })
        statusLine = Ui.text(this, "Loading your saved logins from the cloud...", 12f, Ui.MUTED).apply { setPadding(24, 0, 24, 4) }
        helperLine = Ui.text(this, "Password helper: waiting for a page...", 12f, Ui.MUTED).apply { setPadding(24, 0, 24, 4) }
        bar.setPadding(8, 8, 8, 8)
        fillBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(8, 4, 8, 4) }
        root.addView(titleRow); root.addView(statusLine); root.addView(helperLine); root.addView(fillBar); root.addView(bar); root.addView(progress, LinearLayout.LayoutParams(-1, Ui.dp(this, 3)))
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        startUrl = prof.startUrl.ifBlank { "https://www.google.com/" }

        // 1) get the logins saved by the Windows app   2) start the little helper inside the browser
        // 3) hand them over   4) open the page (or open it anyway after 10 seconds)
        if (marker.exists()) {
            // Already brought over once. From now on this phone profile keeps its OWN logins:
            // putting the (older) PC copies back every time would overwrite the newer ones.
            statusLine.text = "Using this phone's own saved logins. Tap here to reload the logins from your PC."
            statusLine.setOnClickListener { reloadFromPc(pid) }
            openStart()
        } else {
            thread {
                try { cookies = Cloud.cookies(pid) } catch (e: Exception) { cookies = JSONArray() }
                runOnUiThread { trySend() }
            }
        }
        // Always-on StrictBlocker adult-content filter, enforced inside the
        // browser engine so it holds even through a proxy/VPN. No message ports
        // needed - it just runs and blocks adult pages on its own.
        runtime!!.webExtensionController.ensureBuiltIn(
            "resource://android/assets/strictblocker/", "strictblocker@trickster"
        ).accept({ }, { e -> android.util.Log.w("Trickster", "StrictBlocker filter load failed", e) })

        runtime!!.webExtensionController.ensureBuiltIn("resource://android/assets/messaging/", "logins@trickster.app")
            .accept({ ext ->
                ext?.let { e -> session.webExtensionController.setMessageDelegate(e, object : WebExtension.MessageDelegate {
                    override fun onConnect(p: WebExtension.Port) {
                        pagePort = p
                        p.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, p2: WebExtension.Port) {
                                val m = message as? JSONObject ?: return
                                runOnUiThread { onPageMessage(m) }
                            }
                            override fun onDisconnect(p2: WebExtension.Port) { if (pagePort === p2) pagePort = null }
                        })
                    }
                }, "trickster-page") }
                ext?.setMessageDelegate(object : WebExtension.MessageDelegate {
                    override fun onConnect(p: WebExtension.Port) {
                        port = p
                        p.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, p2: WebExtension.Port) {
                                val m = message as? JSONObject ?: return
                                if (m.optString("type") == "done") runOnUiThread {
                                    statusLine.text = "Loaded ${m.optInt("ok")} of ${m.optInt("total")} saved logins from your PC. After this, the phone keeps its own logins."
                                    try { marker.writeText("ok") } catch (e: Exception) { }
                                    if (forcing) { forcing = false; session.reload() } else openStart()
                                } else runOnUiThread { trySend() }
                            }
                            override fun onDisconnect(p2: WebExtension.Port) { port = null }
                        })
                        runOnUiThread { trySend() }
                    }
                }, "trickster")
            }, { runOnUiThread { statusLine.text = "Couldn't start the login helper."; openStart() } })
        Handler(Looper.getMainLooper()).postDelayed({ if (!loaded) { statusLine.text = "Opened without the saved logins (took too long)."; openStart() } }, 10000)
    }

    private fun trySend() {
        val c = cookies ?: return
        val p = port ?: return
        if (loaded && !forcing) return
        if (c.length() == 0) { statusLine.text = "No saved logins from your PC for this profile yet."; openStart(); return }
        val list = JSONArray()
        for (i in 0 until c.length()) {
            val o = c.getJSONObject(i)
            val domain = o.optString("domain", "")
            if (domain.isBlank()) continue
            val path = o.optString("path", "/")
            val secure = o.optBoolean("secure", false) || o.optString("name").startsWith("__Secure-") || o.optString("name").startsWith("__Host-")
            val j = JSONObject().put("url", (if (secure) "https://" else "http://") + domain.trimStart('.') + path)
                .put("name", o.optString("name")).put("value", o.optString("value", ""))
                .put("path", path).put("secure", secure).put("httpOnly", o.optBoolean("httpOnly", false))
            if (domain.startsWith(".")) j.put("domain", domain)
            when (o.optString("sameSite", "")) { "Lax" -> j.put("sameSite", "lax"); "Strict" -> j.put("sameSite", "strict"); "None" -> j.put("sameSite", "no_restriction") }
            val exp = o.optDouble("expires", -1.0)
            if (exp > 0) j.put("expirationDate", exp)
            list.put(j)
        }
        statusLine.text = "Putting ${list.length()} saved logins into this profile..."
        p.postMessage(JSONObject().put("type", "cookies").put("cookies", list))
        cookies = null
    }

    private fun hostOf(origin: String) = try { java.net.URI(origin).host ?: origin } catch (e: Exception) { origin }

    private fun onPageMessage(m: JSONObject) {
        val origin = m.optString("origin")
        when (m.optString("type")) {
            "hello" -> { pageOrigin = origin; fillBar.visibility = View.GONE; helperLine.text = "Password helper: on ${hostOf(origin)}" }
            "focus" -> { pageOrigin = origin; helperLine.text = "Password helper: login box tapped on ${hostOf(origin)} (${store.forDomain(hostOf(origin)).size} saved)"; showFillBar() }
            "capture" -> {
                helperLine.text = "Password helper: saw a password typed on ${hostOf(origin)} (${m.optString("pass").length} characters, email ${if (m.optString("user").isBlank()) "not found" else "found"})"
                offerSave(origin, m.optString("user"), m.optString("pass"))
            }
        }
    }

    private fun showFillBar() {
        val logins = store.forDomain(hostOf(pageOrigin))
        fillBar.removeAllViews()
        if (logins.isEmpty()) { fillBar.visibility = View.GONE; return }
        fillBar.addView(Ui.text(this, "Tap to fill:", 12f, Ui.MUTED).apply { setPadding(8, 12, 12, 0) })
        for (l in logins) {
            fillBar.addView(Ui.button(this, l.username.ifBlank { "(no email)" }, true) { fill(l) },
                LinearLayout.LayoutParams(-2, -2).apply { rightMargin = 8 })
        }
        fillBar.visibility = View.VISIBLE
    }

    private fun fill(l: Autocomplete.LoginEntry) {
        val port = pagePort
        if (port != null) {
            port.postMessage(JSONObject().put("type", "fill").put("user", l.username).put("pass", l.password))
            return
        }
        // backup: fill by running a small script in the page
        val js = "(function(u,p){function v(e){var r=e.getBoundingClientRect();return r.width>0&&r.height>0&&!e.disabled}" +
            "function set(el,x){Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(el,x);" +
            "el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}))}" +
            "var pw=[].slice.call(document.querySelectorAll('input[type=password]')).filter(v)[0];" +
            "var us=[].slice.call(document.querySelectorAll('input[type=email],input[type=text],input[type=tel],input:not([type])')).filter(function(e){return v(e)&&!e.readOnly})[0];" +
            "if(us&&!us.value)set(us,u);if(pw)set(pw,p)})(" + JSONObject.quote(l.username) + "," + JSONObject.quote(l.password) + ")"
        session.loadUri("javascript:" + android.net.Uri.encode(js))
        helperLine.text = "Password helper: no link to the page, tried the backup fill"
    }

    private fun offerSave(origin: String, user: String, pass: String) {
        if (pass.isEmpty() || origin.isEmpty()) return
        val key = "$origin|$user|$pass"
        if (key == lastPrompt) return
        lastPrompt = key
        val have = store.forDomain(hostOf(origin)).firstOrNull { it.username == user }
        if (have != null && have.password == pass) return
        AlertDialog.Builder(this).setTitle(if (have != null) "Update saved password?" else "Save password?")
            .setMessage("${user.ifBlank { "(no email found)" }}\non ${hostOf(origin)}\n\nSaved only on this phone, in this profile.")
            .setPositiveButton(if (have != null) "Update" else "Save") { _, _ ->
                store.save(Autocomplete.LoginEntry.Builder().origin(origin).username(user).password(pass).build())
                android.widget.Toast.makeText(this, "Saved", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Not now", null).show()
    }

    private fun passwordsDialog() {
        val origin = if (pageOrigin.isNotBlank()) pageOrigin else "https://" + address.text.toString().substringAfter("://").substringBefore("/")
        val host = hostOf(origin)
        val saved = store.forDomain(host)
        val items = ArrayList<String>()
        for (l in saved) items.add("Fill: " + l.username)
        items.add("Add a password for $host")
        if (saved.isNotEmpty()) items.add("Delete a saved password for $host")
        AlertDialog.Builder(this).setTitle("Passwords on this phone").setItems(items.toTypedArray()) { _, i ->
            when {
                i < saved.size -> fill(saved[i])
                i == saved.size -> addDialog(origin, host)
                else -> deleteDialog(saved)
            }
        }.show()
    }

    private fun addDialog(origin: String, host: String) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val u = EditText(this).apply { hint = "Email or username" }
        val p = EditText(this).apply { hint = "Password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        box.addView(u); box.addView(p)
        AlertDialog.Builder(this).setTitle("Add a password for $host").setView(box)
            .setPositiveButton("Save") { _, _ ->
                if (u.text.isNotBlank() && p.text.isNotEmpty()) {
                    store.save(Autocomplete.LoginEntry.Builder().origin(origin).username(u.text.toString().trim()).password(p.text.toString()).build())
                    android.widget.Toast.makeText(this, "Saved", android.widget.Toast.LENGTH_SHORT).show()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun deleteDialog(saved: Array<Autocomplete.LoginEntry>) {
        AlertDialog.Builder(this).setTitle("Delete which one?")
            .setItems(saved.map { it.username }.toTypedArray()) { _, i -> store.delete(saved[i].origin, saved[i].username) }
            .setNegativeButton("Cancel", null).show()
    }


    private fun bookmarkCurrentPage() {
        val url = address.text.toString().trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            android.widget.Toast.makeText(this, "Open a website before bookmarking.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val name = EditText(this).apply {
            setSingleLine(true)
            setText(url)
            setSelection(text.length)
            hint = "Bookmark name"
        }
        AlertDialog.Builder(this).setTitle("Save bookmark").setMessage(url).setView(name)
            .setPositiveButton("Save") { _, _ ->
                browserLibrary.addBookmark(url, name.text.toString().trim())
                android.widget.Toast.makeText(this, "Bookmark saved in this profile.", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun libraryDialog() {
        val bookmarks = browserLibrary.bookmarks()
        val history = browserLibrary.history()
        val labels = ArrayList<String>()
        val urls = ArrayList<String>()
        for (i in 0 until bookmarks.length()) {
            val item = bookmarks.optJSONObject(i) ?: continue
            labels.add("★ " + item.optString("title", item.optString("url")))
            urls.add(item.optString("url"))
        }
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            labels.add("↗ " + item.optString("url"))
            urls.add(item.optString("url"))
        }
        AlertDialog.Builder(this).setTitle("This profile's library")
            .setItems(arrayOf("Open saved item", "Manage bookmarks", "Clear browsing history", "Share bookmarks")) { _, which ->
                when (which) {
                    0 -> if (labels.isEmpty()) {
                        android.widget.Toast.makeText(this, "No bookmarks or history yet.", android.widget.Toast.LENGTH_SHORT).show()
                    } else AlertDialog.Builder(this).setTitle("Bookmarks and recent history")
                        .setItems(labels.toTypedArray()) { _, index -> urls.getOrNull(index)?.let { session.loadUri(it) } }
                        .setNegativeButton("Close", null).show()
                    1 -> manageBookmarks()
                    2 -> AlertDialog.Builder(this).setMessage("Clear this profile's browsing history? Bookmarks and saved website logins will not be changed.")
                        .setPositiveButton("Clear") { _, _ -> browserLibrary.clearHistory(); android.widget.Toast.makeText(this, "History cleared.", android.widget.Toast.LENGTH_SHORT).show() }
                        .setNegativeButton("Cancel", null).show()
                    3 -> shareBookmarks()
                }
            }.setNegativeButton("Close", null).show()
    }

    /** Shares only bookmark titles and URLs; it never exports cookies, passwords, or profile identity. */
    private fun shareBookmarks() {
        val rows = browserLibrary.bookmarks()
        if (rows.length() == 0) {
            android.widget.Toast.makeText(this, "No bookmarks to share.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val text = buildString {
            append("Trickster bookmarks\n\n")
            for (i in 0 until rows.length()) {
                val item = rows.optJSONObject(i) ?: continue
                append(item.optString("title", item.optString("url")))
                append('\n')
                append(item.optString("url"))
                append("\n\n")
            }
        }.trim()
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_SUBJECT, "Trickster bookmarks")
            putExtra(android.content.Intent.EXTRA_TEXT, text)
        }
        startActivity(android.content.Intent.createChooser(intent, "Share bookmarks"))
    }

    private fun manageBookmarks() {
        val rows = browserLibrary.bookmarks()
        if (rows.length() == 0) {
            android.widget.Toast.makeText(this, "No bookmarks saved in this profile.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val items = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
        AlertDialog.Builder(this).setTitle("Choose a bookmark")
            .setItems(items.map { it.optString("title", it.optString("url")) }.toTypedArray()) { _, index ->
                val item = items[index]
                val url = item.optString("url")
                AlertDialog.Builder(this).setTitle(item.optString("title", url))
                    .setItems(arrayOf("Open", "Rename", "Remove")) { _, action ->
                        when (action) {
                            0 -> session.loadUri(url)
                            1 -> {
                                val name = EditText(this).apply {
                                    setSingleLine(true)
                                    setText(item.optString("title", url))
                                    setSelection(text.length)
                                    hint = "Bookmark name"
                                }
                                AlertDialog.Builder(this).setTitle("Rename bookmark").setView(name)
                                    .setPositiveButton("Save") { _, _ ->
                                        browserLibrary.updateBookmarkTitle(url, name.text.toString().trim())
                                        android.widget.Toast.makeText(this, "Bookmark renamed.", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                    .setNegativeButton("Cancel", null).show()
                            }
                            2 -> AlertDialog.Builder(this).setMessage("Remove this bookmark? This will not affect browsing history or saved website logins.")
                                .setPositiveButton("Remove") { _, _ ->
                                    browserLibrary.removeBookmark(url)
                                    android.widget.Toast.makeText(this, "Bookmark removed.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                                .setNegativeButton("Cancel", null).show()
                        }
                    }.setNegativeButton("Close", null).show()
            }.setNegativeButton("Close", null).show()
    }

    private fun reloadFromPc(pid: String) {
        statusLine.text = "Loading your saved logins from the cloud..."
        forcing = true
        thread {
            try { cookies = Cloud.cookies(pid) } catch (e: Exception) { cookies = JSONArray() }
            runOnUiThread { trySend() }
        }
    }

    private fun openStart() {
        if (loaded) return
        loaded = true
        session.loadUri(startUrl)
    }

    private fun go(t: String) {
        val s = t.trim(); if (s.isEmpty()) return
        session.loadUri(if (s.contains(" ") || !s.contains(".")) "https://www.google.com/search?q=" + java.net.URLEncoder.encode(s, "UTF-8")
                        else if (s.startsWith("http")) s else "https://$s")
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && canBack) { session.goBack(); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        try { session.close() } catch (e: Exception) { }
        try { runtime?.shutdown() } catch (e: Exception) { }
        // let it save logins, then end this browser process so the next profile starts fresh
        Handler(Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 4000)
    }
}
