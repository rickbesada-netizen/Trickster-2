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
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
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
    private companion object { const val MAX_TABS = 20 }

    private lateinit var view: GeckoView
    private val tabs = ArrayList<Tab>()
    private lateinit var tab: Tab
    private val session: GeckoSession get() = tab.session
    private var canBack: Boolean get() = tab.canBack; set(v) { tab.canBack = v }
    private var pagePort: WebExtension.Port? get() = tab.pagePort; set(v) { tab.pagePort = v }
    private var pageOrigin: String get() = tab.pageOrigin; set(v) { tab.pageOrigin = v }
    private var loginHelper: WebExtension? = null
    private lateinit var tabsBtn: android.widget.Button
    private lateinit var findBar: LinearLayout
    private lateinit var findText: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var downloads: Downloads
    private val sitePermissions = SitePermissions(this)
    private lateinit var profile: Cloud.Profile
    private var blocked = 0
    private lateinit var routes: SiteRoutes
    private val stayHere = HashSet<String>()
    private var backupPassword = ""
    private val saveFile = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { it?.let(::writeBackup) }
    private val openFile = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { it?.let(::readBackup) }
    private lateinit var address: EditText
    private var runtime: GeckoRuntime? = null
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
    private var lastPrompt = ""
    private var proxyUser = ""
    private var proxyPass = ""
    private lateinit var browserLibrary: BrowserLibrary

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cloud.init(this)
        // Only a fresh launch from the unlocked app skips the lock; a restored screen never does.
        if (savedInstanceState == null && intent.getBooleanExtra(AppLock.EXTRA_UNLOCKED, false)) AppLock.markUnlocked()
        // Don't let an out-of-date build open a browsing session (belt-and-
        // suspenders alongside the check in MainActivity).
        VersionGate.check(this)
        if (VersionGate.outdated) { VersionGate.blockScreen(this); return }
        val pid = intent.getStringExtra("profile") ?: run { finish(); return }
        val prof = Cloud.cachedProfiles().firstOrNull { it.id == pid } ?: run { finish(); return }

        profile = prof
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
                "  network.proxy.share_proxy_settings: true\n" +
                // video calls must not go around the proxy
                "  media.peerconnection.ice.proxy_only_if_behind_proxy: true\n")
            builder.configFilePath(cfg.absolutePath)
        }
        runtime = GeckoRuntime.create(this, builder.build())
        store = PasswordStore(this, pid)
        browserLibrary = BrowserLibrary(this, pid)
        applyHttpsOnly()

        downloads = Downloads(this)
        routes = SiteRoutes(this)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        tab = Tab(null).also { tabs.add(it) }
        tab.session.open(runtime!!)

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
        bar.addView(Ui.button(this, "Close", false) { askToClose() }, LinearLayout.LayoutParams(-2, -2))
        view = GeckoView(this)
        view.setSession(session)
        val title = Ui.text(this, pid, 15f, Ui.TEXT, true).apply { setPadding(24, 30, 24, 0) }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        titleRow.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        tabsBtn = Ui.button(this, "Tabs 1", false) { tabsDialog() }
        titleRow.addView(tabsBtn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 24; rightMargin = 8 })
        titleRow.addView(Ui.button(this, "Passwords", false) { passwordsDialog() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 24; rightMargin = 8 })
        titleRow.addView(Ui.button(this, "Menu", false) { menuDialog() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 24; rightMargin = 8 })
        statusLine = Ui.text(this, "Loading your saved logins from the cloud...", 12f, Ui.MUTED).apply { setPadding(24, 0, 24, 4) }
        helperLine = Ui.text(this, "Password helper: waiting for a page...", 12f, Ui.MUTED).apply { setPadding(24, 0, 24, 4) }
        bar.setPadding(8, 8, 8, 8)
        fillBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(8, 4, 8, 4) }
        root.addView(titleRow); root.addView(statusLine); root.addView(helperLine); root.addView(fillBar); root.addView(bar); root.addView(progressBar, LinearLayout.LayoutParams(-1, Ui.dp(this, 3)))
        buildFindBar(); root.addView(findBar)
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        startUrl = intent.getStringExtra("url")?.takeIf { isWeb(it) } ?: prof.startUrl.ifBlank { "https://www.google.com/" }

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
                loginHelper = ext
                tabs.forEach { linkLoginHelper(it) }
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

    /** One open page. All tabs share this profile's logins and proxy. */
    private inner class Tab(var waitingUrl: String?, val openedByPage: Boolean = false, val isPrivate: Boolean = false) {
        // No user-agent override: this engine is Firefox, and claiming to be Chrome on a Mac makes
        // Google's sign-in refuse it ("browser may not be secure"). It identifies as what it is.
        val session = GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(isPrivate)
            .useTrackingProtection(isPrivate || browserLibrary.blockTrackers).build())
        var url = waitingUrl ?: ""
        var title = ""
        var canBack = false
        var progress = 0
        var pagePort: WebExtension.Port? = null
        var pageOrigin = ""
        val current get() = this === this@BrowserActivity.tab
        val label get() = (if (isPrivate) "Private: " else "") + title.ifBlank { url.substringAfter("://").ifBlank { "New tab" } }

        init {
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLocationChange(s: GeckoSession, url: String?, perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                    if (url == null || (url == "about:blank" && waitingUrl != null)) return
                    this@Tab.url = url; title = ""
                    if (current) address.setText(url)
                    if (!isPrivate && isWeb(url)) browserLibrary.addHistory(url)
                }
                override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) { canBack = canGoBack }
                override fun onLoadRequest(s: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? =
                    if (isPrivate || !isWeb(request.uri)) null else checkRoute(request.uri)
                override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                    if (tabs.size >= MAX_TABS) { s.loadUri(uri); return null }
                    val t = Tab(null, openedByPage = true, isPrivate = isPrivate).also { it.url = uri; tabs.add(it); linkLoginHelper(it) }
                    Handler(Looper.getMainLooper()).post { if (t in tabs) select(t) }
                    return GeckoResult.fromValue(t.session)   // the engine opens this one itself
                }
            }
            session.permissionDelegate = sitePermissions
            session.contentBlockingDelegate = object : ContentBlocking.Delegate {
                override fun onContentBlocked(s: GeckoSession, event: ContentBlocking.BlockEvent) { if (event.isBlocking) blocked++ }
            }
            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onProgressChange(s: GeckoSession, p: Int) { progress = p; if (current) showProgress() }
            }
            session.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(s: GeckoSession, t: String?) { title = t ?: "" }
                override fun onCloseRequest(s: GeckoSession) { closeTab(this@Tab) }
                override fun onExternalResponse(s: GeckoSession, response: WebResponse) { downloads.offer(response) }
                override fun onCrash(s: GeckoSession) { recover() }
                override fun onKill(s: GeckoSession) { recover() }
            }
            session.promptDelegate = object : GeckoSession.PromptDelegate {
                override fun onAuthPrompt(s: GeckoSession, prompt: GeckoSession.PromptDelegate.AuthPrompt): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                    // The proxy's password is only for the proxy, never for a website that asks for one.
                    val fromProxy = prompt.authOptions.flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PROXY != 0
                    return if (fromProxy && proxyUser.isNotEmpty()) GeckoResult.fromValue(prompt.confirm(proxyUser, proxyPass))
                    else GeckoResult.fromValue(prompt.dismiss())
                }
            }
        }

        /** Android may stop a page to free memory; it loads again when you look at it. */
        private fun recover() {
            waitingUrl = url.ifBlank { null }; pagePort = null
            if (current) wake()
        }

        fun wake() {
            if (!session.isOpen) { if (openedByPage && waitingUrl == null) return; session.open(runtime!!) }
            waitingUrl?.let { waitingUrl = null; session.loadUri(it) }
        }
    }

    private fun linkLoginHelper(t: Tab) {
        val ext = loginHelper ?: return
        t.session.webExtensionController.setMessageDelegate(ext, object : WebExtension.MessageDelegate {
            override fun onConnect(p: WebExtension.Port) {
                t.pagePort = p
                p.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, p2: WebExtension.Port) {
                        val m = message as? JSONObject ?: return
                        runOnUiThread { if (t === tab) onPageMessage(m) else t.pageOrigin = m.optString("origin", t.pageOrigin) }
                    }
                    override fun onDisconnect(p2: WebExtension.Port) { if (t.pagePort === p2) t.pagePort = null }
                })
            }
        }, "trickster-page")
    }

    private fun showProgress() {
        progressBar.progress = tab.progress
        progressBar.visibility = if (tab.progress in 1..99) View.VISIBLE else View.GONE
    }

    private fun updateTabsButton() { tabsBtn.text = "Tabs ${tabs.size}" }

    private fun select(t: Tab) {
        if (t !== tab) {
            closeFind()
            tab.session.setActive(false)
            view.releaseSession()
            tab = t
            view.setSession(t.session)
        }
        t.wake()
        t.session.setActive(true)
        address.setText(t.url)
        fillBar.visibility = View.GONE
        showProgress(); updateTabsButton()
    }

    private fun newTab(url: String, isPrivate: Boolean = false) {
        if (tabs.size >= MAX_TABS) { toast("Close a tab first. The limit is $MAX_TABS."); return }
        select(Tab(url, isPrivate = isPrivate).also { tabs.add(it); linkLoginHelper(it) })
    }

    private fun closeTab(t: Tab) {
        val i = tabs.indexOf(t); if (i < 0) return
        if (tabs.size == 1) { newTab(startUrl) }
        tabs.remove(t)
        if (t === tab) select(tabs[minOf(i, tabs.size - 1)]) else updateTabsButton()
        t.session.close()
    }

    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()

    private fun tabsDialog() {
        val shown = tabs.toList()
        AlertDialog.Builder(this).setTitle("Tabs in this profile")
            .setItems(shown.map { (if (it === tab) "● " else "") + it.label }.toTypedArray()) { _, i -> if (shown[i] in tabs) select(shown[i]) }
            .setPositiveButton("New tab") { _, _ -> newTab(startUrl) }
            .setNegativeButton("Close this tab") { _, _ -> closeTab(tab) }
            .setNeutralButton("Done", null).show()
    }

    private fun menuDialog() {
        AlertDialog.Builder(this).setTitle("Menu")
            .setItems(arrayOf("Bookmark this page", "Bookmarks and history", "Saved tab sets", "Find in page",
                "Downloads", "Clear this profile's site data", "New private tab", "Privacy and permissions",
                "Back up this profile's browser data", "Restore a backup",
                "Choose a profile for this website")) { _, i ->
                when (i) {
                    0 -> bookmarkCurrentPage()
                    1 -> libraryDialog()
                    2 -> tabSetsDialog()
                    3 -> { findBar.visibility = View.VISIBLE; findText.requestFocus() }
                    4 -> try { startActivity(android.content.Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) }
                         catch (e: android.content.ActivityNotFoundException) { toast("Look in your Files app, under Downloads.") }
                    5 -> clearSiteData()
                    6 -> { newTab(startUrl, isPrivate = true); toast("Private: no history, and its logins go when all private tabs are closed.") }
                    7 -> privacyDialog()
                    8 -> askPassword("Back up bookmarks and tab sets", "Choose a password. Without it, the backup can't be opened. Website logins and saved passwords are not included.", true) {
                        backupPassword = it; saveFile.launch("Trickster ${profile.id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.trkbackup") }
                    9 -> openFile.launch(arrayOf("*/*"))
                    10 -> routeDialog()
                }
            }.setNegativeButton("Close", null).show()
    }

    private fun tabSetsDialog() {
        val rows = browserLibrary.tabSets()
        val sets = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
        AlertDialog.Builder(this).setTitle(if (sets.isEmpty()) "No saved tab sets yet" else "Saved tab sets")
            .setItems(sets.map { "${it.optString("name")} (${it.optJSONArray("tabs")?.length() ?: 0} tabs)" }.toTypedArray()) { _, i -> tabSetActions(sets[i]) }
            .setPositiveButton("Save open tabs") { _, _ -> saveTabSet() }
            .setNegativeButton("Close", null).show()
    }

    private fun isWeb(url: String) = url.startsWith("http://") || url.startsWith("https://")

    private fun saveTabSet() {
        val keep = tabs.filter { isWeb(it.url) && !it.isPrivate }
        if (keep.isEmpty()) { toast("Open a website first."); return }
        val list = JSONArray()
        keep.forEach { list.put(JSONObject().put("url", it.url).put("title", it.title)) }
        val active = keep.indexOf(tab).coerceAtLeast(0)
        val name = EditText(this).apply { setSingleLine(true); hint = "Name" }
        AlertDialog.Builder(this).setTitle("Save ${keep.size} open tab(s)").setView(name)
            .setMessage("Using a name you already have replaces that set.")
            .setPositiveButton("Save") { _, _ ->
                browserLibrary.saveTabSet(name.text.toString().trim().ifBlank { "Tabs" }, list, active); toast("Tabs saved.")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun tabSetActions(set: JSONObject) {
        val name = set.optString("name")
        AlertDialog.Builder(this).setTitle(name).setItems(arrayOf("Open (closes the tabs open now)", "Delete")) { _, i ->
            if (i == 0) restoreTabSet(set) else { browserLibrary.removeTabSet(name); toast("Deleted.") }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun restoreTabSet(set: JSONObject) {
        val rows = set.optJSONArray("tabs") ?: return
        val fresh = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { isWeb(it.optString("url")) }.take(MAX_TABS)
            .map { o -> Tab(o.optString("url")).also { it.title = o.optString("title") } }
        if (fresh.isEmpty()) return
        val old = tabs.toList()
        tabs.clear(); tabs.addAll(fresh); fresh.forEach { linkLoginHelper(it) }
        select(fresh[set.optInt("active").coerceIn(0, fresh.size - 1)])   // the others load when you open them
        old.forEach { it.session.close() }
    }

    private fun buildFindBar() {
        findBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(8, 0, 8, 8) }
        findText = Ui.input(this, "Find in page").apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH; textSize = 14f
            setOnEditorActionListener { _, _, _ -> find(0); true }
        }
        findBar.addView(findText, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 6 })
        findBar.addView(Ui.button(this, "Prev", false) { find(GeckoSession.FINDER_FIND_BACKWARDS) }, LinearLayout.LayoutParams(Ui.dp(this, 58), -2))
        findBar.addView(Ui.button(this, "Next", false) { find(0) }, LinearLayout.LayoutParams(Ui.dp(this, 58), -2))
        findBar.addView(Ui.button(this, "Done", false) { closeFind() }, LinearLayout.LayoutParams(Ui.dp(this, 58), -2))
    }

    private fun find(flags: Int) {
        val q = findText.text.toString(); if (q.isEmpty()) return
        session.finder.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL
        session.finder.find(q, flags).accept { r -> if (r != null && !r.found) toast("Not found on this page.") }
    }

    private fun closeFind() {
        if (findBar.visibility == View.GONE) return
        findBar.visibility = View.GONE
        if (session.isOpen) session.finder.clear()
    }

    private fun clearSiteData() {
        AlertDialog.Builder(this).setTitle("Clear this profile's site data?")
            .setMessage("This signs the profile out of every website on this phone and clears its history. Bookmarks, saved passwords and your PC are not changed.")
            .setPositiveButton("Clear") { _, _ ->
                val what = StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.DOM_STORAGES or
                    StorageController.ClearFlags.ALL_CACHES or StorageController.ClearFlags.AUTH_SESSIONS
                runtime!!.storageController.clearData(what).accept(
                    { browserLibrary.clearHistory(); session.reload(); toast("Site data cleared.") },
                    { toast("Couldn't clear the site data.") })
            }.setNegativeButton("Cancel", null).show()
    }

    /** Holds the page until you choose, so the website never loads in the wrong profile by accident. */
    private fun checkRoute(uri: String): GeckoResult<AllowOrDeny>? {
        val host = SiteRoutes.clean(hostOf(uri))
        val owner = routes.profileFor(host) ?: return null
        if (owner == profile.id || host in stayHere || isFinishing) return null
        if (Cloud.cachedProfiles().none { it.id == owner }) return null
        val answer = GeckoResult<AllowOrDeny>()
        var choice = AllowOrDeny.DENY
        AlertDialog.Builder(this).setTitle("Open in another profile?")
            .setMessage("You chose to open $host in $owner. Switching closes this profile and the tabs open in it.")
            .setPositiveButton("Switch") { _, _ ->
                setResult(RESULT_OK, android.content.Intent().putExtra("profile", owner).putExtra("url", uri)); askToClose()
            }
            .setNegativeButton("Stay here") { _, _ -> stayHere.add(host); choice = AllowOrDeny.ALLOW }
            .setOnDismissListener { answer.complete(choice) }.show()
        return answer
    }

    private fun routeDialog() {
        if (!isWeb(tab.url)) { toast("Open a website first."); return }
        val host = SiteRoutes.clean(hostOf(tab.url))
        val now = routes.profileFor(host)
        AlertDialog.Builder(this).setTitle("$host opens in: ${now ?: "any profile"}")
            .setItems(arrayOf("Always use this profile", "Always use another profile", "Use any profile")) { _, i ->
                when (i) {
                    0 -> { routes.set(host, profile.id); toast("Saved.") }
                    1 -> {
                        val n = EditText(this).apply { hint = "Profile NO."; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
                        AlertDialog.Builder(this).setTitle("Which profile?").setMessage("Enter its number from the profile list.").setView(n)
                            .setPositiveButton("Save") { _, _ ->
                                val p = Cloud.cachedProfiles().firstOrNull { it.number.toString() == n.text.toString().trim() }
                                if (p == null) toast("There's no profile with that number.") else { routes.set(host, p.id); toast("$host will open in ${p.id}.") }
                            }.setNegativeButton("Cancel", null).show()
                    }
                    2 -> { routes.all().keys.filter { host == it || host.endsWith("." + it) }.forEach { routes.set(it, null) }; toast("Saved.") }
                }
            }.setNegativeButton("Close", null).show()
    }

    private fun applyHttpsOnly() {
        runtime!!.settings.setAllowInsecureConnections(
            if (browserLibrary.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL)
    }

    private fun privacyDialog() {
        val lib = browserLibrary
        val host = hostOf(tab.url)
        AlertDialog.Builder(this).setTitle("Privacy · ${lib.blockedTotal + blocked} trackers blocked")
            .setItems(arrayOf(
                "Block ad and tracking scripts: " + (if (lib.blockTrackers) "on" else "off"),
                "Secure (https) websites only: " + (if (lib.httpsOnly) "on" else "off"),
                "Websites allowed or blocked from my location",
                "Clear data for $host only",
                "Check this profile's connection",
                "What websites can see")) { _, i ->
                when (i) {
                    0 -> { lib.blockTrackers = !lib.blockTrackers
                        tabs.forEach { it.session.settings.setUseTrackingProtection(it.isPrivate || lib.blockTrackers) }
                        session.reload(); toast(if (lib.blockTrackers) "Tracker blocking is on." else "Tracker blocking is off.") }
                    1 -> { lib.httpsOnly = !lib.httpsOnly; applyHttpsOnly(); toast(if (lib.httpsOnly) "Only secure websites will open." else "All websites can open.") }
                    2 -> locationPermissions()
                    3 -> if (isWeb(tab.url)) runtime!!.storageController.clearDataFromHost(host, StorageController.ClearFlags.SITE_DATA).accept(
                            { session.reload(); toast("Cleared data for $host.") }, { toast("Couldn't clear it.") })
                         else toast("Open a website first.")
                    4 -> checkConnection()
                    5 -> browserInfo()
                }
            }.setNegativeButton("Close", null).show()
    }

    private fun locationPermissions() {
        val c = runtime!!.storageController
        c.allPermissions.accept { all ->
            val rows = (all ?: emptyList()).filter { it.permission == GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION }
            AlertDialog.Builder(this).setTitle(if (rows.isEmpty()) "No website has asked yet" else "Tap one to make it ask again")
                .setItems(rows.map { hostOf(it.uri) + (if (it.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW) ": allowed" else ": blocked") }.toTypedArray()) { _, i ->
                    c.setPermission(rows[i], GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT); toast("It will ask next time.")
                }.setNegativeButton("Close", null).show()
        }
    }

    /** Asks an outside service which address it sees, using the same proxy as the browser. */
    private fun checkConnection() {
        toast("Checking...")
        thread {
            val text = try {
                val b = okhttp3.OkHttpClient.Builder().callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                if (profile.hasProxy) {
                    val server = profile.proxy.optString("server", "").removePrefix("http://").removePrefix("https://")
                    b.proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress.createUnresolved(
                        server.substringBeforeLast(":"), server.substringAfterLast(":").toIntOrNull() ?: 8080)))
                    b.proxyAuthenticator { _, r ->
                        if (proxyUser.isEmpty() || r.request.header("Proxy-Authorization") != null) null
                        else r.request.newBuilder().header("Proxy-Authorization", okhttp3.Credentials.basic(proxyUser, proxyPass)).build()
                    }
                }
                val began = System.currentTimeMillis()
                b.build().newCall(okhttp3.Request.Builder().url("https://api.ipify.org").build()).execute().use { r ->
                    if (!r.isSuccessful) error("the check service answered ${r.code}")
                    val ip = r.body?.string()?.trim().orEmpty()
                    (if (profile.hasProxy) "The proxy works." else "No proxy is set, so this is your phone's own address.") +
                        "\n\nWebsites see: $ip\nTook ${System.currentTimeMillis() - began} ms"
                }
            } catch (e: Exception) {
                (if (profile.hasProxy) "The proxy didn't work, so websites won't load in this profile." else "No connection.") + "\n\n${e.message ?: ""}"
            }
            runOnUiThread { if (!isFinishing) AlertDialog.Builder(this).setTitle("Connection").setMessage(text).setPositiveButton("Done", null).show() }
        }
    }

    /** Read-only: shows the phone's real values. */
    private fun browserInfo() {
        session.userAgent.accept { ua ->
            val d = resources.displayMetrics
            AlertDialog.Builder(this).setTitle("What websites can see").setMessage(
                "Browser: $ua\n\nScreen: ${d.widthPixels} × ${d.heightPixels}, density ${d.density}\n" +
                "Language: ${profile.config.optString("locale", "").ifBlank { java.util.Locale.getDefault().toLanguageTag() }}\n" +
                "Time zone: ${java.util.TimeZone.getDefault().id}\n\nThese are this phone's real details. Nothing here can be edited."
            ).setPositiveButton("Done", null).show()
        }
    }

    private fun askPassword(title: String, note: String, isNew: Boolean, then: (String) -> Unit) {
        val p = EditText(this).apply { hint = "Password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        AlertDialog.Builder(this).setTitle(title).setMessage(note).setView(p)
            .setPositiveButton("Continue") { _, _ ->
                val t = p.text.toString()
                if (isNew && t.length < Backup.MIN_PASSWORD) toast("Use at least ${Backup.MIN_PASSWORD} characters.") else then(t)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun writeBackup(uri: android.net.Uri) {
        val password = backupPassword; backupPassword = ""
        // Android can restart this screen while the file picker is open, which loses the password.
        if (password.isEmpty()) { toast("The backup was interrupted. Please try again."); return }
        thread {
            val msg = try {
                val data = Backup.lock(browserLibrary.exportText(), password)
                (contentResolver.openOutputStream(uri, "wt") ?: error("can't write there")).use { it.write(data) }
                "Backup saved."
            } catch (e: Exception) { "Couldn't save the backup: ${e.message}" }
            runOnUiThread { toast(msg) }
        }
    }

    private fun readBackup(uri: android.net.Uri) {
        askPassword("Restore a backup", "Enter the password used for this backup. Your current bookmarks and tab sets are kept.", false) { password ->
            thread {
                val msg = try {
                    val data = (contentResolver.openInputStream(uri) ?: error("can't open that file")).use { it.readBytes() }
                    browserLibrary.importText(Backup.unlock(data, password)); "Backup restored."
                } catch (e: Exception) { e.message ?: "Couldn't restore that file." }
                runOnUiThread { applyHttpsOnly(); toast(msg) }
            }
        }
    }

    private fun askToClose() {
        if (downloads.active == 0) { finish(); return }
        AlertDialog.Builder(this).setMessage("A download is still running. Closing this profile will stop it.")
            .setPositiveButton("Close anyway") { _, _ -> finish() }
            .setNegativeButton("Keep open") { _, _ -> setResult(RESULT_CANCELED) }
            .setOnCancelListener { setResult(RESULT_CANCELED) }.show()
    }

    override fun onStart() { super.onStart(); AppLock.onStart(this, BrowserLockActivity::class.java) }
    override fun onStop() {
        if (blocked > 0) { browserLibrary.blockedTotal += blocked; blocked = 0 }
        AppLock.onStop(); super.onStop()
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
            "capture" -> if (!tab.isPrivate) {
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
        if (keyCode == KeyEvent.KEYCODE_BACK && ::tab.isInitialized && canBack) { session.goBack(); return true }
        if (keyCode == KeyEvent.KEYCODE_BACK && ::tab.isInitialized) { if (tabs.size > 1) closeTab(tab) else askToClose(); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        for (t in tabs) try { t.session.close() } catch (e: Exception) { }
        try { runtime?.shutdown() } catch (e: Exception) { }
        // let it save logins, then end this browser process so the next profile starts fresh
        Handler(Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 4000)
    }
}
