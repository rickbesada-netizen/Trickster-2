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
    private var proxyUser = ""
    private var proxyPass = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Cloud.init(this)
        val pid = intent.getStringExtra("profile") ?: run { finish(); return }
        val prof = Cloud.cachedProfiles().firstOrNull { it.id == pid } ?: run { finish(); return }

        val dir = File(filesDir, "gecko/" + pid.replace(Regex("[^A-Za-z0-9_]"), "_")).apply { mkdirs() }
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

        val settings = GeckoSessionSettings.Builder().apply {
            if (prof.userAgent.isNotBlank()) userAgentOverride(prof.userAgent)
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
        root.addView(bar); root.addView(progress, LinearLayout.LayoutParams(-1, Ui.dp(this, 3)))
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        session.loadUri(prof.startUrl.ifBlank { "https://www.google.com/" })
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
        Handler(Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 1500)
    }
}
