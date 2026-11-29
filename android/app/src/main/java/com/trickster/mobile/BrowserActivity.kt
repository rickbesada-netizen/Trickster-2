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
    private var pendingFill: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? = null
    private var proxyUser = ""
    private var proxyPass = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cloud.init(this)
        val pid = intent.getStringExtra("profile") ?: run { finish(); return }
        val prof = Cloud.cachedProfiles().firstOrNull { it.id == pid } ?: run { finish(); return }

        val dir = File(filesDir, "gecko/" + pid.replace(Regex("[^A-Za-z0-9_]"), "_")).apply { mkdirs() }
        marker = File(dir, ".pc_logins_imported")
        val lang = prof.config.optString("locale", "")

        val builder = GeckoRuntimeSettings.Builder()
            .arguments(arrayOf("-profile", dir.absolutePath))
            .remoteDebuggingEnabled(false)
            .loginAutofillEnabled(true)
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
        val store = PasswordStore(this, pid)
        runtime!!.autocompleteStorageDelegate = object : Autocomplete.StorageDelegate {
            override fun onLoginFetch(domain: String): GeckoResult<Array<Autocomplete.LoginEntry>>? =
                GeckoResult.fromValue(store.forDomain(domain))
            override fun onLoginFetch(): GeckoResult<Array<Autocomplete.LoginEntry>>? = GeckoResult.fromValue(store.all())
            override fun onLoginSave(login: Autocomplete.LoginEntry) { store.save(login) }
        }

        val settings = GeckoSessionSettings.Builder().apply {
            // No user-agent override: this engine is Firefox, and claiming to be Chrome on a Mac makes
            // Google's sign-in refuse it ("browser may not be secure"). It identifies as what it is.
            usePrivateMode(false)
        }.build()
        session = GeckoSession(settings)

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(s: GeckoSession, url: String?, perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if (url != null) address.setText(url)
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
            override fun onLoginSave(s: GeckoSession, request: GeckoSession.PromptDelegate.AutocompleteRequest<Autocomplete.LoginSaveOption>): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                val opt = request.options.firstOrNull() ?: return GeckoResult.fromValue(request.dismiss())
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                AlertDialog.Builder(this@BrowserActivity).setTitle("Save password?")
                    .setMessage("${opt.value.username}\non ${opt.value.origin}\n\nSaved only on this phone, in this profile.")
                    .setPositiveButton("Save") { _, _ -> res.complete(request.confirm(opt)) }
                    .setNegativeButton("Not now") { _, _ -> res.complete(request.dismiss()) }
                    .setOnCancelListener { res.complete(request.dismiss()) }.show()
                return res
            }
            override fun onLoginSelect(s: GeckoSession, request: GeckoSession.PromptDelegate.AutocompleteRequest<Autocomplete.LoginSelectOption>): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                if (request.options.isEmpty()) return GeckoResult.fromValue(request.dismiss())
                pendingFill?.complete(null)
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                pendingFill = res
                fillBar.removeAllViews()
                fillBar.addView(Ui.text(this@BrowserActivity, "Tap to fill:", 12f, Ui.MUTED).apply { setPadding(8, 12, 12, 0) })
                for (o in request.options) {
                    fillBar.addView(Ui.button(this@BrowserActivity, o.value.username.ifBlank { "(no username)" }, true) {
                        fillBar.visibility = View.GONE; pendingFill = null; res.complete(request.confirm(o))
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = 8 })
                }
                fillBar.visibility = View.VISIBLE
                return res
            }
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
        bar.addView(Ui.button(this, "<", false) { session.goBack() }, LinearLayout.LayoutParams(Ui.dp(this, 48), -2))
        bar.addView(address, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 8; rightMargin = 8 })
        bar.addView(Ui.button(this, "Close", false) { finish() }, LinearLayout.LayoutParams(-2, -2))
        view = GeckoView(this)
        view.setSession(session)
        val title = Ui.text(this, pid, 15f, Ui.TEXT, true).apply { setPadding(24, 30, 24, 0) }
        statusLine = Ui.text(this, "Loading your saved logins from the cloud...", 12f, Ui.MUTED).apply { setPadding(24, 0, 24, 4) }
        bar.setPadding(8, 8, 8, 8)
        fillBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(8, 4, 8, 4) }
        root.addView(title); root.addView(statusLine); root.addView(fillBar); root.addView(bar); root.addView(progress, LinearLayout.LayoutParams(-1, Ui.dp(this, 3)))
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
        runtime!!.webExtensionController.ensureBuiltIn("resource://android/assets/messaging/", "logins@trickster.app")
            .accept({ ext ->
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
